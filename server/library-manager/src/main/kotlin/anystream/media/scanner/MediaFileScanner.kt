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
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.pojos.toMediaLink
import anystream.di.ServerScope
import anystream.library.observability.MediaChangeNotifier
import anystream.media.AUDIO_EXTENSIONS
import anystream.media.SUBTITLE_EXTENSIONS
import anystream.media.VIDEO_EXTENSIONS
import anystream.media.processor.SupplementaryFileLinker
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.ContentIdContainer
import anystream.models.api.MediaScanResult
import anystream.models.backend.MediaScannerMessage
import anystream.models.backend.MediaScannerState
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.*

@SingleIn(ServerScope::class)
@Inject
class MediaFileScanner(
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val fs: FileSystem,
    private val mediaChangeNotifier: MediaChangeNotifier,
) {
    companion object {
        private val MOVIE_TV_DESCRIPTOR_EXTENSION_MAP = mapOf(
            VIDEO_EXTENSIONS to Descriptor.VIDEO,
            SUBTITLE_EXTENSIONS to Descriptor.SUBTITLE,
        )
        private val AUDIOBOOK_MUSIC_DESCRIPTOR_EXTENSION_MAP = mapOf(
            AUDIO_EXTENSIONS to Descriptor.AUDIO,
        )
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val mediaScannerState = MutableStateFlow<MediaScannerState>(MediaScannerState.Idle)
    private val messageQueue = MutableSharedFlow<MediaScannerMessage>(
        replay = 0,
        extraBufferCapacity = Int.MAX_VALUE,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val state: StateFlow<MediaScannerState> = mediaScannerState.asStateFlow()
    val messages: Flow<MediaScannerMessage> = messageQueue.asSharedFlow()

    private val _removedLinks = MutableSharedFlow<MediaLinkId>(extraBufferCapacity = Int.MAX_VALUE)

    /** The records that were removed, their files can still exist. */
    val removedLinks: SharedFlow<MediaLinkId> = _removedLinks.asSharedFlow()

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

        return if (path.isDirectory()) {
            scanDirectory(path, directory = null, parentDirectory = null)
        } else {
            scanFile(path, directory = null)
        }
    }

    /**
     * Scan the directory to update all nested [Directory] and [anystream.models.MediaLink]
     * records for all files that can be tracked.
     *
     * @param directory An existing [Directory] record.
     */
    suspend fun scan(directory: Directory): MediaScanResult {
        return scanDirectory(
            path = fs.getPath(directory.filePath),
            directory = directory,
            parentDirectory = null,
        )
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

        if (path.exists()) {
            require(path.isDirectory()) { "scanDirectory path must be directory: $path" }
        } else {
            return pruneMissingPath(path)
        }

        val scanName = if (parentDirectory == null) {
            path.name
        } else {
            "${path.parent.name} > ${path.name}"
        }
        addIdOrSetActiveState(scanName)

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

        // TODO: currently only returns information when sub results are successful.
        //  modify this to propagate any errors and include any affected ids in error cases.
        //  this also applies to the pruning process which is done above.
        val subResults =
            path
                .listDirectoryEntries()
                .map { childPath ->
                    if (childPath.isDirectory()) {
                        scanDirectory(childPath, null, directoryDb)
                    } else {
                        scanFile(childPath, directoryDb)
                    }
                }.filterIsInstance<MediaScanResult.Success>()

        val message = if (parentDirectory == null) {
            MediaScannerMessage.ScanDirectoryCompleted(directoryDb)
        } else {
            MediaScannerMessage.ScanDirectoryCompleted(parentDirectory, directoryDb)
        }
        messageQueue.emit(message)
        removeIdOrIdleState(scanName)

        return MediaScanResult
            .Success(
                directories = resultIdContainer,
                mediaLinks = ContentIdContainer.EMPTY,
            ).merge(subResults)
    }

    /** Remove the records of [directory] and everything below it, leaving files on disk. */
    suspend fun remove(directory: Directory): MediaScanResult.Success {
        val result = pruneAllPathRecords(fs.getPath(directory.filePath))
        // The stored path may not be normalized.
        libraryDao.deleteDirectory(directory.id)
        return result
    }

    /** Remove the record of one file, leaving it on disk. */
    suspend fun remove(mediaLink: MediaLink) {
        if (mediaLinkDao.deleteById(mediaLink.id)) _removedLinks.emit(mediaLink.id)
        mediaLink.metadataId?.let { metadataId ->
            // Subtitles and images alone would keep the title in the library.
            val others = mediaLinkDao.findByMetadataId(metadataId)
            if (others.none { it.descriptor.isMediaFileLink() }) {
                mediaLinkDao.updateMetadataIds(others.map { MediaLinkMetadataUpdate(it.id) })
            }
        }
        SupplementaryFileLinker.linkDirectory(libraryDao, mediaLinkDao, mediaLink.directoryId)
        val libraryId = libraryDao.fetchDirectory(mediaLink.directoryId)?.libraryId ?: return
        mediaLink.rootMetadataId?.let { notifyIfRemoved(it, libraryId) }
    }

    private suspend fun notifyIfRemoved(
        rootId: MetadataId,
        libraryId: LibraryId,
    ) {
        if (mediaLinkDao.findByRootMetadataIds(listOf(rootId)).isEmpty()) {
            mediaChangeNotifier.itemRemoved(libraryId)
        }
    }

    /** Prune the records of a missing [path], unless its library root is unavailable. */
    private suspend fun pruneMissingPath(path: Path): MediaScanResult {
        val root = libraryDao
            .fetchLibraryRootDirectories()
            .map { fs.getPath(it.filePath) }
            .filter(path::startsWith)
            .maxByOrNull { it.nameCount }
        if (root != null && (path == root || !root.isAvailable())) {
            logger.warn("Library root {} is unavailable, keeping records for {}", root, path)
            return MediaScanResult.ErrorFileNotFound
        }
        return pruneAllPathRecords(path)
    }

    /** Unmounting usually leaves an empty mount point behind. */
    private fun Path.isAvailable(): Boolean = runCatching { isDirectory() && listDirectoryEntries().isNotEmpty() }.getOrDefault(false)

    private suspend fun pruneAllPathRecords(path: Path): MediaScanResult.Success {
        val pathString = path.absolutePathString()
        val nestedRoots = libraryDao
            .fetchLibraryRootDirectories()
            .map { fs.getPath(it.filePath) }
            .filter { it != path && it.startsWith(path) }
            .map { it.absolutePathString() }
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
        val deletedMediaLinks = mediaLinkDao.deleteByBasePath(pathString, nestedRoots)
        deletedMediaLinks.forEach { _removedLinks.emit(it) }
        rootInfo.forEach { (rootId, libraryId) ->
            if (libraryId != null) notifyIfRemoved(rootId, libraryId)
        }
        val deletedIds = libraryDao.deleteDirectoriesByBasePath(pathString, nestedRoots)

        return MediaScanResult.Success(
            directories = ContentIdContainer(removedIds = deletedIds.map { it.value }),
            mediaLinks = ContentIdContainer(removedIds = deletedMediaLinks.map { it.value }),
        )
    }

    private suspend fun scanFile(
        path: Path,
        directory: Directory?,
    ): MediaScanResult {
        val existingMediaLink = mediaLinkDao.findByFilePath(path.absolutePathString())
        if (existingMediaLink != null) {
            if (!path.exists()) {
                return pruneMissingPath(path)
            }

            return MediaScanResult.Success(
                directories = ContentIdContainer.EMPTY,
                mediaLinks = ContentIdContainer(
                    existingIds = listOf(existingMediaLink.id.value),
                ),
            )
        }

        if (!path.exists() || path.isDirectory()) {
            logger.debug("Media link file is missing {}", path)
            return MediaScanResult.ErrorFileNotFound
        }

        val directoryDb = directory
            ?: libraryDao.fetchDirectoryByPath(path.parent.absolutePathString())
            ?: return MediaScanResult.ErrorNotInLibrary

        val library = libraryDao.fetchLibraryForDirectory(directoryDb.id)
            ?: return MediaScanResult.ErrorNotInLibrary

        val descriptorFilters = descriptorExtensionMapFor(library.mediaKind)
            ?: return MediaScanResult.ErrorNothingToScan

        val descriptor = descriptorFilters.firstNotNullOfOrNull { (extensions, descriptor) ->
            descriptor.takeIf { path.extension.lowercase().run(extensions::contains) }
        } ?: return MediaScanResult.ErrorNothingToScan

        val mediaLink = path.toMediaLink(library.mediaKind, descriptor, directoryDb.id)
        try {
            check(mediaLinkDao.insertLink(mediaLink))
        } catch (e: Throwable) {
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

    private fun descriptorExtensionMapFor(mediaKind: MediaKind) =
        when (mediaKind) {
            MediaKind.MOVIE, MediaKind.TV -> {
                MOVIE_TV_DESCRIPTOR_EXTENSION_MAP
            }

            MediaKind.AUDIOBOOK, MediaKind.MUSIC -> {
                AUDIOBOOK_MUSIC_DESCRIPTOR_EXTENSION_MAP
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
