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
package anystream.acquisition.download

import anystream.models.DownloadClientRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val TIMEOUT = 30.seconds
private val REFUSAL_TIME = 10.minutes

/** A client with the settings that it was created with. */
class ConnectedDownloadClient(
    val settings: DownloadClientRow,
    /** Null when the stored password can't be read anymore. */
    private val client: DownloadClient?,
    /** Finds its files on the server. */
    val paths: PathMapper,
    /** Nothing that has one of these in it is ever deleted. */
    private val findLibraryFolders: suspend () -> List<Path>,
    private val timeout: Duration = TIMEOUT,
    private val time: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : AutoCloseable {
    private class Refusal(
        val problem: DownloadClientProblem,
        val end: ComparableTimeMark,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Clients block an address after a few wrong logins, so the same one is rarely tried again. */
    @Volatile
    private var refusal: Refusal? = null

    private val lock = Any()
    private var requests = 0
    private var isClosed = false

    val abilities: DownloadClientAbilities = client?.abilities ?: DownloadClientAbilities()

    /**
     * Every failure is a [DownloadClientException], also when it takes too long.
     *
     * @param isTest to try again although the login was refused before.
     */
    suspend fun <T : Any> ask(
        isTest: Boolean = false,
        request: suspend DownloadClient.() -> T,
    ): T {
        if (client == null) {
            throw DownloadClientException(
                DownloadClientProblem.LOGIN_REFUSED,
                "The stored password can't be read, it has to be entered again",
            )
        }
        val refused = refusal
        if (!isTest && refused?.end?.hasPassedNow() == false) throw DownloadClientException(refused.problem, "The login was refused before")
        synchronized(lock) {
            if (isClosed) throw DownloadClientException(DownloadClientProblem.UNREACHABLE, "The settings of the client were changed")
            requests++
        }
        return try {
            val answer = withTimeoutOrNull(timeout) {
                // Clients know whether they were only blocked for a while, and refuse this by themselves otherwise.
                if (refused != null && !isTest) client.list(onlyOwn = true)
                client.request()
            } ?: throw DownloadClientException(DownloadClientProblem.UNREACHABLE, "The client didn't answer in time")
            refusal = null
            answer
        } catch (e: DownloadClientException) {
            if (e.problem == DownloadClientProblem.LOGIN_REFUSED || e.problem == DownloadClientProblem.KEY_TOO_LIMITED) {
                refusal = Refusal(e.problem, time.markNow() + REFUSAL_TIME)
                if (refused == null) logger.warn("The download client {} refused the login, check it in the settings", settings.name)
            }
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Without the message and the cause, which can have an address with a key.
            logger.debug("The download client {} couldn't be asked: {}", settings.name, e::class.simpleName)
            val problem = if (e.isConnectionError()) DownloadClientProblem.UNREACHABLE else DownloadClientProblem.UNEXPECTED_ANSWER
            throw DownloadClientException(problem, "The client couldn't be asked")
        } finally {
            val isLast = synchronized(lock) { --requests == 0 && isClosed }
            if (isLast) client.close()
        }
    }

    /** Lets the running requests finish, and accepts no others. */
    override fun close() {
        val isUnused = synchronized(lock) {
            val isFirst = !isClosed
            isClosed = true
            isFirst && requests == 0
        }
        if (isUnused) client?.close()
    }

    /**
     * Removes a download. With its files, it's only removed when they can be deleted. The server does that itself for
     * clients that don't delete finished files.
     *
     * @param isUnfinished whether it must not have finished meanwhile. Then it's refused.
     */
    suspend fun remove(
        id: String,
        withFiles: Boolean,
        isUnfinished: Boolean = false,
    ) {
        if (withFiles && !abilities.deletesFinishedFiles) {
            // Else the files get to another place meanwhile.
            ask { stopProcessing(id) }
            val download = ask { find(ids = setOf(id)) }.find { it.id == id }
            when {
                download?.state?.isComplete == true && isUnfinished -> {
                    throw DownloadClientException(DownloadClientProblem.REFUSED, "The download has finished meanwhile")
                }

                download?.state?.isComplete == true -> {
                    deleteFiles(download)
                }

                // The client has the files of those that failed before they were unpacked.
                download?.state == ClientDownloadState.FAILED && download.isFolderExclusive -> {
                    deleteFiles(download, isOptional = true)
                }
            }
        }
        ask { remove(id, withFiles) }
    }

    @OptIn(ExperimentalPathApi::class)
    private suspend fun deleteFiles(
        download: ClientDownload,
        isOptional: Boolean = false,
    ) {
        // Other downloads can be in the same folder.
        val folder = download.folder
            ?.takeIf { download.isFolderExclusive }
            ?.let(paths::toServer)
            ?: if (isOptional) return else throw filesNotDeleted()
        if (isShared(folder, download)) {
            logger.warn("The folder of a download in {} isn't deleted, as it has other files as well", settings.name)
            throw filesNotDeleted()
        }
        try {
            runInterruptible(Dispatchers.IO) { if (folder.isPresent(isOptional)) folder.deleteRecursively() }
        } catch (_: IOException) {
            throw filesNotDeleted()
        }
    }

    /** Whatever the client says, a folder with a library, the folder for all downloads or another one of them stays. */
    private suspend fun isShared(
        folder: Path,
        download: ClientDownload,
    ): Boolean {
        val downloads = ask { list(onlyOwn = false) }.filter { it.id != download.id }.mapNotNull { it.folder }
        val folders = downloads + ask { listOfNotNull(findCategoryFolder()) }
        val others = folders.mapNotNull(paths::toServer) + findLibraryFolders()
        return runInterruptible(Dispatchers.IO) {
            val real = folder.resolveLinks()
            folder.parent == null || others.any { it.startsWith(folder) || it.resolveLinks().startsWith(real) }
        }
    }

    private fun Path.resolveLinks(): Path =
        try {
            toRealPath()
        } catch (_: IOException) {
            toAbsolutePath().normalize()
        }

    /** Deletes the folder of a finished download that the client doesn't know anymore, if there is one. */
    @OptIn(ExperimentalPathApi::class)
    suspend fun deleteForgottenFiles(tag: String) {
        if (abilities.deletesFinishedFiles) return
        val folder = ask { listOfNotNull(findCategoryFolder()) }.firstOrNull()?.let(paths::toServer) ?: return
        try {
            runInterruptible(Dispatchers.IO) {
                if (!folder.isDirectory()) return@runInterruptible
                folder
                    .listDirectoryEntries()
                    .filter { isFolderOf(tag, it.name) && it.isDirectory(LinkOption.NOFOLLOW_LINKS) }
                    .forEach { it.deleteRecursively() }
            }
        } catch (_: IOException) {
            throw filesNotDeleted()
        }
    }

    /** False when it's gone already, like after an import. */
    private fun Path.isPresent(isOptional: Boolean): Boolean {
        if (exists(LinkOption.NOFOLLOW_LINKS)) return true
        if (isOptional) return false
        // Without the folder above it, this is only a wrong path or a disk that is gone.
        if (parent?.isDirectory() != true) throw filesNotDeleted()
        return false
    }

    private fun filesNotDeleted() =
        DownloadClientException(DownloadClientProblem.FILES_NOT_DELETED, "The server can't delete the files of the download")
}
