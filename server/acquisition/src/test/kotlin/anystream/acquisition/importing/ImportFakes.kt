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

import anystream.acquisition.TestClock
import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.db.FileRegistration
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.RecycledFileDao
import anystream.library.files.KnownFile
import anystream.library.files.LibraryFiles
import anystream.library.files.MeasuredFile
import anystream.library.files.RecycleRefusal
import anystream.library.files.RecycleRequest
import anystream.library.files.RecycleResult
import anystream.library.files.RestoreResult
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.DownloadClientId
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.RecycledFileId
import anystream.models.RecycledFileRow
import anystream.models.ReleaseOrigin
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.util.ObjectId
import anystream.util.RECYCLE_BIN
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.moveTo
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** Like a server that is killed: nothing of the import runs after it. */
internal class Crash : Error("The server was stopped")

/** Everything that changes a file passes here, before and after its work. */
internal class CrashPoints {
    private var count = 0
    private var last = Int.MAX_VALUE

    val isStopped: Boolean get() = count > last

    fun crashAt(point: Int) {
        count = 0
        last = point
    }

    /** For what isn't part of the test. */
    var isPaused = false

    fun reset() = crashAt(Int.MAX_VALUE)

    fun pass() {
        if (isPaused) return
        // Nothing happens afterwards either, even when the error is caught.
        if (count++ >= last) throw Crash()
    }
}

/** As the language of a video without any sound. */
internal const val SILENT = "silent"

/** What a video has is written at its start, like `1080 1 eng` for its height, minutes and language. */
internal fun createVideo(
    megabytes: Double = 1.5,
    height: Int = 1080,
    minutes: Int = 1,
    language: String = "eng",
    mark: String = "",
): ByteArray {
    val bytes = ByteArray((megabytes * 1_000_000).toInt())
    "$height $minutes $language $mark\n".encodeToByteArray().copyInto(bytes)
    return bytes
}

/** Copies, links and moves for real. */
internal class FakeOperations(
    private val crashes: CrashPoints,
) : FileOperations {
    private val disk = DiskFileOperations()
    var canLink = true
    var isReadOnly = false
    var freeBytes = 100_000_000_000L

    /** Runs after a file was copied. */
    var afterCopy: () -> Unit = {}

    /** That many of the next copies aren't what was read, like with broken memory. */
    var damagedCopies = 0

    /** Files that were compared with the download, also when it didn't end. */
    val compared = mutableListOf<Path>()
    var copyCount = 0

    /** Runs before a copy is compared. */
    var beforeCompare: () -> Unit = {}

    /** Like a folder that a container has twice: every file has two paths. */
    var isMountedTwice = false

    /** The disk is full in the middle of a copy, whatever was free before. */
    var isFullWhileCopying = false

    /** Not even a folder can be created. */
    var isFull = false

    /** Runs right before a file takes its place. */
    var beforeRename: (Path) -> Unit = {}

    /** Runs before and after each change. */
    var onChange: suspend () -> Unit = {}

    override suspend fun link(
        target: Path,
        source: Path,
    ) = change {
        if (!canLink) throw IOException("Invalid cross-device link")
        disk.link(target, source)
    }

    override suspend fun copy(
        source: Path,
        target: Path,
        onBytes: suspend (Long) -> Unit,
    ) = change {
        target.writeBytes(source.readBytes().copyOf(1_000))
        crashes.pass()
        if (isFullWhileCopying) {
            freeBytes = 0
            throw IOException("No space left on device")
        }
        target.deleteIfExists()
        disk.copy(source, target, onBytes)
        copyCount++
        if (damagedCopies > 0) {
            damagedCopies--
            target.writeBytes(target.readBytes().also { it[it.size - 1]++ })
        }
        afterCopy()
    }

    override suspend fun hasSameContent(
        source: Path,
        copy: Path,
        onBytes: suspend (Long) -> Unit,
    ): Boolean {
        crashes.pass()
        compared.add(copy)
        beforeCompare()
        return disk.hasSameContent(source, copy, onBytes).also { crashes.pass() }
    }

    override suspend fun rename(
        source: Path,
        target: Path,
    ) = change {
        beforeRename(target)
        disk.rename(source, target)
    }

    override suspend fun delete(file: Path) = change { disk.delete(file) }

    override suspend fun createFolder(folder: Path) {
        if (isFull) throw IOException("No space left on device")
        disk.createFolder(folder)
    }

    override suspend fun findFreeBytes(folder: Path): Long = freeBytes

    override suspend fun isSameEntry(
        first: Path,
        second: Path,
    ): Boolean = disk.isSameEntry(first, second) || (isMountedTwice && isSameFile(first, second))

    private suspend fun change(action: suspend () -> Unit) {
        crashes.pass()
        onChange()
        if (isReadOnly) throw IOException("Read-only file system")
        action()
        onChange()
        crashes.pass()
    }
}

