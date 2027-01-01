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
package anystream.library.files

import anystream.commands.LifecycleEvent
import anystream.db.FileRegistration
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.RecycledFileDao
import anystream.db.pojos.toMediaLink
import anystream.di.ServerScope
import anystream.disc.discType
import anystream.disc.readFileVersion
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.observability.MediaChangeNotifier
import anystream.library.watcher.FileSystemWatcher
import anystream.library.workers.LifecyclePublisher
import anystream.media.SUBTITLE_EXTENSIONS
import anystream.media.VIDEO_EXTENSIONS
import anystream.media.analyzer.MediaFileAnalyzer
import anystream.media.file.ExtraClassifier
import anystream.media.file.FileLabels
import anystream.media.file.titleFile
import anystream.media.processor.SupplementaryFileLinker
import anystream.media.scanner.MediaFileScanner
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.RecycledFileId
import anystream.models.RecycledFileRow
import anystream.models.ReleaseOrigin
import anystream.models.Stage
import anystream.util.ObjectId
import anystream.util.RECYCLE_BIN
import anystream.util.moveWithoutReplacing
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileSystem
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isSameFileAs
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.notExists
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private val KEPT_FOR = 7.days

private val releaseJson = Json { ignoreUnknownKeys = true }

@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<LibraryFiles>(),
)
@Inject
class DiskLibraryFiles(
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val recycledFileDao: RecycledFileDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val scanner: MediaFileScanner,
    private val watcher: FileSystemWatcher,
    private val analyzer: MediaFileAnalyzer,
    private val queue: JobQueue,
    private val lifecycle: LifecyclePublisher,
    private val mediaChangeNotifier: MediaChangeNotifier,
    private val fs: FileSystem,
    private val clock: Clock,
) : LibraryFiles {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Only one file is moved at a time, renaming is quick. */
    private val lock = Mutex()

    private suspend fun <T> withLibraryFiles(action: suspend () -> T): T = scanner.fileUse.usingFiles { lock.withLock { action() } }

    override suspend fun isConnected(path: Path): Boolean =
        withContext(Dispatchers.IO) {
            val file = path.toAbsolutePath().normalize()
            val root = scanner.findRoot(file)
            root != null && root.isDirectory() && hasExpectedContent(root) && areMountsConnected(file)
        }

    private suspend fun hasExpectedContent(root: Path): Boolean {
        if (with(scanner) { root.isAvailable() }) return true
        // When the only file is just being replaced, the recycle bin still shows that the disk is there.
        val hasBin = runCatching { root.resolve(RECYCLE_BIN).listDirectoryEntries().isNotEmpty() }.getOrDefault(false)
        return hasBin || mediaLinkDao.findByBasePath(root.toString(), scanner.nestedRoots(root)).isEmpty()
    }

    private suspend fun areMountsConnected(file: Path): Boolean =
        libraryDao
            .fetchRootsAndMounts()
            .filter { it.isMounted == true }
            .all { directory ->
                val mount = fs.getPath(directory.filePath)
                !file.startsWith(mount) || (
                    mount.isDirectory() && scanner.isOnOtherDisk(mount, if (directory.parentId == null) mount.root else mount.parent)
                )
            }

    override fun hold(path: Path): AutoCloseable = watcher.hold(path)

    override suspend fun measure(path: Path): MeasuredFile? = analyzer.measure(path)

    override suspend fun register(file: KnownFile): MediaLink = scanner.fileUse.usingFiles { register(file, recordId = null) }

    /** @param recordId used when there is no record of the path and it's free. */
    private suspend fun register(
        file: KnownFile,
        recordId: MediaLinkId?,
    ): MediaLink {
        val path = file.path.toAbsolutePath().normalize()
        val root = requireNotNull(findRootDirectory(path, file.libraryId)) { "The file isn't in the library" }
        val title = requireNotNull(metadataDao.find(file.titleIds.first())) { "The title doesn't exist" }
        val descriptor = when {
            path.discType != null || path.extension.lowercase() in VIDEO_EXTENSIONS -> Descriptor.VIDEO
            path.extension.lowercase() in SUBTITLE_EXTENSIONS -> Descriptor.SUBTITLE
            else -> throw IllegalArgumentException("Only videos and subtitles can be added")
        }
        val library = checkNotNull(libraryDao.fetchLibrary(file.libraryId))
        val version = withContext(Dispatchers.IO) { path.readFileVersion() }
        val directory = addDirectories(root, path.parent)
        val labels = if (descriptor == Descriptor.VIDEO) {
            withContext(Dispatchers.IO) { ExtraClassifier.classifyTitle(path.titleFile(), fs.getPath(root.filePath), library.mediaKind) }
        } else {
            FileLabels()
        }
        val rootId = title.rootId ?: title.id
        val new = path.toMediaLink(library.mediaKind, descriptor, directory.id)
        val link = new.copy(
            id = recordId?.takeIf { mediaLinkDao.findById(it) == null } ?: new.id,
            metadataId = title.id,
            rootMetadataId = rootId,
            sizeBytes = version.sizeBytes,
            modifiedAt = version.modifiedAt,
            edition = labels.edition,
            versionLabel = labels.versionLabel,
        )
        val present = mediaLinkDao.findByFilePath(path.toString())
        val wasVisible = scanner.hasMedia(rootId)
        // What follows belongs to the record, so it isn't left out when the import is cancelled.
        return withContext(NonCancellable) {
            val registration = FileRegistration(link, file.titleIds.drop(1), file.release, file.acquisitionId, file.fileIndex)
            val stored = mediaLinkDao.registerFile(registration)
            scanner.stopWaiting(path.toString())
            if (present != null && (present.sizeBytes != version.sizeBytes || present.modifiedAt != version.modifiedAt)) {
                // It has another record when the old file had another title.
                scanner.onFileReplaced(present.id)
            }
            if (descriptor == Descriptor.VIDEO) {
                scanner.movePositionsOfMissing(title.id)
                submit(Stage.ANALYZE, stored, file.libraryId)
                lifecycle.emit(LifecycleEvent.Identified(stored.id, title.id))
                if (present == null || !wasVisible) mediaChangeNotifier.itemAdded(file.libraryId)
            } else {
                mediaLinkDao.setLifecycleState(stored.id, LifecycleState.READY)
            }
            SupplementaryFileLinker.linkDirectory(libraryDao, mediaLinkDao, directory.id)
            stored
        }
    }

    private suspend fun findRootDirectory(
        path: Path,
        libraryId: LibraryId?,
    ): Directory? =
        libraryDao
            .fetchLibraryRootDirectories(libraryId)
            .filter { fs.getPath(it.filePath).let { root -> path != root && path.startsWith(root) } }
            .maxByOrNull { fs.getPath(it.filePath).nameCount }

    /** The record of [folder], with those of all folders between it and the [root]. */
    private suspend fun addDirectories(
        root: Directory,
        folder: Path,
    ): Directory {
        val rootPath = fs.getPath(root.filePath)
        val folders = generateSequence(folder) { it.parent }.takeWhile { it != rootPath }.toList().asReversed()
        return folders.fold(root) { parent, path -> addDirectory(parent, path) }
    }

    private suspend fun addDirectory(
        parent: Directory,
        path: Path,
    ): Directory {
        val directory = libraryDao.fetchDirectoryByPath(path.toString())
            ?: try {
                libraryDao.insertDirectory(parent.id, parent.libraryId, path.toString())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A scan was faster.
                libraryDao.fetchDirectoryByPath(path.toString()) ?: throw e
            }
        // Like a scan, so that its files aren't removed when the disk is disconnected later.
        val isMounted = directory.isMounted == true
        if (!isMounted && scanner.isOnOtherDisk(path, path.parent)) libraryDao.setMounted(directory.id, true)
        return directory
    }

    private suspend fun submit(
        stage: Stage,
        link: MediaLink,
        libraryId: LibraryId,
    ) {
        queue.submit(
            NewJobRow(
                stage = stage,
                targetKind = TargetKind.MEDIA_LINK,
                targetId = link.id.value,
                targetPath = "/${link.directoryId.value}/${link.id.value}",
                libraryId = libraryId,
                directoryId = link.directoryId,
                trigger = JobTrigger.AUTO,
                nextAttemptAt = System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun recycle(request: RecycleRequest): RecycleResult =
        withLibraryFiles {
            withContext(Dispatchers.IO) {
                try {
                    recycleFile(request)
                } catch (e: IOException) {
                    logger.warn("Failed to move the file {} to the recycle bin", request.link.id, e)
                    RecycleResult.Refused(RecycleRefusal.NOT_WRITABLE)
                }
            }
        }

    private suspend fun recycleFile(request: RecycleRequest): RecycleResult {
        val link = request.link
        val path = fs.getPath(link.filePath ?: return RecycleResult.NotFound)
        val root = scanner.findRoot(path)
        val isFileOfLibrary = root != null && path != root && link.type == MediaLinkType.LOCAL &&
            path == path.normalize() && scanner.nestedRoots(path).isEmpty()
        if (!isFileOfLibrary) return RecycleResult.Refused(RecycleRefusal.CHANGED)
        if (!isConnected(path)) return RecycleResult.Refused(RecycleRefusal.DISCONNECTED)

        // The server was stopped before it could store that the file was moved, or before it was moved.
        val (moved, planned) = recycledFileDao
            .findUnfinished()
            .filter { it.originalPath == link.filePath }
            .partition { fs.getPath(it.path).exists(NOFOLLOW_LINKS) }
        moved.forEach { finish(it) }

        if (path.notExists(NOFOLLOW_LINKS)) {
            planned.forEach { recycledFileDao.delete(it.id) }
            val earlier = findRecycled(link)
            if (request.keepsRecord) scanner.waitForNewFile(path.toString())
            if (request.keepsRecord &&
                earlier != null
            ) {
                withContext(NonCancellable) { moveSubtitles(request.subtitles, request, root, earlier) }
            }
            if (!request.keepsRecord) withContext(NonCancellable) { finishRemoval(request, path, root, earlier) }
            return earlier?.let { RecycleResult.Moved(it) } ?: RecycleResult.NotFound
        }
        if (!path.exists(NOFOLLOW_LINKS)) return RecycleResult.Refused(RecycleRefusal.DISCONNECTED)
        if (!with(scanner) { path.isVersionOf(link) }) return RecycleResult.Refused(RecycleRefusal.CHANGED)
        if (scanner.isUsedByOthers(path, link)) return RecycleResult.Refused(RecycleRefusal.USED_BY_OTHERS)
        planned.forEach { recycledFileDao.delete(it.id) }

        return withContext(NonCancellable) {
            // Before it's gone, a scan can come at any time.
            if (request.keepsRecord) scanner.waitForNewFile(path.toString())
            val release = releaseDao.find(link.id)?.let { releaseJson.encodeToString(MediaLinkReleaseRow.serializer(), it) }
            val file = moveToBin(path, root) { id, target -> createRow(id, target, request, link, release, parentId = null) }
            if (file == null) {
                scanner.stopWaiting(path.toString())
                return@withContext RecycleResult.Refused(RecycleRefusal.NOT_WRITABLE)
            }
            if (request.keepsRecord) moveSubtitles(request.subtitles, request, root, file) else finishRemoval(request, path, root, file)
            RecycleResult.Moved(file)
        }
    }

    /** The entry of [link] when it was moved already, but the caller doesn't know that because the server was stopped. */
    private suspend fun findRecycled(link: MediaLink): RecycledFileRow? =
        recycledFileDao.findAll(ContentAccess.All).firstOrNull {
            it.mediaLinkId == link.id && it.originalPath == link.filePath && it.sizeBytes == link.sizeBytes &&
                fs.getPath(it.path).exists(NOFOLLOW_LINKS)
        }

    private suspend fun createRow(
        id: RecycledFileId,
        target: Path,
        request: RecycleRequest,
        link: MediaLink,
        release: String?,
        parentId: RecycledFileId?,
    ): RecycledFileRow =
        RecycledFileRow(
            id = id,
            libraryId = checkNotNull(libraryDao.fetchLibraryForDirectory(link.directoryId)).id,
            parentId = parentId,
            path = target.toString(),
            originalPath = checkNotNull(link.filePath),
            mediaLinkId = link.id,
            rootMetadataId = request.link.rootMetadataId ?: request.link.metadataId,
            metadataIds = request.titleIds,
            title = request.title,
            sizeBytes = link.sizeBytes ?: 0,
            modifiedAt = link.modifiedAt,
            release = release,
            chosenAt = link.chosenAt,
            isNumberFromName = link.isNumberFromName,
            plannedAt = clock.now(),
        )

    /** @return null when the file is still at its place. */
    private suspend fun moveToBin(
        path: Path,
        root: Path,
        createRow: suspend (RecycledFileId, Path) -> RecycledFileRow,
    ): RecycledFileRow? {
        for (folder in findBinFolders(path, root)) {
            val bin = folder.resolve(RECYCLE_BIN)
            try {
                if (bin.notExists(NOFOLLOW_LINKS)) bin.createDirectory()
            } catch (e: IOException) {
                logger.warn("Failed to create the recycle bin in {}", folder, e)
                continue
            }
            // The files would end up somewhere else.
            if (!bin.isDirectory(NOFOLLOW_LINKS)) continue
            val id = RecycledFileId(ObjectId.next())
            val extension = path.extension.takeIf { path.discType == null && it.isNotEmpty() }
            val target = bin.resolve(listOfNotNull(id.value, extension).joinToString("."))
            val row = createRow(id, target)
            recycledFileDao.insert(row)
            try {
                watcher.hold(path).use { path.moveTo(target, ATOMIC_MOVE) }
            } catch (e: IOException) {
                logger.warn("Failed to move a file to the recycle bin in {}", folder, e)
                recycledFileDao.delete(id)
                deleteEmptyBin(bin)
                continue
            }
            return finish(row)
        }
        return null
    }

    /**
     * The highest folder on the disk of the file, where nothing has to be copied. Below it are others for file systems that look
     * like the same disk, but refuse to move files between them.
     */
    private fun findBinFolders(
        path: Path,
        root: Path,
    ): List<Path> {
        val folders = generateSequence(path.parent) { it.parent }.takeWhile { it.startsWith(root) }.toList()
        val highest = folders.indexOfFirst { it == root || scanner.isOnOtherDisk(it, it.parent) }
        return folders.take(highest + 1).asReversed()
    }

    private suspend fun finish(row: RecycledFileRow): RecycledFileRow {
        val now = clock.now()
        recycledFileDao.finish(row.id, now, now + KEPT_FOR)
        return row.copy(movedAt = now, deleteAt = now + KEPT_FOR)
    }

    /**
     * Only those that the server has imported. Somebody can have changed them since, whether or not a scan has seen that.
     *
     * @param file the entry of their video, with which they are restored.
     */
    private suspend fun moveSubtitles(
        subtitles: List<MediaLink>,
        request: RecycleRequest,
        root: Path,
        file: RecycledFileRow,
    ) {
        for (subtitle in subtitles) {
            val path = fs.getPath(subtitle.filePath ?: continue)
            val release = releaseDao.find(subtitle.id)?.takeIf { it.origin == ReleaseOrigin.IMPORTED } ?: continue
            if (path.exists(NOFOLLOW_LINKS)) {
                if (!with(scanner) { path.isVersionOf(subtitle) }) continue
                val stored = releaseJson.encodeToString(MediaLinkReleaseRow.serializer(), release)
                moveToBin(path, root) { id, target -> createRow(id, target, request, subtitle, stored, file.id) } ?: continue
            }
            scanner.remove(subtitle)
        }
    }

    /**
     * Removes the record of a file that is gone, after its positions went to the new one.
     *
     * @param file its entry, to which the subtitles belong. They stay when it's null.
     */
    private suspend fun finishRemoval(
        request: RecycleRequest,
        path: Path,
        root: Path,
        file: RecycledFileRow?,
    ) {
        val link = request.link
        if (file != null && link.descriptor == Descriptor.VIDEO) {
            moveSubtitles((scanner.findSubtitlesOnlyFor(link) + request.subtitles).distinctBy { it.id }, request, root, file)
        }
        scanner.deleteEmptyFolders(path.parent, root)
        // It can have been hidden or merged with another one by a scan.
        mediaLinkDao.findById(link.id)?.takeIf { it.filePath == link.filePath }?.let { current ->
            request.replacedBy?.takeIf { it != current.id }?.let { new ->
                if (mediaLinkDao.movePositions(current.id, new)) mediaLinkDao.moveDownloadedSubtitles(current.id, new)
            }
            scanner.remove(current)
        }
        scanner.removeMissingDirectory(link.directoryId)
        scanner.stopWaiting(path.toString())
    }

    override suspend fun restore(id: RecycledFileId): RestoreResult =
        withLibraryFiles {
            withContext(Dispatchers.IO) {
                val row = recycledFileDao.find(id)?.takeIf { it.parentId == null } ?: return@withContext RestoreResult.NotFound
                val result = try {
                    restoreFile(row)
                } catch (e: IOException) {
                    logger.warn("Failed to restore the file {}", row.id, e)
                    RestoreResult.NotWritable
                }
                // Nothing else will take its place now.
                scanner.stopWaiting(row.originalPath)
                result
            }
        }

    private suspend fun restoreFile(row: RecycledFileRow): RestoreResult {
        val source = fs.getPath(row.path)
        val path = fs.getPath(row.originalPath)
        val library = findRootDirectory(path, libraryId = null)
        if (library == null || !isConnected(path)) return RestoreResult.Disconnected
        if (!source.exists(NOFOLLOW_LINKS)) {
            if (!source.notExists(NOFOLLOW_LINKS)) return RestoreResult.Disconnected
            if (!isAtOldPath(row)) {
                recycledFileDao.delete(row.id)
                return RestoreResult.NotFound
            }
            // It was moved back, but the server was stopped before it was stored.
            return withContext(NonCancellable) { finishRestore(row, path, library) }
        }
        // The server can have been stopped between both steps of moving it back.
        val isHalfMoved = path.exists(NOFOLLOW_LINKS) && runCatching { source.isSameFileAs(path) }.getOrDefault(false)
        if (!isHalfMoved && !path.notExists(NOFOLLOW_LINKS)) {
            return if (path.exists(NOFOLLOW_LINKS)) RestoreResult.PathTaken else RestoreResult.Disconnected
        }
        return withContext(NonCancellable) {
            if (moveBack(source, path)) finishRestore(row, path, library) else RestoreResult.NotWritable
        }
    }

    /** Moving a file changes neither its size nor its time, which isn't known for every entry. */
    private fun isAtOldPath(row: RecycledFileRow): Boolean =
        runCatching {
            val version = fs.getPath(row.originalPath).readFileVersion()
            version.sizeBytes == row.sizeBytes && (row.modifiedAt == null || version.modifiedAt == row.modifiedAt)
        }.getOrDefault(false)

    private suspend fun moveBack(
        source: Path,
        path: Path,
    ): Boolean {
        scanner.waitForNewFile(path.toString())
        return try {
            path.parent.createDirectories()
            watcher.hold(path).use { moveWithoutReplacing(source, path) }
            true
        } catch (e: IOException) {
            logger.warn("Failed to move a file out of the recycle bin", e)
            scanner.findRoot(path)?.let { scanner.deleteEmptyFolders(path.parent, it) }
            scanner.stopWaiting(path.toString())
            false
        }
    }

    private suspend fun finishRestore(
        row: RecycledFileRow,
        path: Path,
        root: Directory,
    ): RestoreResult {
        val existing = metadataDao.findAllByIds(row.metadataIds).map { it.id }.toSet()
        val titleIds = row.metadataIds.filter { it in existing }
        val link = if (titleIds.isEmpty()) {
            addUnknown(path, root) ?: return RestoreResult.NotWritable
        } else {
            register(KnownFile(path, root.libraryId, titleIds, row.release?.let(::readRelease)), row.mediaLinkId)
        }
        row.chosenAt?.takeIf { titleIds.isNotEmpty() }?.let { mediaLinkDao.setChosen(link.id, it, row.isNumberFromName) }
        for (subtitle in recycledFileDao.findSubtitles(row.id)) {
            restoreSubtitle(subtitle, root.libraryId, titleIds)
        }
        recycledFileDao.delete(row.id)
        deleteEmptyBin(fs.getPath(row.path).parent)
        return RestoreResult.Restored(link)
    }

    /** The wanted version can have changed since, so the file belongs to none. */
    private fun readRelease(json: String): MediaLinkReleaseRow? =
        try {
            releaseJson.decodeFromString(MediaLinkReleaseRow.serializer(), json).copy(versionId = null)
        } catch (_: SerializationException) {
            logger.warn("Failed to read what is known about the release of a restored file")
            null
        }

    /** Its title was removed meanwhile, so it's added like any new file. */
    private suspend fun addUnknown(
        path: Path,
        root: Directory,
    ): MediaLink? {
        addDirectories(root, path.parent)
        scanner.scan(path)
        return mediaLinkDao.findByFilePath(path.toString())?.also { submit(Stage.IDENTIFY, it, root.libraryId) }
    }

    /** Without it the video can still be played, so a problem with it is only logged. */
    private suspend fun restoreSubtitle(
        row: RecycledFileRow,
        libraryId: LibraryId,
        titleIds: List<MetadataId>,
    ) {
        val source = fs.getPath(row.path)
        val path = fs.getPath(row.originalPath)
        try {
            val isBack = !source.exists(NOFOLLOW_LINKS) && isAtOldPath(row)
            // The entry stays until it expires when there is another file.
            if (!isBack && !(source.exists(NOFOLLOW_LINKS) && path.notExists(NOFOLLOW_LINKS) && moveBack(source, path))) return
            if (titleIds.isNotEmpty()) register(KnownFile(path, libraryId, titleIds, row.release?.let(::readRelease)), row.mediaLinkId)
            recycledFileDao.delete(row.id)
        } catch (e: IOException) {
            logger.warn("Failed to restore the subtitles {}", row.id, e)
        } finally {
            scanner.stopWaiting(path.toString())
        }
    }

    override suspend fun deleteRecycled(id: RecycledFileId) {
        withLibraryFiles {
            withContext(NonCancellable + Dispatchers.IO) {
                val row = recycledFileDao.find(id) ?: return@withContext
                recycledFileDao.findSubtitles(id).forEach { deleteFromBin(it) }
                deleteFromBin(row)
            }
        }
    }

    private suspend fun deleteFromBin(row: RecycledFileRow) {
        val path = fs.getPath(row.path)
        val bin = path.parent
        if (path != path.normalize() || bin?.name != RECYCLE_BIN || bin.isSymbolicLink()) {
            logger.warn("The file {} isn't in a recycle bin", row.id)
            recycledFileDao.delete(row.id)
            return
        }
        if (path.exists(NOFOLLOW_LINKS)) {
            if (!scanner.deleteFile(path, isDisc = path.isDirectory(NOFOLLOW_LINKS))) return
        } else if (scanner.findRoot(path) != null && !isConnected(path)) {
            // It's deleted when the disk is back.
            return
        }
        recycledFileDao.delete(row.id)
        deleteEmptyBin(bin)
    }

    private fun deleteEmptyBin(bin: Path) {
        if (!bin.isDirectory(NOFOLLOW_LINKS)) return
        try {
            bin.deleteIfExists()
        } catch (_: DirectoryNotEmptyException) {
            // There are other files.
        } catch (e: IOException) {
            logger.warn("Failed to delete the empty recycle bin {}", bin, e)
        }
    }

    override suspend fun finishInterrupted() {
        withLibraryFiles {
            withContext(Dispatchers.IO) {
                recycledFileDao.findUnfinished().forEach { row ->
                    continueWithOthers(row) { finishMove(row) }
                }
                // Only files that were moved back aren't in the bin, but at their old path.
                recycledFileDao.findAll(ContentAccess.All).forEach { row ->
                    continueWithOthers(row) {
                        if (fs.getPath(row.path).notExists(NOFOLLOW_LINKS) && isAtOldPath(row)) restoreFile(row)
                    }
                }
            }
        }
        mediaLinkDao.findImportedWithoutJob().forEach { link ->
            libraryDao.fetchLibraryForDirectory(link.directoryId)?.let { submit(Stage.ANALYZE, link, it.id) }
        }
    }

    private suspend fun finishMove(row: RecycledFileRow) {
        val path = fs.getPath(row.path)
        val original = fs.getPath(row.originalPath)
        when {
            path.exists(NOFOLLOW_LINKS) -> finish(row)

            // It wasn't moved yet, which is done again by whoever wanted it.
            original.exists(NOFOLLOW_LINKS) -> recycledFileDao.delete(row.id)

            isConnected(original) -> recycledFileDao.delete(row.id)
        }
    }

    private suspend fun continueWithOthers(
        row: RecycledFileRow,
        action: suspend () -> Unit,
    ) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Failed to finish moving the file {}", row.id, e)
        }
    }
}
