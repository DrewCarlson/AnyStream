/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.acquisition.importing

import anystream.acquisition.download.ClientDownload
import anystream.acquisition.download.ClientDownloadState
import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClient
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.download.withoutTags
import anystream.acquisition.tracking.UNFINISHED_ENDING
import anystream.acquisition.tracking.findReasonToKeep
import anystream.di.ServerScope
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.DownloadClientId
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.name
import kotlin.streams.asSequence

private const val MAX_FILES = 10_000
private const val MAX_DEPTH = 32

/** What is in a download that its client says is complete. */
sealed interface DownloadContent {
    class Complete(
        /** In the file system of the client. The paths of the [files] are below it. */
        val folder: String,
        /** Without those that nobody wants. */
        val files: List<ClientFile>,
        /** Were left out by the server or by a person. */
        val unwantedFiles: List<ClientFile> = emptyList(),
    ) : DownloadContent

    /** The client can't be asked. */
    data object Unreachable : DownloadContent

    /** The client still works on it, for example it checks the files again. */
    data object Unfinished : DownloadContent

    /** Nothing changes about it by itself. */
    class Unavailable(
        val reason: AcquisitionReason,
        /** Only the name of a folder. */
        val detail: String? = null,
    ) : DownloadContent
}

/** Whether another torrent uses the same files, which can only be deleted when it surely doesn't. */
enum class OtherUse {
    NONE,

    /** There is one with files of the same names and sizes, but the server can't see whether they are the same ones. */
    POSSIBLE,
    CERTAIN,
}

/** Finds the files of downloads. Nothing is changed in the clients. */
interface DownloadContents {
    /** The files as far as the client knows them, also before they are complete. Fails with a [DownloadClientException]. */
    suspend fun list(acquisition: AcquisitionRow): List<ClientFile>

    suspend fun read(acquisition: AcquisitionRow): DownloadContent

    /** Whether the server deletes the files after the import, so that they can be moved. */
    suspend fun isRemovedAfterwards(acquisition: AcquisitionRow): Boolean

    /** Why a complete download stays in its client although its release was refused. Null when it can be removed. */
    suspend fun findReasonToKeep(
        acquisition: AcquisitionRow,
        reason: AcquisitionReason,
    ): AcquisitionKeptReason?

    /**
     * Whether a client has another torrent with one of the files of this one, like the same release from a second site. Fails
     * with a [DownloadClientException] when a client that is turned on can't be asked.
     *
     * @param key the id of the torrent in its client.
     */
    suspend fun findOtherUse(
        clientId: DownloadClientId,
        key: String,
    ): OtherUse

    /**
     * Whether a client seeds this file itself, and not only a hard link of it. Fails with a [DownloadClientException] when one
     * can't be asked.
     */
    suspend fun isShared(file: Path): Boolean

    /**
     * Where the server has the file with this path below the folder of the download. The client isn't asked.
     *
     * @return null when it's missing, not a normal file, or leads out of the folder.
     */
    suspend fun find(
        acquisition: AcquisitionRow,
        path: String,
    ): Path?
}