/** Moves files and stores them like the real one, but without scans, watchers and ffprobe. */
internal class FakeLibraryFiles(
    db: DSLContext,
    private val fs: FileSystem,
    private val clock: TestClock,
    private val crashes: CrashPoints,
) : LibraryFiles {
    private val libraryDao = LibraryDao(db)
    private val mediaLinkDao = MediaLinkDao(db)
    private val metadataDao = MetadataDao(db)
    private val releaseDao = MediaLinkReleaseDao(db)
    private val recycledFileDao = RecycledFileDao(db)
    var isConnected = true

    /** Files on another disk that is away. */
    val disconnected = mutableSetOf<Path>()

    /** What becomes of a new file. */
    var analyzedState = LifecycleState.READY
    val held = mutableSetOf<Path>()

    override suspend fun isConnected(path: Path): Boolean = isConnected && path !in disconnected

    override fun hold(path: Path): AutoCloseable {
        held.add(path)
        return AutoCloseable { held.remove(path) }
    }

    /** Of the sound in all files. */
    var channels: Int? = null

    /** Like without a working ffprobe. */
    var canMeasure = true

    override suspend fun measure(path: Path): MeasuredFile? {
        if (!canMeasure) return null
        val words = path
            .readBytes()
            .decodeToString(0, 100)
            .substringBefore('\n')
            .split(' ')
        val height = words[0].toIntOrNull() ?: return MeasuredFile(null, emptyList())
        val id = StreamEncodingId("none")
        val link = MediaLinkId("none")
        return MeasuredFile(
            duration = words[1].toInt().minutes,
            streams = listOfNotNull(
                StreamEncoding(
                    id = id,
                    codecName = "h264",
                    width = height * 16 / 9,
                    height = height,
                    type = StreamEncodingType.VIDEO,
                    mediaLinkId = link,
                    default = true,
                ),
                StreamEncoding(
                    id = id,
                    codecName = "aac",
                    language = words[2],
                    channels = channels,
                    type = StreamEncodingType.AUDIO,
                    mediaLinkId = link,
                    default = true,
                ).takeIf { words[2] != SILENT },
            ),
        )
    }

    override suspend fun register(file: KnownFile): MediaLink {
        crashes.pass()
        val title = checkNotNull(metadataDao.find(file.titleIds.first()))
        val now = clock.now()
        val isSubtitle = file.path.toString().endsWith(".srt")
        val link = MediaLink(
            id = MediaLinkId(ObjectId.next()),
            metadataId = title.id,
            rootMetadataId = title.rootId,
            directoryId = libraryDao.fetchLibraryRootDirectories(file.libraryId).first { file.path.startsWith(it.filePath) }.id,
            createdAt = now,
            updatedAt = now,
            mediaKind = title.mediaKind,
            type = MediaLinkType.LOCAL,
            filePath = file.path.toString(),
            descriptor = if (isSubtitle) Descriptor.SUBTITLE else Descriptor.VIDEO,
            sizeBytes = file.path.fileSize(),
            modifiedAt = file.path.getLastModifiedTime().toMillis(),
        )
        val registration = FileRegistration(link, file.titleIds.drop(1), file.release, file.acquisitionId, file.fileIndex)
        val stored = mediaLinkDao.registerFile(registration)
        mediaLinkDao.setLifecycleState(stored.id, analyzedState)
        crashes.pass()
        return checkNotNull(mediaLinkDao.findById(stored.id))
    }

    override suspend fun recycle(request: RecycleRequest): RecycleResult {
        crashes.pass()
        val link = request.link
        val path = fs.getPath(checkNotNull(link.filePath))
        if (!isConnected) return RecycleResult.Refused(RecycleRefusal.DISCONNECTED)
        if (!path.exists()) {
            val earlier = recycledFileDao.findAll(ContentAccess.All).find { it.mediaLinkId == link.id && it.originalPath == link.filePath }
            if (!request.keepsRecord) mediaLinkDao.deleteById(link.id)
            return earlier?.let(RecycleResult::Moved) ?: RecycleResult.NotFound
        }
        if (!path.isVersionOf(link)) return RecycleResult.Refused(RecycleRefusal.CHANGED)
        val library = checkNotNull(libraryDao.fetchLibraryForDirectory(link.directoryId))
        val root = libraryDao.fetchLibraryRootDirectories(library.id).first { path.startsWith(it.filePath) }.filePath
        val bin = fs.getPath(root, RECYCLE_BIN).createDirectories()
        val id = RecycledFileId(ObjectId.next())
        val row = RecycledFileRow(
            id = id,
            libraryId = library.id,
            path = bin.resolve("$id.mkv").toString(),
            originalPath = path.toString(),
            mediaLinkId = link.id,
            rootMetadataId = link.rootMetadataId ?: link.metadataId,
            metadataIds = request.titleIds,
            title = request.title,
            sizeBytes = path.fileSize(),
            release = releaseDao.find(link.id)?.let { Json.encodeToString(MediaLinkReleaseRow.serializer(), it) },
            plannedAt = clock.now(),
        )
        recycledFileDao.insert(row)
        crashes.pass()
        path.moveTo(fs.getPath(row.path))
        crashes.pass()
        finish(row)
        request.subtitles.forEach { recycleSubtitle(it, row, bin) }
        if (!request.keepsRecord) mediaLinkDao.deleteById(link.id)
        crashes.pass()
        return RecycleResult.Moved(checkNotNull(recycledFileDao.find(id)))
    }

    private suspend fun recycleSubtitle(
        subtitle: MediaLink,
        parent: RecycledFileRow,
        bin: Path,
    ) {
        val path = fs.getPath(checkNotNull(subtitle.filePath))
        if (releaseDao.find(subtitle.id)?.origin != ReleaseOrigin.IMPORTED || !path.isVersionOf(subtitle)) return
        val id = RecycledFileId(ObjectId.next())
        val row = parent.copy(
            id = id,
            path = bin.resolve("$id.srt").toString(),
            originalPath = path.toString(),
            mediaLinkId = subtitle.id,
            sizeBytes = path.fileSize(),
            release = releaseDao.find(subtitle.id)?.let { Json.encodeToString(MediaLinkReleaseRow.serializer(), it) },
            parentId = parent.id,
        )
        recycledFileDao.insert(row)
        path.moveTo(fs.getPath(row.path))
        finish(row)
        mediaLinkDao.deleteById(subtitle.id)
    }

    private suspend fun finish(row: RecycledFileRow) = recycledFileDao.finish(row.id, clock.now(), clock.now() + 7.days)

    override suspend fun restore(id: RecycledFileId): RestoreResult {
        crashes.pass()
        if (!isConnected) return RestoreResult.Disconnected
        val row = recycledFileDao.find(id) ?: return RestoreResult.NotFound
        val source = fs.getPath(row.path)
        val path = fs.getPath(row.originalPath)
        if (!source.exists()) return RestoreResult.NotFound
        if (path.exists()) return RestoreResult.PathTaken
        path.parent.createDirectories()
        source.moveTo(path)
        crashes.pass()
        return finishRestore(row)
    }

    private suspend fun finishRestore(row: RecycledFileRow): RestoreResult {
        val release = row.release?.let { Json.decodeFromString(MediaLinkReleaseRow.serializer(), it) }?.copy(versionId = null)
        val link = register(KnownFile(fs.getPath(row.originalPath), row.libraryId, row.metadataIds, release))
        for (subtitle in recycledFileDao.findSubtitles(row.id)) {
            val path = fs.getPath(subtitle.originalPath)
            fs.getPath(subtitle.path).moveTo(path)
            val release = subtitle.release?.let { Json.decodeFromString(MediaLinkReleaseRow.serializer(), it) }
            register(KnownFile(path, row.libraryId, row.metadataIds, release))
            recycledFileDao.delete(subtitle.id)
        }
        recycledFileDao.delete(row.id)
        return RestoreResult.Restored(link)
    }

    override suspend fun deleteRecycled(id: RecycledFileId) {
        val row = recycledFileDao.find(id) ?: return
        fs.getPath(row.path).deleteIfExists()
        recycledFileDao.delete(id)
    }

    override suspend fun finishInterrupted() {
        for (row in recycledFileDao.findUnfinished()) {
            if (fs.getPath(row.path).exists()) finish(row) else recycledFileDao.delete(row.id)
        }
        for (row in recycledFileDao.findAll(ContentAccess.All)) {
            if (!fs.getPath(row.path).exists() && fs.getPath(row.originalPath).exists()) finishRestore(row)
        }
    }
}

