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
package anystream.library

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.api.LibraryFolderList
import anystream.models.api.ListFilesResponse
import anystream.models.api.MediaScanRequest
import anystream.util.isHiddenFromLibrary
import anystream.util.toHumanReadableSize
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isHidden
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.notExists

/**
 * Read-only view onto libraries, directories, and media link aggregates.
 * Mutation goes through [LibraryCoordinator]; this class only fetches.
 */
@SingleIn(ServerScope::class)
@Inject
class LibraryReader(
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun getLibrary(libraryId: LibraryId): Library? {
        return try {
            libraryDao.fetchLibrary(libraryId)
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun getLibraries(): List<Library> {
        return try {
            libraryDao.all()
        } catch (e: Throwable) {
            logger.error("Failed to fetch libraries", e)
            emptyList()
        }
    }

    suspend fun getLibraryDirectories(libraryId: LibraryId): List<Directory> {
        return libraryDao.fetchDirectoriesByLibrary(libraryId)
    }

    suspend fun getLibraryRootDirectories(libraryId: LibraryId): List<Directory> {
        return libraryDao.fetchLibraryRootDirectories(libraryId)
    }

    suspend fun getDirectory(directoryId: DirectoryId): Directory? {
        return libraryDao.fetchDirectory(directoryId)
    }

    suspend fun listFiles(
        root: String?,
        showFiles: Boolean,
    ): ListFilesResponse {
        val folders: List<String>
        var files = emptyList<String>()
        if (root.isNullOrBlank()) {
            val rootDirectories = libraryDao
                .fetchLibraryRootDirectories()
                .map(Directory::filePath)
            val (foldersList, filesList) = fs.rootDirectories
                .filterNot(Path::isHidden)
                .partition { it.isDirectory() }
            folders = (
                rootDirectories +
                    foldersList
                        .map(Path::absolutePathString)
                        .filterNot(rootDirectories::contains)
            ).sortedBy { it.lowercase() }
            files = filesList.map(Path::absolutePathString).sortedBy { it.lowercase() }
        } else {
            val rootDir = try {
                fs.getPath(root)
            } catch (_: InvalidPathException) {
                null
            }
            if (rootDir == null || rootDir.notExists()) {
                return ListFilesResponse()
            }
            if (rootDir.isDirectory()) {
                val (folderPaths, filePaths) = withContext(Dispatchers.IO) {
                    Files.newDirectoryStream(rootDir).use { stream ->
                        stream
                            .filterNot { it.isHidden() || isHiddenFromLibrary(it.name) }
                            .partition { it.isDirectory() }
                    }
                }
                folders = folderPaths
                    .map { it.absolutePathString() }
                    .sortedBy { it.lowercase() }
                files = filePaths
                    .map { it.absolutePathString() }
                    .sortedBy { it.lowercase() }
            } else {
                folders = listOf(rootDir.absolutePathString())
            }
        }
        return ListFilesResponse(folders, if (showFiles) files else emptyList())
    }

    suspend fun getLibraryFolders(): List<LibraryFolderList.RootFolder> {
        // Avoid `libraryDao.fetchLibrariesAndRootDirectories()`. Its joined
        // SELECT returns a Map<Library, Directory?> where jOOQ's `intoMap`
        // cannot safely split the row across two tables whose columns overlap
        // (LIBRARY.ID vs DIRECTORY.ID, NAME); the produced Library objects
        // carry the Directory's id, silently corrupting downstream work.
        val libraries = try {
            libraryDao.all()
        } catch (e: Throwable) {
            logger.error("Failed to load libraries", e)
            return emptyList()
        }
        val skippedFiles = libraryDao.findSkippedFiles()
        return libraries.flatMap { library ->
            val directories = runCatching { libraryDao.fetchDirectoriesByLibrary(library.id) }
                .getOrDefault(emptyList())
            val byParent = directories.groupBy { it.parentId }
            val roots = directories.filter { it.parentId == null }
            roots.map { rootDirectory ->
                val descendantIds = collectDescendantIds(byParent, rootDirectory.id)
                val (matched, unmatched) = mediaLinkDao.countMatchedUnmatchedByDirectoryIds(descendantIds)
                val filePath: Path? = runCatching { fs.getPath(rootDirectory.filePath) }.getOrNull()
                val fileStore = runCatching { filePath?.let(Files::getFileStore) }.getOrNull()
                val freeSpace = runCatching { fileStore?.usableSpace?.toHumanReadableSize() }
                    .getOrNull()

                LibraryFolderList.RootFolder(
                    libraryId = library.id.value,
                    path = filePath?.absolutePathString() ?: rootDirectory.filePath,
                    mediaKind = library.mediaKind,
                    mediaMatchCount = matched,
                    unmatchedCount = unmatched,
                    sizeOnDisk = null, // TODO: compute via OS APIs
                    freeSpace = freeSpace,
                    skippedTypes = skippedFiles[rootDirectory.id].orEmpty(),
                )
            }
        }
    }

    private fun collectDescendantIds(
        byParent: Map<DirectoryId?, List<Directory>>,
        rootId: DirectoryId,
    ): List<DirectoryId> {
        val result = mutableListOf(rootId)
        val queue = ArrayDeque(listOf(rootId))
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            byParent[current]?.forEach { child ->
                result += child.id
                queue += child.id
            }
        }
        return result
    }

    suspend fun findUnmappedFiles(request: MediaScanRequest): List<String> {
        val contentFile = Path(request.filePath)
        if (!contentFile.exists() || !contentFile.isDirectory()) {
            return emptyList()
        }

        val mediaLinkPaths = mediaLinkDao.findAllFilePaths()
        return contentFile
            .listDirectoryEntries()
            .filterNot { isHiddenFromLibrary(it.name) }
            .map(Path::absolutePathString)
            .filter { filePath ->
                mediaLinkPaths.none { ref ->
                    ref.startsWith(filePath)
                }
            }
    }
}
