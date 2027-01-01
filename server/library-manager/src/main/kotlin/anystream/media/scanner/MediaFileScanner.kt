/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.media.scanner

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkLabels
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MediaLinkVersion
import anystream.db.MetadataDao
import anystream.db.RenamedTitle
import anystream.db.pojos.toMediaLink
import anystream.di.ServerScope
import anystream.disc.FileVersion
import anystream.disc.discType
import anystream.disc.isDiscFolder
import anystream.disc.readFileVersion
import anystream.disc.toFileVersion
import anystream.library.observability.MediaChangeNotifier
import anystream.library.workers.ExtraLocator
import anystream.library.workers.ShowLocator
import anystream.media.AUDIO_EXTENSIONS
import anystream.media.BOOK_EXTENSIONS
import anystream.media.SUBTITLE_EXTENSIONS
import anystream.media.VIDEO_EXTENSIONS
import anystream.media.file.ExtraClassifier
import anystream.media.file.FileLabels
import anystream.media.file.ReleaseName
import anystream.media.file.TvFileNameParser
import anystream.media.file.folderLabel
import anystream.media.file.parseReleaseName
import anystream.media.file.seasonBehindTitle
import anystream.media.file.titleFile
import anystream.media.processor.SupplementaryFileLinker
import anystream.media.skippedType
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.api.ContentIdContainer
import anystream.models.api.MediaScanResult
import anystream.models.backend.MediaScannerMessage
import anystream.models.backend.MediaScannerState
import anystream.models.filename
import anystream.models.isDisc
import anystream.util.FileUse
import anystream.util.ObjectId
import anystream.util.isHiddenFromLibrary
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.*

