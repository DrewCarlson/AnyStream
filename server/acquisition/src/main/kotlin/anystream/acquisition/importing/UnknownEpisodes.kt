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

import anystream.acquisition.download.ClientFile
import anystream.acquisition.release.EpisodeMatch
import anystream.acquisition.release.ExpectedEpisodes
import anystream.acquisition.release.FileListCheck
import anystream.acquisition.release.ReleaseParser
import anystream.data.parseExtraSuffix
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.ReplaceableFile
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.WantedVersionRow
import anystream.models.api.FileNamePatternField
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Clock

/** Folders of seasons can be in others, but not deeper than that. */
private const val MAX_DEPTH = 4

/** Finds videos of a show that the library doesn't know, like [UnknownFiles] for movies. */
@SingleIn(ServerScope::class)
@Inject
class UnknownEpisodes(
    private val libraryDao: LibraryDao,
    private val importDao: LibraryImportDao,
    private val mediaLinkDao: MediaLinkDao,
    private val fs: FileSystem,
    clock: Clock,
) {
    private val check = FileListCheck(ReleaseParser(clock))

    /** A folder can't be read, so anything could be in it. */
    private class NotReadable : Exception()

    /**
     * Looks into the folder of the show and those below it.
     *
     * @param videos that the library knows. Another file can be at their path by now.
     * @return the episodes that an unknown video can be of. More of them when that isn't clear, so that nothing is downloaded next
     * to a file that nobody has seen.
     */
    internal suspend fun find(
        libraryId: LibraryId,
        version: WantedVersionRow?,
        title: ImportTitle,
        videos: List<ReplaceableFile>,
    ): Set<MetadataId> {
        val all = title.episodes.map { it.id }.toSet()
        val changed = videos.filter { it.hasOtherSize() }.flatMap { it.titleIds }
        val knownPaths = videos.mapNotNull { it.link.filePath }.toSet()
        val known = videos.flatMap { it.titleIds }.toSet()
        val found = changed.toMutableSet()
        for (folder in findFolders(libraryId, version, title, videos)) {
            val files = try {
                runInterruptible(Dispatchers.IO) { if (folder.exists()) findVideos(folder, depth = 0) else emptyList() }
            } catch (_: NotReadable) {
                return all
            }
            for (video in files) {
                if (video.toString() !in knownPaths && isUnknown(video)) found += findEpisodes(video, folder, title, known)
            }
        }
        return found
    }

    /** The one that is set or would be created, and those that have its files. */
    private suspend fun findFolders(
        libraryId: LibraryId,
        version: WantedVersionRow?,
        title: ImportTitle,
        videos: List<ReplaceableFile>,
    ): Set<Path> {
        val named = importDao.find(libraryId)?.let { settings ->
            val names = ImportNames.read(settings.toPatterns(), title.kind)
            if (names.has(FileNamePatternField.TITLE_FOLDER)) names.nameTitleFolder(title.toValues()) else null
        }
        val roots = libraryDao.fetchLibraryRootDirectories(libraryId).map { fs.getPath(it.filePath) }
        val byName = listOfNotNull(version?.folder?.ifBlank { null }, named)
            .distinct()
            .flatMap { name -> roots.mapNotNull { it.resolveBelow(name) } }
        val ofFiles = videos.mapNotNull { file ->
            val path = file.link.filePath?.let(fs::getPath) ?: return@mapNotNull null
            val root = roots.filter(path::startsWith).maxByOrNull { it.nameCount } ?: return@mapNotNull null
            findTitleFolder(path, root, MediaKind.TV)
        }
        return (byName + ofFiles).toSet()
    }

    private fun findVideos(
        folder: Path,
        depth: Int,
    ): List<Path> {
        val entries = try {
            folder.listDirectoryEntries()
        } catch (_: IOException) {
            throw NotReadable()
        }
        return entries.filterNot { it.name.startsWith('.') }.flatMap { entry ->
            when {
                entry.isDirectory() -> if (depth < MAX_DEPTH) findVideos(entry, depth + 1) else emptyList()
                entry.name.fileExtension in VIDEO_EXTENSIONS && entry.isRegularFile() -> listOf(entry)
                else -> emptyList()
            }
        }
    }

    private suspend fun isUnknown(video: Path): Boolean {
        val link = mediaLinkDao.findByFilePath(video.toString()) ?: return true
        return link.missingSince != null || (link.metadataId == null && link.extraType == null)
    }

    private fun findEpisodes(
        video: Path,
        folder: Path,
        title: ImportTitle,
        known: Set<MetadataId>,
    ): Set<MetadataId> {
        val file = ClientFile(0, folder.relativize(video).joinToString("/"), 0)
        if (check.isBonusFile(file) || parseExtraSuffix(video.name.substringBeforeLast('.')) != null) return emptySet()
        val all = title.episodes.map { it.id }.toSet()
        val match = title.numbers?.let { check.findPossibleEpisodes(file, ExpectedEpisodes(all, it)) }
        if (match is EpisodeMatch.Certain && match.episodes.isNotEmpty()) return match.episodes.toSet()
        val possible = (match as? EpisodeMatch.Uncertain)?.possible.orEmpty().flatMap { it.episodes }
        val season = generateSequence(video.parent) { it.parent }.takeWhile { it != folder }.firstNotNullOfOrNull { it.seasonOfFolder }
        // Without the ones that have a file, as these are compared with it anyway.
        val ofFolder = title.episodes.filter { (season == null || it.season == season) && it.id !in known }.map { it.id }
        return ofFolder.toSet() + possible
    }

    private suspend fun ReplaceableFile.hasOtherSize(): Boolean {
        val path = link.filePath?.let(fs::getPath) ?: return false
        val knownBytes = link.sizeBytes ?: return false
        return runInterruptible(Dispatchers.IO) {
            try {
                path.fileSize() != knownBytes
            } catch (_: IOException) {
                false
            }
        }
    }
}