@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<DownloadContents>(),
)
@Inject
class ClientDownloadContents(
    private val clients: DownloadClients,
    private val operations: FileOperations,
) : DownloadContents {
    override suspend fun list(acquisition: AcquisitionRow): List<ClientFile> {
        val client = acquisition.clientId?.let { clients.find(it) } ?: return emptyList()
        val key = acquisition.clientKey ?: return emptyList()
        if (!client.abilities.listsFinalFiles) return emptyList()
        return client.ask { findFiles(key) }.filter { it.isWanted }
    }

    override suspend fun read(acquisition: AcquisitionRow): DownloadContent {
        val client = acquisition.clientId?.let { clients.find(it) }
        val key = acquisition.clientKey
        if (client == null) return DownloadContent.Unavailable(AcquisitionReason.CLIENT_DELETED)
        if (key == null) return DownloadContent.Unavailable(AcquisitionReason.REMOVED_IN_CLIENT)
        return try {
            read(client, key)
        } catch (e: DownloadClientException) {
            if (e.problem == DownloadClientProblem.NOT_FOUND) {
                DownloadContent.Unavailable(AcquisitionReason.REMOVED_IN_CLIENT)
            } else {
                DownloadContent.Unreachable
            }
        }
    }

    private suspend fun read(
        client: ConnectedDownloadClient,
        key: String,
    ): DownloadContent {
        val found = client.ask { find(ids = setOf(key)) }
        val download = found.find { it.id == key } ?: found.singleOrNull()
            ?: return DownloadContent.Unavailable(AcquisitionReason.REMOVED_IN_CLIENT)
        when (download.state) {
            ClientDownloadState.FAILED, ClientDownloadState.FILES_MISSING -> {
                return DownloadContent.Unavailable(AcquisitionReason.CLIENT_ERROR)
            }

            else -> {
                if (!download.state.isComplete) return DownloadContent.Unfinished
            }
        }
        val folder = download.folder ?: return DownloadContent.Unavailable(AcquisitionReason.FOLDER_NOT_FOUND)
        val (files, unwantedFiles) = client.ask { findFiles(key) }.partition { it.isWanted }
        if (files.any { it.leftBytes > 0 }) return DownloadContent.Unfinished
        if (files.isEmpty()) return readFolder(client, download, folder)
        val serverFolder = client.paths.toServer(folder)
        return if (serverFolder == null || !isFolder(serverFolder)) {
            DownloadContent.Unavailable(AcquisitionReason.FOLDER_NOT_FOUND, nameOf(folder))
        } else {
            DownloadContent.Complete(folder, files, unwantedFiles)
        }
    }

    /** For clients that only tell where the files are. */
    private suspend fun readFolder(
        client: ConnectedDownloadClient,
        download: ClientDownload,
        folder: String,
    ): DownloadContent {
        val missing = DownloadContent.Unavailable(AcquisitionReason.FOLDER_NOT_FOUND, nameOf(folder))
        val path = client.paths.toServer(folder) ?: return missing
        return runInterruptible(Dispatchers.IO) {
            try {
                when {
                    // The folder has other downloads as well, but this is the only file of this one.
                    path.isRegularFile(NOFOLLOW_LINKS) -> {
                        val file = ClientFile(0, path.name, path.fileSize())
                        val parent = folder.trimEnd('/', '\\').dropLastWhile { it != '/' && it != '\\' }
                        DownloadContent.Complete(parent, listOf(file))
                    }

                    download.isFolderExclusive && path.isDirectory(NOFOLLOW_LINKS) -> {
                        DownloadContent.Complete(folder, listFiles(path))
                    }

                    else -> {
                        missing
                    }
                }
            } catch (_: IOException) {
                missing
            } catch (_: UncheckedIOException) {
                missing
            }
        }
    }

    override suspend fun isRemovedAfterwards(acquisition: AcquisitionRow): Boolean {
        val client = acquisition.clientId?.let { clients.find(it) } ?: return false
        return !client.abilities.seeds && !acquisition.isBorrowed && client.settings.removesFinished
    }

    override suspend fun findReasonToKeep(
        acquisition: AcquisitionRow,
        reason: AcquisitionReason,
    ): AcquisitionKeptReason? {
        // Nothing can be removed from a client that is gone.
        val client = acquisition.clientId?.let { clients.find(it) } ?: return null
        return acquisition.findReasonToKeep(client.settings, reason, acquisition.isPrivate, hasLoaded = true)
    }

    override suspend fun findOtherUse(
        clientId: DownloadClientId,
        key: String,
    ): OtherUse {
        val client = clients.find(clientId) ?: return OtherUse.POSSIBLE
        val own = client.findDownload(key)
        // The list of files of a magnet link comes later, and before that nothing is written.
        val files = client.findPaths(own)
        if (files.isEmpty() && own.sizeBytes == 0L) return OtherUse.NONE
        val compared = mutableSetOf<ComparedDownload>()
        val use = findOtherUse(client, key, files, compared)
        if (use != OtherUse.NONE) return use
        // One can be added or moved while the files of the others are read.
        if (client.findDownload(key).folder != own.folder) return OtherUse.POSSIBLE
        return findOtherUse(client, key, files, compared)
    }

    private suspend fun ConnectedDownloadClient.findDownload(key: String): ClientDownload =
        ask { list(onlyOwn = false) }.find { it.id == key }
            ?: throw DownloadClientException(DownloadClientProblem.NOT_FOUND, "The client doesn't have the download")

    private data class ComparedDownload(
        val clientId: DownloadClientId,
        val id: String,
        val folder: String?,
        val sizeBytes: Long,
    )

    /** Leaves out the downloads that are [compared] already, and adds the others to them. */
    private suspend fun findOtherUse(
        client: ConnectedDownloadClient,
        key: String,
        files: List<DownloadedFile>,
        compared: MutableSet<ComparedDownload>,
    ): OtherUse {
        val smallest = files.minOfOrNull { it.sizeBytes } ?: 1
        var use = OtherUse.NONE
        for (other in findSeedingClients(client)) {
            val downloads = other
                .askIfPossible { list(onlyOwn = false) }
                .orEmpty()
                .filter { (other !== client || it.id != key) && it.sizeBytes >= smallest }
            if (files.isEmpty() && downloads.isNotEmpty()) return OtherUse.POSSIBLE
            for (download in downloads) {
                if (!compared.add(ComparedDownload(other.settings.id, download.id, download.folder, download.sizeBytes))) continue
                for (file in other.findPaths(download)) {
                    use = maxOf(use, files.maxOf { it.compare(file, other === client) })
                    if (use == OtherUse.CERTAIN) return use
                }
            }
        }
        return use
    }

    /** Those that are turned off can still run and have files. */
    private suspend fun findSeedingClients(first: ConnectedDownloadClient? = null): List<ConnectedDownloadClient> {
        val others = clients.findAll().filter { it.abilities.seeds && it.settings.id != first?.settings?.id }
        return listOfNotNull(first) + others
    }

    /** Null when a client that is turned off can't be asked, as it may not exist anymore. */
    private suspend fun <T : Any> ConnectedDownloadClient.askIfPossible(request: suspend DownloadClient.() -> T): T? =
        try {
            ask { request() }
        } catch (e: DownloadClientException) {
            if (settings.isEnabled) throw e
            null
        }

    private class DownloadedFile(
        val path: String,
        val clientFolder: String,
        val serverPath: Path?,
        val sizeBytes: Long,
    ) {
        val name: String get() = path.fileName
    }

    private suspend fun DownloadedFile.compare(
        other: DownloadedFile,
        isSameClient: Boolean,
    ): OtherUse {
        if (isSameClient && path == other.path) return OtherUse.CERTAIN
        if (serverPath != null && serverPath == other.serverPath) return OtherUse.CERTAIN
        if (sizeBytes != other.sizeBytes || !isSameSpelling(name, other.name)) return OtherUse.NONE
        val present = serverPath?.findPresent()
        val otherPresent = other.serverPath?.findPresent()
        if (present == null || otherPresent == null) {
            // Two paths to one file are both there or both missing. That one is there shows that the server sees the right folder.
            // Not for two spellings, which can be one file for the client only.
            val isElsewhere = isSameClient && clientFolder == other.clientFolder && !isSameSpelling(path, other.path) &&
                ((present != null && other.serverPath.isSurelyMissing()) || (otherPresent != null && serverPath.isSurelyMissing()))
            return if (isElsewhere) OtherUse.NONE else OtherUse.POSSIBLE
        }
        return try {
            if (operations.isSameEntry(present, otherPresent)) OtherUse.CERTAIN else OtherUse.NONE
        } catch (_: IOException) {
            OtherUse.POSSIBLE
        }
    }

    /** qBittorrent can add an ending to files that aren't complete. */
    private suspend fun Path.findPresent(): Path? = listOf(this, withUnfinishedEnding()).firstOrNull { it.isPresent() }

    /** False when it can't be told. Looks for the ending first, as it can lose that in between. */
    private suspend fun Path?.isSurelyMissing(): Boolean {
        val names = this?.let { listOf(it.withUnfinishedEnding(), it) } ?: return false
        return runInterruptible(Dispatchers.IO) { names.all { Files.notExists(it, NOFOLLOW_LINKS) } }
    }

    private fun Path.withUnfinishedEnding(): Path = resolveSibling("$name$UNFINISHED_ENDING")

    private suspend fun ConnectedDownloadClient.findPaths(download: ClientDownload): List<DownloadedFile> {
        val folder = download.folder ?: return emptyList()
        return askIfPossible { findFiles(download.id) }.orEmpty().map {
            DownloadedFile("${folder.trimEnd('/', '\\')}/${it.path}", folder, paths.toServer(folder, it.path), it.sizeBytes)
        }
    }

    override suspend fun isShared(file: Path): Boolean {
        val size = runInterruptible(Dispatchers.IO) { runCatching { file.fileSize() }.getOrNull() } ?: return false
        return findSeedingClients().any { client ->
            client
                .askIfPossible { list(onlyOwn = false) }
                .orEmpty()
                .filter { it.sizeBytes >= size }
                .any { download -> client.hasFile(download, file, size) }
        }
    }

    private suspend fun ConnectedDownloadClient.hasFile(
        download: ClientDownload,
        file: Path,
        size: Long,
    ): Boolean {
        val folder = download.folder ?: return false
        val root = paths.toServer(folder)
        if (root == null || !root.isPresent()) {
            // The server doesn't see where it is, only that it can be this one.
            return askIfPossible { findFiles(download.id) }
                .orEmpty()
                .any { it.isWanted && it.sizeBytes == size && it.path.fileName.equals(file.name, ignoreCase = true) }
        }
        // Only then its files are asked for, one request for each download.
        val path = runInterruptible(Dispatchers.IO) { file.relativeTo(root) } ?: return false
        return askIfPossible { findFiles(download.id) }.orEmpty().any { it.path == path && it.isWanted }
    }

    override suspend fun find(
        acquisition: AcquisitionRow,
        path: String,
    ): Path? {
        val client = acquisition.clientId?.let { clients.find(it) } ?: return null
        val folder = acquisition.folder ?: return null
        val root = client.paths.toServer(folder) ?: return null
        val file = client.paths.toServer(folder, path)
        return runInterruptible(Dispatchers.IO) {
            when {
                // The tracker stores what the client says, which can be the file itself.
                root.isRegularFile(NOFOLLOW_LINKS) -> root.takeIf { it.name == path }

                else -> file?.takeIf { it.isPlainFileBelow(root) }
            }
        }
    }

    private suspend fun isFolder(path: Path): Boolean = runInterruptible(Dispatchers.IO) { path.isDirectory() }
}