@SingleIn(ServerScope::class)
@Inject
class MediaFileScanner(
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val fs: FileSystem,
    private val mediaChangeNotifier: MediaChangeNotifier,
) {
    val fileUse = FileUse()
    private val protectedRoots = ConcurrentHashMap.newKeySet<Path>()

    /** A pending rename with ambiguous disk state must not look like a removal to a later scan. */
    fun protectRename(root: Path) {
        protectedRoots.add(root)
    }

    fun renameProtected(path: Path): Boolean = protectedRoots.any { path.startsWith(it) }

    companion object {
        private val MOVIE_TV_DESCRIPTOR_EXTENSION_MAP = mapOf(
            VIDEO_EXTENSIONS to Descriptor.VIDEO,
            SUBTITLE_EXTENSIONS to Descriptor.SUBTITLE,
        )
        private val AUDIOBOOK_MUSIC_DESCRIPTOR_EXTENSION_MAP = mapOf(
            AUDIO_EXTENSIONS to Descriptor.AUDIO,
        )
        private val BOOK_DESCRIPTOR_EXTENSION_MAP = mapOf(
            BOOK_EXTENSIONS to Descriptor.BOOK,
        )

        /** What the names of themes end with, not every device plays all of them. */
        private val THEME_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav")
        private const val THEME_FOLDER = "theme-music"

        /** Of disks and network storage, which often only the system can read. */
        private val SYSTEM_FOLDERS = setOf("lost+found", "System Volume Information", "\$RECYCLE.BIN", "@eaDir", "#recycle", "@Recycle")

        /** How many files are loaded with one query. */
        private const val MAX_LINKS = 500
    }

    /** Whether two existing paths are on different disks, false when the file system doesn't tell. */
    internal var isOnOtherDisk: (Path, Path) -> Boolean = { path, other ->
        runCatching { path.getAttribute("unix:dev") != other.getAttribute("unix:dev") }.getOrDefault(false)
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val extraLocator = ExtraLocator(libraryDao, mediaLinkDao, fs)
    private val showLocator = ShowLocator(libraryDao, mediaLinkDao, metadataDao, fs, TvFileNameParser())
    private val mediaScannerState = MutableStateFlow<MediaScannerState>(MediaScannerState.Idle)
    private val messageQueue = MutableSharedFlow<MediaScannerMessage>(
        replay = 0,
        extraBufferCapacity = Int.MAX_VALUE,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val state: StateFlow<MediaScannerState> = mediaScannerState.asStateFlow()
    val messages: Flow<MediaScannerMessage> = messageQueue.asSharedFlow()

    private val _removedLinks = MutableSharedFlow<MediaLinkId>(extraBufferCapacity = Int.MAX_VALUE)

    /** The records that were removed or have another file now. Their old files can still exist. */
    val removedLinks: SharedFlow<MediaLinkId> = _removedLinks.asSharedFlow()

    /** Files whose record waits for a new one at the same path. */
    private val waitingPaths = ConcurrentHashMap.newKeySet<String>()

    /** Until [stopWaiting], a scan leaves the record of [path] alone although its file is gone. */
    internal fun waitForNewFile(path: String) {
        waitingPaths += path
    }

    internal fun stopWaiting(path: String) {
        waitingPaths -= path
    }

    /** Another file has the record [id] now, so that what was made from the old one is deleted. */
    internal suspend fun onFileReplaced(id: MediaLinkId) = _removedLinks.emit(id)

    /**
     * Scan the file or directory at the [path] to add [Directory] and
     * [anystream.models.MediaLink] records for all files that can be tracked.
     *
     * TODO: Still used for tests, but should be removed in favor of typed directory and media link params.
     *
     * @param path An absolute file path to a media directory or file.
     */
    internal suspend fun scan(path: Path): MediaScanResult {
        if (!path.isAbsolute) {
            return MediaScanResult.ErrorAbsolutePathRequired
        }
        if (isHiddenBelowRoot(path)) return MediaScanResult.ErrorNothingToScan

        if (path.isDirectory()) return scanDirectory(path, directory = null, parentDirectory = null)
        if (path.notExists() && mediaLinkDao.findByFilePath(path.absolutePathString()) != null) return hideMissingPath(path)
        val attributes = path.readAttributesOrNull() ?: return MediaScanResult.ErrorFileNotFound
        val directory = libraryDao.fetchDirectoryByPath(path.parent.absolutePathString())
            ?: return MediaScanResult.ErrorNotInLibrary
        return DirectoryScan(directory, mediaLinkDao.findAllInDirectory(directory.id)).run {
            scanFile(path, attributes.toFileVersion()).also { saveKnownFiles() }
        }
    }

    /**
     * Scan the directory to update all nested [Directory] and [anystream.models.MediaLink]
     * records for all files that can be tracked.
     *
     * @param directory An existing [Directory] record.
     */
    suspend fun scan(directory: Directory): MediaScanResult {
        val path = fs.getPath(directory.filePath)
        if (isHiddenBelowRoot(path)) return MediaScanResult.ErrorNothingToScan
        return scanDirectory(
            path = path,
            directory = directory,
            parentDirectory = null,
        )
    }

    /** Whether [path] is in a recycle bin or belongs to an unfinished file. */
    private suspend fun isHiddenBelowRoot(path: Path): Boolean {
        if (renameProtected(path)) return true
        val root = findRoot(path) ?: return false
        return root.relativize(path).any { isHiddenFromLibrary(it.name) }
    }

    /**
     * Scan the directory and it's contents at [path] with an optional
     * [directory] record if the directory itself is already tracked.
     *
     * @param path An absolute path string that points to a directory.
     * @param directory An optional database record if the directory is already tracked.
     * @param parentDirectory An optional database record for the parent directory of [path].
     */
    private suspend fun scanDirectory(
        path: Path,
        directory: Directory?,
        parentDirectory: Directory?,
    ): MediaScanResult {
        require(path.isAbsolute) { "scanDirectory path must be absolute: $path" }

        if (path.notExists()) return hideMissingPath(path)
        // Whether it exists is unknown when its disk doesn't answer.
        if (!path.exists()) return MediaScanResult.ErrorFileNotFound
        require(path.isDirectory()) { "scanDirectory path must be directory: $path" }

        val scanName = if (parentDirectory == null) {
            path.name
        } else {
            "${path.parent.name} > ${path.name}"
        }
        addIdOrSetActiveState(scanName)
        return try {
            scanExistingDirectory(path, directory, parentDirectory)
        } finally {
            removeIdOrIdleState(scanName)
        }
    }

    private suspend fun scanExistingDirectory(
        path: Path,
        directory: Directory?,
        parentDirectory: Directory?,
    ): MediaScanResult {
        val startedMessage = if (parentDirectory == null) {
            MediaScannerMessage.ScanDirectoryStarted(path.name, path.absolutePathString())
        } else {
            val parentPath = fs.getPath(parentDirectory.filePath)
            MediaScannerMessage.ScanDirectoryStarted(
                directoryName = parentPath.name,
                directoryPath = parentPath.absolutePathString(),
                childDirectoryName = path.name,
            )
        }
        messageQueue.emit(startedMessage)

        val pathString = path.absolutePathString()
        var resultIdContainer = ContentIdContainer.EMPTY
        val directoryDb = directory
            ?: libraryDao.fetchDirectoryByPath(pathString)
            ?: run {
                val parentDirectoryDb = parentDirectory
                    ?: libraryDao.fetchDirectoryByPath(path.parent.absolutePathString())
                    ?: return MediaScanResult.ErrorNotInLibrary

                val newDirectory = libraryDao.insertDirectory(
                    parentId = parentDirectoryDb.id,
                    libraryId = parentDirectoryDb.libraryId,
                    path = pathString,
                )
                resultIdContainer = resultIdContainer.copy(
                    addedIds = listOf(newDirectory.id.value),
                )
                newDirectory
            }

        // Read before the directory, so that files added by another scan meanwhile aren't taken for missing ones.
        val scan = DirectoryScan(directoryDb, mediaLinkDao.findAllInDirectory(directoryDb.id))
        val knownDirectories = libraryDao.fetchChildDirectories(directoryDb.id)
        val children = path.listOrNull() ?: return MediaScanResult.ErrorFileNotFound
        val isRoot = directoryDb.parentId == null
        if (isRoot && !path.isAvailable() && mediaLinkDao.findByBasePath(pathString).isNotEmpty()) {
            logger.warn("Library root {} is empty, keeping its records", path)
            return MediaScanResult.ErrorFileNotFound
        }

        val isMounted = isOnOtherDisk(path, if (isRoot) path.root else path.parent)
        // Before the files, so that they are never removed when the disk is disconnected later.
        if (isMounted && directoryDb.isMounted != true) libraryDao.setMounted(directoryDb.id, true)

        if (scan.isForVideos()) updateTheme(path, directoryDb, children)

        // Only what could be read is returned, files below directories that couldn't be are left as they are.
        val results = children.map { childPath ->
            val attributes = childPath.readAttributesOrNull()
            when {
                attributes == null -> MediaScanResult.ErrorFileNotFound

                attributes.isDirectory && childPath.leadsToParent() -> MediaScanResult.ErrorNothingToScan

                attributes.isDirectory && childPath.discType != null -> scanDisc(childPath, scan, directoryDb, knownDirectories)

                attributes.isDirectory -> scanDirectory(childPath, null, directoryDb)

                else -> scan.scanFile(childPath, attributes.toFileVersion()).also {
                    if (it is MediaScanResult.ErrorNothingToScan) scan.countSkipped(childPath)
                }
            }
        }
        val subResults = results.filterIsInstance<MediaScanResult.Success>()
        val unread = children.zip(results).filter { (child, result) ->
            (result is MediaScanResult.ErrorFileNotFound || result is MediaScanResult.ErrorDatabaseException) && child.isExpected()
        }
        scan.saveKnownFiles()
        libraryDao.saveSkippedFiles(directoryDb.id, scan.skippedTypes)

        // Without any known file, the disk is disconnected.
        if (!isMounted && directoryDb.isMounted == true && subResults.any { it.mediaLinks.existingIds.isNotEmpty() }) {
            libraryDao.setMounted(directoryDb.id, false)
        }

        val listedPaths = children.map { it.absolutePathString() }.toSet()
        val missingFiles = scan.files.keys.filter { it !in listedPaths && fs.getPath(it).parent == path }
        val missingDirectories = knownDirectories.map(Directory::filePath).filter { it !in listedPaths }
        val removed = hideMissing(path, missingFiles, missingDirectories)

        val message = if (parentDirectory == null) {
            MediaScannerMessage.ScanDirectoryCompleted(directoryDb)
        } else {
            MediaScannerMessage.ScanDirectoryCompleted(parentDirectory, directoryDb)
        }
        messageQueue.emit(message)

        return MediaScanResult
            .Success(
                directories = resultIdContainer,
                mediaLinks = ContentIdContainer.EMPTY,
                unreadPaths = unread.map { (child, _) -> child.absolutePathString() },
            ).merge(subResults + removed)
    }

    /** Find the music for the title in this folder, which is a "theme.mp3" or in a folder called "theme-music". */
    private suspend fun updateTheme(
        path: Path,
        directory: Directory,
        children: List<Path>,
    ) {
        // The folder of a library belongs to no title.
        val parentId = directory.parentId ?: return
        if (path.name.equals(THEME_FOLDER, ignoreCase = true)) {
            // It can be scanned alone when something changed in it.
            val parent = libraryDao.fetchDirectory(parentId) ?: return
            path.parent.listOrNull()?.let { updateTheme(path.parent, parent, it) }
            return
        }
        val theme = children.find { it.nameWithoutExtension.equals("theme", ignoreCase = true) && it.isTheme() }
            ?: children
                .find { it.name.equals(THEME_FOLDER, ignoreCase = true) && it.isDirectory() }
                ?.let { it.listOrNull() ?: return }
                ?.filter { it.isTheme() }
                ?.minByOrNull { it.name }
        libraryDao.saveTheme(directory.id, theme?.absolutePathString())
    }

    private fun Path.isTheme(): Boolean = extension.lowercase() in THEME_EXTENSIONS

    /** Scan a folder called like the one of a disc, which is one video when it has the contents of one. */
    private suspend fun scanDisc(
        path: Path,
        scan: DirectoryScan,
        parentDirectory: Directory,
        knownDirectories: List<Directory>,
    ): MediaScanResult {
        val pathString = path.absolutePathString()
        val isKnown = pathString in scan.files
        val version = try {
            if (!isKnown && !(scan.isForVideos() && path.isDiscFolder())) return scanDirectory(path, null, parentDirectory)
            path.readFileVersion()
        } catch (e: IOException) {
            logger.warn("Failed to read the disc {}", path, e)
            return MediaScanResult.ErrorFileNotFound
        }
        // Older versions took every part of a disc for a video of its own.
        val hasParts = !isKnown && knownDirectories.any { it.filePath == pathString }
        val removed = if (hasParts) listOf(pruneAllPathRecords(path)) else emptyList()
        val result = scan.scanFile(path, version)
        return if (result is MediaScanResult.Success) result.merge(removed) else result
    }

    /**
     * Remove the records of [directory] and everything below it, leaving files on disk. Those with a copy elsewhere
     * are merged with it, the existing ids of the result are these copies.
     */
    suspend fun remove(directory: Directory): MediaScanResult.Success {
        val result = pruneAllPathRecords(fs.getPath(directory.filePath))
        // The stored path may not be normalized.
        libraryDao.deleteDirectory(directory.id)
        return result
    }

    /** Remove the record of one file, leaving it on disk. */
    suspend fun remove(mediaLink: MediaLink) {
        movePositions(listOf(mediaLink))
        if (mediaLinkDao.deleteById(mediaLink.id)) _removedLinks.emit(mediaLink.id)
        mediaLink.metadataId?.let { metadataId ->
            // Subtitles and images alone would keep the title in the library.
            val others = mediaLinkDao.findByMetadataId(metadataId, ContentAccess.All)
            if (others.none { it.descriptor.isMediaFileLink() }) {
                mediaLinkDao.updateMetadataIds(others.map { MediaLinkMetadataUpdate(it.id) })
            }
        }
        SupplementaryFileLinker.linkDirectory(libraryDao, mediaLinkDao, mediaLink.directoryId)
        val libraryId = libraryDao.fetchDirectory(mediaLink.directoryId)?.libraryId ?: return
        mediaLink.rootMetadataId?.let { notifyIfRemoved(it, libraryId) }
    }

    /**
     * Delete the file or disc of [video] from the disk, with the subtitles that are named after it and the folders that
     * are empty without them, and remove their records.
     *
     * @return false when the file is still there or its disk is disconnected, its record is kept then. Files that were
     * changed since the last scan or that another record leads to as well aren't deleted, and neither are changed subtitles.
     */
    suspend fun delete(video: MediaLink): Boolean =
        fileUse.usingFiles {
            if (mediaLinkDao.findById(video.id)?.filePath != video.filePath) return@usingFiles false
            deleteCurrent(video)
        }

    private suspend fun deleteCurrent(video: MediaLink): Boolean {
        if (video.filePath?.let { renameProtected(fs.getPath(it)) } == true) return false
        val path = fs.getPath(video.filePath ?: return false)
        val root = findRoot(path) ?: return false
        if (video.type != MediaLinkType.LOCAL || path == root || path != path.normalize()) return false
        if (!root.isAvailable() || nestedRoots(path).isNotEmpty()) return false
        if (path.notExists()) {
            if (!isDeleted(video)) return false
        } else if (!path.isVersionOf(video) || isUsedByOthers(path, video)) {
            return false
        }
        // The records have to follow once the file is gone.
        return withContext(NonCancellable + Dispatchers.IO) {
            val subtitles = findSubtitlesOnlyFor(video)
            if (!deleteFile(path, video.isDisc)) return@withContext false
            for (subtitle in subtitles) {
                val file = fs.getPath(subtitle.filePath!!)
                // Somebody can have changed them since the last scan as well.
                if (!file.notExists() && !file.isVersionOf(subtitle)) continue
                if (deleteFile(file, isDisc = false)) remove(subtitle)
            }
            deleteEmptyFolders(path.parent, root)
            remove(video)
            removeMissingDirectory(video.directoryId)
            true
        }
    }

    internal fun Path.isVersionOf(link: MediaLink): Boolean =
        runCatching { readFileVersion() == FileVersion(link.sizeBytes!!, link.modifiedAt!!) }.getOrDefault(false)

    /** Whether linked folders or mounts lead from another record to the same file. Hard links are files of their own. */
    internal suspend fun isUsedByOthers(
        path: Path,
        link: MediaLink,
    ): Boolean {
        if (path.isSymbolicLink()) return false
        val hasHardLinks = !link.isDisc && runCatching { (path.getAttribute("unix:nlink") as Int) > 1 }.getOrDefault(true)
        return mediaLinkDao.findPossiblySameFile(link).filter { it.exists() }.any { other ->
            val otherPath = fs.getPath(other.filePath!!)
            otherPath.toRealPath() == path.toRealPath() || (!hasHardLinks && otherPath.isSameFileAs(path))
        }
    }

    /** Copies can have the same name with another extension, the subtitles belong to all of them. */
    internal suspend fun findSubtitlesOnlyFor(video: MediaLink): List<MediaLink> {
        val (videos, others) = mediaLinkDao.findByDirectoryId(video.directoryId).partition { it.descriptor.isMediaFileLink() }
        // Some can be there since the last scan.
        val names = fs
            .getPath(video.filePath!!)
            .parent
            .listOrNull()
            ?.filter { it.extension.lowercase() in VIDEO_EXTENSIONS && it.name != video.filename }
            ?.map { it.nameWithoutExtension }
            ?: return emptyList()
        return others.filter { file ->
            file.descriptor == Descriptor.SUBTITLE &&
                file.type == MediaLinkType.LOCAL &&
                file.filePath != null &&
                SupplementaryFileLinker.isNamedAfter(file, video) &&
                videos.none { it.id != video.id && SupplementaryFileLinker.isNamedAfter(file, it) } &&
                names.none { SupplementaryFileLinker.isSupplementaryName(it, file.filename, file.descriptor) }
        }
    }

    /** Links are deleted instead of what they lead to, but files in linked folders are deleted themselves. Only discs are folders. */
    internal fun deleteFile(
        path: Path,
        isDisc: Boolean,
    ): Boolean =
        try {
            when {
                isDisc && !path.isSymbolicLink() -> path.deleteRecursively()
                path.isDirectory(LinkOption.NOFOLLOW_LINKS) -> return false
                else -> path.deleteIfExists()
            }
            true
        } catch (e: IOException) {
            logger.warn("Failed to delete {}", path, e)
            false
        }

    internal fun deleteEmptyFolders(
        folder: Path,
        root: Path,
    ) {
        val folders = generateSequence(folder, Path::getParent)
            .takeWhile { it != root && it.startsWith(root) && !it.isSymbolicLink() }
        for (current in folders) {
            // It isn't empty, and neither are those above.
            if (runCatching { current.deleteIfExists() }.isFailure) return
        }
    }

    private suspend fun notifyIfRemoved(
        rootId: MetadataId,
        libraryId: LibraryId,
    ) {
        if (!hasMedia(rootId)) mediaChangeNotifier.itemRemoved(libraryId)
    }

    internal suspend fun hasMedia(rootId: MetadataId): Boolean =
        mediaLinkDao.findByRootMetadataIds(listOf(rootId), ContentAccess.All).any { it.descriptor.isMediaFileLink() }

    /** Hide the records of a missing [path], unless its library root is unavailable. */
    private suspend fun hideMissingPath(path: Path): MediaScanResult {
        val root = findRoot(path)
        if (root != null && (path == root || !root.isAvailable())) {
            logger.warn("Library root {} is unavailable, keeping records for {}", root, path)
            return MediaScanResult.ErrorFileNotFound
        }
        return hideMissing(path.parent, emptyList(), listOf(path.absolutePathString()))
    }

    /** Hide [missingFiles] and everything in [missingDirectories], which weren't in the folder [path]. */
    private suspend fun hideMissing(
        path: Path,
        missingFiles: List<String>,
        missingDirectories: List<String>,
    ): MediaScanResult.Success {
        val nothing = MediaScanResult.Success(ContentIdContainer.EMPTY, ContentIdContainer.EMPTY)
        if (missingFiles.isEmpty() && missingDirectories.isEmpty()) return nothing
        val replaced = findReplaced()
        // New files can have taken their places since the folder was read.
        val children = if (path.notExists()) emptyList() else path.listOrNull() ?: return nothing
        val present = children.map { it.absolutePathString() }.toSet()
        val files = missingFiles.filter { it !in present && it !in replaced }
        val directories = missingDirectories.filter { it !in present }
        // The disk can be disconnected while its files are scanned.
        if (findRoot(path)?.isAvailable() == false) return nothing
        val nestedRoots = nestedRoots(path)
        val nestedFiles = directories
            .flatMap { mediaLinkDao.findByBasePath(it, nestedRoots) }
            .mapNotNull(MediaLink::filePath)
            .filter { it !in replaced }
        val mediaLinks = hideMissing(files + nestedFiles)
        val removedDirectories = directories.flatMap { libraryDao.deleteEmptyDirectories(it, nestedRoots) }
        return MediaScanResult.Success(
            directories = ContentIdContainer(removedIds = removedDirectories.map { it.value }),
            mediaLinks = mediaLinks,
        )
    }

    /**
     * Hide the files at [paths] that weren't missing before. Records with a copy of the same file are merged with it,
     * the existing ids of the result are these copies.
     */
    private suspend fun hideMissing(paths: List<String>): ContentIdContainer {
        if (paths.isEmpty()) return ContentIdContainer.EMPTY
        val removed = mediaLinkDao.markMissing(paths, System.currentTimeMillis())
        val links = removed.chunked(MAX_LINKS).flatMap { mediaLinkDao.findByIds(it) }
        links
            .distinctBy(MediaLink::rootMetadataId)
            .forEach { link ->
                val libraryId = libraryDao.fetchDirectory(link.directoryId)?.libraryId
                if (libraryId != null) link.rootMetadataId?.let { notifyIfRemoved(it, libraryId) }
            }
        val disconnected = findDisconnected(includeMounts = true)
        val deleted = links.filter { it.isDeleted(disconnected) }
        val copies = deleted.mapNotNull { mergeWithCopy(it) }
        movePositions(deleted)
        return ContentIdContainer(
            removedIds = removed.map { it.value },
            existingIds = copies.map { it.id.value },
        )
    }

    /** Merges [link] with the only copy of its file, which is returned. */
    private suspend fun mergeWithCopy(
        link: MediaLink,
        excludedIds: Set<MediaLinkId> = emptySet(),
    ): MediaLink? =
        mediaLinkDao
            .findSameVersion(link)
            .filter { it.missingSince == null && it.id !in excludedIds && it.exists() }
            .singleVersionOf(link)
            ?.takeIf { merge(link, it) }

    /** The one with exactly the time of [link], or the only one. Not every disk stores times as precisely. */
    private fun List<MediaLink>.singleVersionOf(link: MediaLink): MediaLink? =
        singleOrNull { it.modifiedAt == link.modifiedAt } ?: singleOrNull()

    private fun MediaLink.exists(): Boolean = filePath?.let { fs.getPath(it).exists() } == true

    /** Gives the positions in [removed] files to the newest other file with the same title, like a better version. */
    private suspend fun movePositions(removed: List<MediaLink>) {
        val removedIds = removed.map(MediaLink::id).toSet()
        for (link in removed) {
            val titleId = link.metadataId?.takeIf { link.descriptor.isMediaFileLink() } ?: continue
            val others = mediaLinkDao
                .findByMetadataId(titleId, ContentAccess.All)
                .filter { it.descriptor.isMediaFileLink() && it.id !in removedIds && it.exists() }
                .sortedByDescending(MediaLink::createdAt)
            for (other in others) {
                if (mediaLinkDao.movePositions(link.id, other.id)) break
            }
        }
    }

    /** Gives the positions in deleted files of the movie or episode [titleId] to one that exists. */
    suspend fun movePositionsOfMissing(titleId: MetadataId) {
        val missing = mediaLinkDao.findMissingByMetadataId(titleId)
        if (missing.isEmpty()) return
        val disconnected = findDisconnected(includeMounts = true)
        movePositions(missing.filter { it.isDeleted(disconnected) })
    }

    private suspend fun merge(
        old: MediaLink,
        new: MediaLink,
    ): Boolean {
        if (!mediaLinkDao.mergeInto(old.id, new.id, titleAfterRename(old, new))) return false
        _removedLinks.emit(old.id)
        return true
    }

    /** The one file that was deleted and had the content of [link], which is where it was moved to. */
    private suspend fun findMoved(link: MediaLink): MediaLink? {
        val path = fs.getPath(link.filePath!!)
        return mediaLinkDao.findSameVersion(link).filter { isDeleted(it) || it.differsInCase(path) }.singleVersionOf(link)
    }

    /** Whether [path] is the same file on a file system that ignores the case. */
    private fun MediaLink.differsInCase(path: Path): Boolean =
        filePath.equals(path.absolutePathString(), ignoreCase = true) &&
            runCatching { fs.getPath(filePath!!).isSameFileAs(path) }.getOrDefault(false)

    private suspend fun isDeleted(link: MediaLink): Boolean = link.isDeleted(findDisconnected(includeMounts = true))

    private fun MediaLink.isDeleted(disconnected: List<Path>): Boolean {
        if (filePath?.let { renameProtected(fs.getPath(it)) } == true) return false
        val path = fs.getPath(filePath ?: return false)
        return path.notExists() && disconnected.none(path::startsWith)
    }

    /**
     * The directories whose disk is not connected, and files that are just being replaced.
     *
     * @param includeMounts also those in a library root that were on a disk of their own, and aren't anymore.
     */
    private suspend fun findDisconnected(includeMounts: Boolean): List<Path> {
        val directories = libraryDao.fetchRootsAndMounts().mapNotNull { directory ->
            val path = fs.getPath(directory.filePath)
            val isRoot = directory.parentId == null
            val isUnmounted = includeMounts && directory.isMounted == true && !isOnOtherDisk(path, if (isRoot) path.root else path.parent)
            path.takeIf { isUnmounted || (isRoot && !path.isAvailable()) }
        }
        return directories + findReplaced().map { fs.getPath(it) }
    }

    /** Files that are gone only until a new one is at the same path, also when the server was restarted since. */
    private suspend fun findReplaced(): Set<String> =
        waitingPaths + mediaLinkDao.findPathsBeingReplaced() + mediaLinkDao.findPathsToRestore()

    /**
     * Remove the records of missing files, which stay hidden when their disk can be disconnected.
     *
     * @param force also remove files of disks in a library folder that are disconnected.
     * @return how many were removed.
     */
    suspend fun removeMissing(
        links: List<MediaLink>,
        force: Boolean,
    ): Int {
        if (links.isEmpty()) return 0
        val disconnected = findDisconnected(includeMounts = !force)
        val deleted = links.filter { it.isDeleted(disconnected) }
        movePositions(deleted)
        val removed = mediaLinkDao.deleteMissing(deleted.map(MediaLink::id))
        removed.forEach { _removedLinks.emit(it) }
        deleted.map(MediaLink::directoryId).distinct().forEach { removeMissingDirectory(it) }
        return removed.size
    }

    internal suspend fun removeMissingDirectory(directoryId: DirectoryId) {
        var directory = libraryDao.fetchDirectory(directoryId) ?: return
        if (directory.parentId == null || !fs.getPath(directory.filePath).notExists()) return
        while (true) {
            val parent = directory.parentId?.let { libraryDao.fetchDirectory(it) } ?: break
            if (parent.parentId == null || !fs.getPath(parent.filePath).notExists()) break
            directory = parent
        }
        libraryDao.deleteEmptyDirectories(directory.filePath, nestedRoots(fs.getPath(directory.filePath)))
    }

    internal suspend fun findRoot(path: Path): Path? =
        libraryDao
            .fetchLibraryRootDirectories()
            .map { fs.getPath(it.filePath) }
            .filter(path::startsWith)
            .maxByOrNull { it.nameCount }

    internal suspend fun nestedRoots(path: Path): List<String> =
        libraryDao
            .fetchLibraryRootDirectories()
            .map { fs.getPath(it.filePath) }
            .filter { it != path && it.startsWith(path) }
            .map { it.absolutePathString() }

    /** Unmounting usually leaves an empty mount point behind, systems and the recycle bin only add hidden files to it. */
    internal fun Path.isAvailable(): Boolean =
        runCatching {
            Files.newDirectoryStream(this).use { children -> children.any { !it.isHidden() && !isHiddenFromLibrary(it.name) } }
        }.getOrDefault(false)

    private fun Path.readAttributesOrNull(): BasicFileAttributes? =
        try {
            readAttributes<BasicFileAttributes>()
        } catch (e: IOException) {
            logger.warn("Failed to read {}", this, e.toString())
            null
        }

    /** Whether this is a link to a folder that contains it, also by way of other links. Its contents would never end. */
    private fun Path.leadsToParent(): Boolean =
        isSymbolicLink() &&
            runCatching {
                val target = toRealPath()
                generateSequence(parent) { it.parent }.any { it.toRealPath() == target }
            }.getOrDefault(true)

    /** Without what is never a part of the library. */
    private fun Path.listOrNull(): List<Path>? =
        try {
            listDirectoryEntries().filterNot { isHiddenFromLibrary(it.name) }
        } catch (e: IOException) {
            logger.warn("Failed to list {}", this, e.toString())
            null
        } catch (e: DirectoryIteratorException) {
            logger.warn("Failed to list {}", this, e.toString())
            null
        }

    /** Whether this should have been read. It can be deleted meanwhile, and systems have folders of their own on every disk. */
    private fun Path.isExpected(): Boolean = !notExists() && name !in SYSTEM_FOLDERS && !runCatching { isHidden() }.getOrDefault(false)

    private suspend fun pruneAllPathRecords(path: Path): MediaScanResult.Success {
        val pathString = path.absolutePathString()
        val nestedRoots = nestedRoots(path)
        // Snapshot impacted root metadata ids and their library ids before
        // deleting so we can fire ItemRemoved for any root that loses its
        // last underlying file.
        val priorLinks = mediaLinkDao.findByBasePath(pathString, nestedRoots)
        val rootInfo: Map<MetadataId, LibraryId?> = priorLinks
            .mapNotNull { link ->
                val rootId = link.rootMetadataId ?: return@mapNotNull null
                val libraryId = libraryDao.fetchDirectory(link.directoryId)?.libraryId
                rootId to libraryId
            }.toMap()
        val links = mediaLinkDao.findByBasePath(pathString, nestedRoots, includeMissing = true)
        val removedIds = links.map(MediaLink::id).toSet()
        val copies = links.mapNotNull { mergeWithCopy(it, excludedIds = removedIds) }
        movePositions(links)
        val deletedMediaLinks = mediaLinkDao.deleteByBasePath(pathString, nestedRoots)
        deletedMediaLinks.forEach { _removedLinks.emit(it) }
        rootInfo.forEach { (rootId, libraryId) ->
            if (libraryId != null) notifyIfRemoved(rootId, libraryId)
        }
        val deletedIds = libraryDao.deleteDirectoriesByBasePath(pathString, nestedRoots)

        return MediaScanResult.Success(
            directories = ContentIdContainer(removedIds = deletedIds.map { it.value }),
            mediaLinks = ContentIdContainer(
                removedIds = removedIds.map { it.value },
                existingIds = copies.map { it.id.value },
            ),
        )
    }

    /** The scan of the files directly in [directory], of which it had [known] before. */
    private inner class DirectoryScan(
        private val directory: Directory,
        known: List<MediaLink>,
    ) {
        val files = known.filter { it.type == MediaLinkType.LOCAL && it.filePath != null }.associateBy { it.filePath!! }
        private var library: Library? = null

        /** Files that were scanned for the first time since their version is stored. */
        private val versions = mutableListOf<MediaLinkVersion>()
        private val changedLabels = mutableListOf<MediaLinkLabels>()
        private val returned = mutableListOf<MediaLink>()

        /** How many files of each type aren't supported. */
        val skippedTypes = mutableMapOf<String, Int>()
        private var root: Path? = null

        private suspend fun findLibrary(): Library? = library ?: libraryDao.fetchLibraryForDirectory(directory.id)?.also { library = it }

        suspend fun isForVideos(): Boolean = findLibrary()?.mediaKind.let { it == MediaKind.MOVIE || it == MediaKind.TV }

        suspend fun countSkipped(path: Path) {
            val type = path.skippedType(findLibrary()?.mediaKind) ?: return
            skippedTypes[type] = (skippedTypes[type] ?: 0) + 1
        }

        /** @param link the record of the file, null for a new one. */
        private suspend fun labelsOf(
            path: Path,
            mediaKind: MediaKind,
            descriptor: Descriptor,
            link: MediaLink? = null,
        ): FileLabels {
            if (!descriptor.isMediaFileLink()) return FileLabels()
            val root = root ?: findRoot(path)?.also { root = it } ?: return FileLabels()
            val file = path.titleFile()
            val labels = ExtraClassifier.classify(file, root, mediaKind)
            val keepsTitle = labels.extraType != null &&
                (isImported(path, link) || (link?.metadataId != null && !isWrongTitle(link, file)))
            return if (keepsTitle) ExtraClassifier.classifyTitle(file, root, mediaKind) else labels
        }

        private suspend fun isImported(
            path: Path,
            link: MediaLink?,
        ): Boolean =
            mediaLinkDao.findImportedTitleIds(path.absolutePathString()).isNotEmpty() ||
                (link != null && mediaLinkDao.hasImportedTitle(link))

        suspend fun scanFile(
            path: Path,
            fileVersion: FileVersion,
        ): MediaScanResult {
            val pathString = path.absolutePathString()
            val link = files[pathString] ?: mediaLinkDao.findByFilePath(pathString) ?: return addFile(path, fileVersion)
            val result = MediaScanResult.Success(
                directories = ContentIdContainer.EMPTY,
                mediaLinks = ContentIdContainer(existingIds = listOf(link.id.value)),
            )
            if (link.type != MediaLinkType.LOCAL) return result
            val version = MediaLinkVersion(link.id, fileVersion.sizeBytes, fileVersion.modifiedAt)
            if (link.missingSince != null) returned += link
            val labels = labelsOf(path, link.mediaKind, link.descriptor, link)
            if (labels != FileLabels(link.extraType, link.edition, link.versionLabel)) {
                changedLabels += MediaLinkLabels(link.id, labels.extraType, labels.edition, labels.versionLabel)
            }
            if (link.sizeBytes == null || link.modifiedAt == null) {
                versions += version
            } else if (link.sizeBytes != version.sizeBytes || link.modifiedAt != version.modifiedAt) {
                // An import can have registered it since the records were read.
                if (!mediaLinkDao.replaceFile(version)) return result
                onFileReplaced(link.id)
                // The file was still copied from its old place before.
                val current = link.copy(sizeBytes = version.sizeBytes, modifiedAt = version.modifiedAt)
                findMoved(current)?.let { merge(it, current) }
            }
            return result
        }

        /** Stores what [scanFile] read about known files at once. */
        suspend fun saveKnownFiles() {
            mediaLinkDao.updateVersions(versions)
            mediaLinkDao.updateLabels(changedLabels)
            if (returned.isEmpty()) return
            val titles = returned.mapNotNull(MediaLink::rootMetadataId).distinct().filterNot { hasMedia(it) }
            mediaLinkDao.clearMissing(returned.map(MediaLink::id))
            titles.forEach { if (hasMedia(it)) mediaChangeNotifier.itemAdded(directory.libraryId) }
        }

        private suspend fun addFile(
            path: Path,
            fileVersion: FileVersion,
        ): MediaScanResult {
            val library = findLibrary() ?: return MediaScanResult.ErrorNotInLibrary

            val descriptorFilters = descriptorExtensionMapFor(library.mediaKind)
                ?: return MediaScanResult.ErrorNothingToScan

            val descriptor = if (path.discType != null) {
                Descriptor.VIDEO
            } else {
                descriptorFilters.firstNotNullOfOrNull { (extensions, descriptor) ->
                    descriptor.takeIf { path.extension.lowercase().run(extensions::contains) }
                }
            } ?: return MediaScanResult.ErrorNothingToScan

            val labels = labelsOf(path, library.mediaKind, descriptor)
            val mediaLink = path.toMediaLink(library.mediaKind, descriptor, directory.id).copy(
                sizeBytes = fileVersion.sizeBytes,
                modifiedAt = fileVersion.modifiedAt,
                extraType = labels.extraType,
                edition = labels.edition,
                versionLabel = labels.versionLabel,
            )
            val imported = findImportedTitle(mediaLink)
            val moved = findMoved(mediaLink)
            if (moved != null && moveFile(moved, mediaLink)) {
                if (imported != null && moved.chosenAt == null) mediaLinkDao.updateMetadataIds(imported.copy(mediaLinkId = moved.id))
                return MediaScanResult.Success(
                    directories = ContentIdContainer.EMPTY,
                    mediaLinks = ContentIdContainer(existingIds = listOf(moved.id.value)),
                )
            }
            try {
                check(mediaLinkDao.insertLink(mediaLink))
                // It isn't guessed again from the name, which only has to tell it to people.
                if (imported != null) mediaLinkDao.updateMetadataIds(imported)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val added = mediaLinkDao.findByFilePath(path.absolutePathString())
                if (added != null && added.id != mediaLink.id) {
                    // Another scan was faster.
                    return MediaScanResult.Success(
                        directories = ContentIdContainer.EMPTY,
                        mediaLinks = ContentIdContainer(existingIds = listOf(added.id.value)),
                    )
                }
                logger.error("Failed to insert media link", e)
                return MediaScanResult.ErrorDatabaseException(e.stackTraceToString())
            }

            return MediaScanResult.Success(
                directories = ContentIdContainer.EMPTY,
                mediaLinks = ContentIdContainer(
                    addedIds = listOf(mediaLink.id.value),
                ),
            )
        }

        /** The title that an import knows for the new file [link], whose own step may still have to follow. */
        private suspend fun findImportedTitle(link: MediaLink): MediaLinkMetadataUpdate? {
            if (link.descriptor != Descriptor.VIDEO) return null
            val ids = mediaLinkDao.findImportedTitleIds(link.filePath!!)
            val title = ids.firstOrNull()?.let { metadataDao.find(it) } ?: return null
            return MediaLinkMetadataUpdate(link.id, title.id, title.rootId ?: title.id, ids.drop(1), link.filePath)
        }

        private suspend fun moveFile(
            moved: MediaLink,
            new: MediaLink,
        ): Boolean {
            val title = moved.rootMetadataId
            val wasVisible = title != null && hasMedia(title)
            val oldLibraryId = libraryDao.fetchDirectory(moved.directoryId)?.libraryId
            if (!mediaLinkDao.moveFile(moved, new, titleAfterRename(moved, new))) return false
            val isVisible = title != null && hasMedia(title)
            val libraryChanged = wasVisible && isVisible && oldLibraryId != directory.libraryId
            if (oldLibraryId != null && ((wasVisible && !isVisible) || libraryChanged)) mediaChangeNotifier.itemRemoved(oldLibraryId)
            if ((!wasVisible && isVisible) || libraryChanged) mediaChangeNotifier.itemAdded(directory.libraryId)
            return true
        }
    }

    /**
     * Whether a file at [path] that looks like an extra isn't the movie or episode of [link]. Older versions took extras
     * for movies, but the names of real ones can look like extras too.
     */
    private suspend fun isWrongTitle(
        link: MediaLink,
        path: Path,
    ): Boolean =
        when {
            ExtraClassifier.isTrailer(path, link.mediaKind) -> true
            link.chosenAt != null -> false
            else -> extraLocator.isNextToTitle(path, link)
        }

    private suspend fun titleAfterRename(
        old: MediaLink,
        new: MediaLink,
    ): RenamedTitle =
        when {
            // Folders are a part of what is known about them, and tags can be changed at the same time.
            old.mediaKind in listOf(MediaKind.MUSIC, MediaKind.AUDIOBOOK, MediaKind.BOOK) && old.metadataId != null -> RenamedTitle.CHECK

            old.metadataId == null || becomesExtra(old, new) || isOtherEpisode(old, new) -> RenamedTitle.FORGET

            old.renamedAt != null || hasOtherName(old, new) -> RenamedTitle.CHECK

            else -> RenamedTitle.KEEP
        }

    /** A movie or episode that looked like an extra before stays one in another folder with extras. */
    private suspend fun becomesExtra(
        old: MediaLink,
        new: MediaLink,
    ): Boolean {
        if (new.extraType == null) return false
        val path = fs.getPath(new.filePath!!).titleFile()
        if (ExtraClassifier.isTrailer(path, new.mediaKind)) return true
        val oldPath = fs.getPath(old.filePath ?: return true).titleFile()
        val root = findRoot(oldPath) ?: return true
        if (ExtraClassifier.classify(oldPath, root, old.mediaKind).extraType != null) return false
        return new.mediaKind == MediaKind.TV || extraLocator.isNextToTitle(path, old)
    }

    /** Renaming an episode is how a wrong number is corrected. */
    private fun isOtherEpisode(
        old: MediaLink,
        new: MediaLink,
    ): Boolean {
        val newEpisode = SupplementaryFileLinker.episodeOf(new) ?: return false
        val oldEpisode = SupplementaryFileLinker.episodeOf(old) ?: return true
        if (oldEpisode.lastEpisodeNumber != newEpisode.lastEpisodeNumber) return true
        if (oldEpisode.absoluteNumber != null && newEpisode.absoluteNumber != null) {
            val oldSeason = seasonOfFolder(old)
            val newSeason = seasonOfFolder(new)
            if (oldSeason != null && newSeason != null && oldSeason != newSeason) return true
        }
        return with(SupplementaryFileLinker) { !oldEpisode.isSameAs(newEpisode) }
    }

    /** Renaming is also how a wrong movie or show is corrected. */
    private suspend fun hasOtherName(
        old: MediaLink,
        new: MediaLink,
    ): Boolean {
        if (!old.descriptor.isMediaFileLink()) return false
        val names = namesOfTitle(new)
        return names.isNotEmpty() && names != namesOfTitle(old)
    }

    /** The names that the movie or show of [link] can have. */
    private suspend fun namesOfTitle(link: MediaLink): List<ReleaseName> {
        val file = fs.getPath(link.filePath ?: return emptyList()).titleFile()
        return when (link.mediaKind) {
            MediaKind.MOVIE -> listOf(parseReleaseName(file.nameWithoutExtension))
            MediaKind.TV -> libraryDao.fetchDirectory(link.directoryId)?.let { showLocator.namesOfShow(it, file) }.orEmpty()
            else -> emptyList()
        }
    }

    /** Files that only have a number belong to the season of their folder. */
    private fun seasonOfFolder(link: MediaLink): Int? {
        val name = fs.getPath(link.filePath ?: return null).parent?.name ?: return null
        return folderLabel(name, season = null)?.season ?: seasonBehindTitle(name)
    }

    private fun descriptorExtensionMapFor(mediaKind: MediaKind) =
        when (mediaKind) {
            MediaKind.MOVIE, MediaKind.TV -> {
                MOVIE_TV_DESCRIPTOR_EXTENSION_MAP
            }

            MediaKind.AUDIOBOOK, MediaKind.MUSIC -> {
                AUDIOBOOK_MUSIC_DESCRIPTOR_EXTENSION_MAP
            }

            MediaKind.BOOK -> {
                BOOK_DESCRIPTOR_EXTENSION_MAP
            }

            else -> {
                logger.warn("No supported file extensions for MediaKind {}", mediaKind)
                null
            }
        }

    private fun addIdOrSetActiveState(directoryName: String) {
        mediaScannerState.update { state ->
            (state as? MediaScannerState.Active ?: MediaScannerState.Active()).run {
                copy(directoryNames = directoryNames + directoryName)
            }
        }
    }

    private fun removeIdOrIdleState(directoryName: String) {
        mediaScannerState.update { state ->
            if (state is MediaScannerState.Active) {
                val updatedDirectoryNames = state.directoryNames - directoryName
                if (updatedDirectoryNames.isEmpty()) {
                    MediaScannerState.Idle
                } else {
                    state.copy(directoryNames = updatedDirectoryNames)
                }
            } else {
                MediaScannerState.Idle
            }
        }
    }
}