/** A client without a protocol: its files are in a folder of the same name as the download. */
internal class FakeContents(
    private val fs: FileSystem,
    private val folder: String,
) : DownloadContents {
    /** What the client says of each download, whether or not the files are really there. */
    val files = mutableMapOf<String, List<ClientFile>>()

    /** Those that somebody has left out in the client. */
    val unwanted = mutableMapOf<String, List<ClientFile>>()
    var isRemoved = false

    /** Why the client keeps what was refused. */
    var keptReason: AcquisitionKeptReason? = null
    var isUnreachable = false
    var isGone = false

    /** Where the client saved some of them instead. */
    val folders = mutableMapOf<String, String>()

    /** Files of other downloads that a client has. */
    val shared = mutableSetOf<Path>()

    fun folderOf(acquisition: AcquisitionRow): Path =
        fs.getPath(folder + (folders[acquisition.id.value] ?: "/downloads/${acquisition.id.value}"))

    override suspend fun isShared(file: Path): Boolean {
        if (isUnreachable) throw DownloadClientException(DownloadClientProblem.UNREACHABLE, "Not now")
        return file in shared
    }

    override suspend fun list(acquisition: AcquisitionRow): List<ClientFile> = files[acquisition.id.value].orEmpty()

    override suspend fun read(acquisition: AcquisitionRow): DownloadContent =
        when {
            isUnreachable -> DownloadContent.Unreachable

            isGone -> DownloadContent.Unavailable(AcquisitionReason.REMOVED_IN_CLIENT)

            // Such clients only have what is still in the folder.
            else -> DownloadContent.Complete(
                folder = folderOf(acquisition).toString(),
                files = list(acquisition).filter { !isRemoved || find(acquisition, it.path) != null },
                unwantedFiles = unwanted[acquisition.id.value].orEmpty(),
            )
        }

    override suspend fun isRemovedAfterwards(acquisition: AcquisitionRow): Boolean = isRemoved

    override suspend fun findReasonToKeep(
        acquisition: AcquisitionRow,
        reason: AcquisitionReason,
    ): AcquisitionKeptReason? = keptReason

    override suspend fun findOtherUse(
        clientId: DownloadClientId,
        key: String,
    ): OtherUse = OtherUse.NONE

    override suspend fun find(
        acquisition: AcquisitionRow,
        path: String,
    ): Path? {
        val folder = folderOf(acquisition)
        return folder.resolve(path).takeIf { it.isPlainFileBelow(folder) }
    }
}

private fun Path.isVersionOf(link: MediaLink): Boolean = fileSize() == link.sizeBytes && getLastModifiedTime().toMillis() == link.modifiedAt

internal fun ids(vararg names: String): List<MetadataId> = names.map(::MetadataId)
