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

import anystream.data.parseExtraSuffix
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.ReplaceableFile
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.WantedVersionRow
import anystream.models.api.FileNamePatternField
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * Finds videos of movies that the library doesn't know, like after a backup was restored. Such a movie isn't missing, and the import
 * of a new download would stop at its file.
 */
@SingleIn(ServerScope::class)
@Inject
class UnknownFiles(
    private val libraryDao: LibraryDao,
    private val importDao: LibraryImportDao,
    private val mediaLinkDao: MediaLinkDao,
    private val fs: FileSystem,
) {
    /** @param videos that the library knows. Another file can be at their path by now. */
    internal suspend fun hasAny(
        libraryId: LibraryId,
        version: WantedVersionRow?,
        title: ImportTitle,
        videos: List<ReplaceableFile>,
    ): Boolean {
        if (videos.isNotEmpty()) {
            return videos.any { file ->
                file.link.filePath?.let { hasOtherSize(fs.getPath(it), file.link.sizeBytes) } ==
                    true
            }
        }
        val named = importDao.find(libraryId)?.let { settings ->
            val names = ImportNames.read(settings.toPatterns(), title.kind)
            if (names.has(FileNamePatternField.TITLE_FOLDER)) names.nameTitleFolder(title.toValues()) else null
        }
        val folders = listOfNotNull(version?.folder?.ifBlank { null }, named).distinct()
        return libraryDao
            .fetchLibraryRootDirectories(libraryId)
            .flatMap { root -> folders.mapNotNull { fs.getPath(root.filePath).resolveBelow(it) } }
            .any { folder -> findVideos(folder)?.any { isUnknown(it) } ?: true }
    }

    /** Null when the folder can't be read, so anything could be in it. */
    private suspend fun findVideos(folder: Path): List<Path>? =
        runInterruptible(Dispatchers.IO) {
            if (!folder.isDirectory()) return@runInterruptible emptyList()
            try {
                folder.listDirectoryEntries().filter {
                    it.name.fileExtension in VIDEO_EXTENSIONS && !it.name.startsWith('.') &&
                        parseExtraSuffix(it.name.substringBeforeLast('.')) == null && it.isRegularFile()
                }
            } catch (_: IOException) {
                null
            }
        }

    /** One of another title in the same folder isn't meant. */
    private suspend fun isUnknown(video: Path): Boolean {
        val link = mediaLinkDao.findByFilePath(video.toString()) ?: return true
        return link.metadataId == null || link.missingSince != null
    }

    private suspend fun hasOtherSize(
        path: Path,
        knownBytes: Long?,
    ): Boolean =
        knownBytes != null && runInterruptible(Dispatchers.IO) {
            try {
                path.fileSize() != knownBytes
            } catch (_: IOException) {
                false
            }
        }
}