/** In the same order each time, and without following links, which come from strangers. */
internal fun listFiles(folder: Path): List<ClientFile> =
    Files
        .walk(folder, MAX_DEPTH)
        .use { paths ->
            paths
                .asSequence()
                .filter { it.isRegularFile(NOFOLLOW_LINKS) }
                .take(MAX_FILES)
                .toList()
        }.sorted()
        .mapIndexed { index, file -> ClientFile(index, folder.relativize(file).joinToString("/"), file.fileSize()) }

private fun nameOf(folder: String): String =
    folder
        .trimEnd('/', '\\')
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .withoutTags()

/** The [folder] itself can be a link of the user, but nothing in it. */
internal fun Path.isPlainFileBelow(folder: Path): Boolean {
    if (!startsWith(folder) || this == folder || this != normalize()) return false
    val parents = generateSequence(parent) { it.parent }.takeWhile { it != folder }
    if (parents.any { it.isSymbolicLink() } || !isRegularFile(NOFOLLOW_LINKS)) return false
    return try {
        toRealPath().startsWith(folder.toRealPath())
    } catch (_: IOException) {
        false
    }
}

/** The path below the [folder], which can be another mount of the same one. Null when it isn't in there. */
private fun Path.relativeTo(folder: Path): String? {
    if (!folder.isDirectory()) return null
    val parent = generateSequence(parent) { it.parent }.firstOrNull {
        it == folder || runCatching { Files.isSameFile(it, folder) }.getOrDefault(false)
    } ?: return null
    return parent.relativize(this).joinToString("/")
}
