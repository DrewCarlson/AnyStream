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
package anystream.library.workers

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.media.file.ExtraClassifier
import anystream.media.file.folderLabel
import anystream.media.file.normalizedTitle
import anystream.media.file.parseReleaseName
import anystream.media.file.titleFile
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MetadataId
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

/** Finds the movie or show that an extra belongs to, which is the one of the files around it. */
internal class ExtraLocator(
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: MediaLinkDao,
    private val fs: FileSystem,
) {
    /** Null when no such file is linked yet, or when there are several titles. */
    suspend fun findTitle(extra: MediaLink): MetadataId? {
        val file = pathOf(extra.filePath ?: return null)
        val root = findRoot(file) ?: return null
        return findTitles(file, root, extra.mediaKind, mutableMapOf()).singleOrNull()
    }

    /**
     * The extras around [link] that belong to another title since it was linked to [titleId]. Null is for those that
     * could belong to several.
     */
    suspend fun findExtrasToLink(
        link: MediaLink,
        titleId: MetadataId,
    ): Map<MediaLink, MetadataId?> {
        val file = pathOf(link.filePath ?: return emptyMap())
        val root = findRoot(file) ?: return emptyMap()
        var folder = file.parent
        while (folder != root && folder.parent != root && folderLabel(folder.name, season = null) != null) folder = folder.parent
        val extras = if (folder == root) {
            // Next to all files of the library, only the same name connects them.
            val name = file.name
            val firstWord = name.dropWhile { !it.isLetterOrDigit() }.dropWhile(Char::isLetterOrDigit).let(name::removeSuffix)
            mediaLinkDao
                .findOtherExtrasStartingWith(file.resolveSibling(firstWord).toString(), titleId)
                .filter { isNamesake(pathOf(it.filePath!!), file, link.mediaKind) }
        } else {
            mediaLinkDao.findOtherExtrasWithinPath(folder.toString(), titleId)
        }
        val titlesByFolder = mutableMapOf<Path, Set<MetadataId>>()
        return extras
            .associateWith { findTitles(pathOf(it.filePath!!), root, it.mediaKind, titlesByFolder) }
            .filter { (extra, titles) -> titles.isNotEmpty() && titles.singleOrNull() != extra.rootMetadataId }
            .mapValues { (_, titles) -> titles.singleOrNull() }
    }

    /** Whether the [file] of [link], which looks like an extra, is next to the movie or episode that it belongs to then. */
    suspend fun isNextToTitle(
        file: Path,
        link: MediaLink,
    ): Boolean {
        val root = findRoot(file) ?: return false

        fun Map<String, MetadataId>.withoutExtras() =
            filterKeys { it != link.filePath && ExtraClassifier.classify(pathOf(it), root, link.mediaKind).extraType == null }
        var folder = ExtraClassifier.parentFolder(file, root)
        if (folder == file.parent && findNamesakes(file, link.mediaKind).withoutExtras().isNotEmpty()) return true
        if (folder == root || link.mediaKind != MediaKind.MOVIE) return false
        while (true) {
            val titles = mediaLinkDao.findTitlesWithinPath(folder.toString()).withoutExtras()
            if (titles.isEmpty() && isInTitleFolder(folder, root)) {
                folder = folder.parent
                continue
            }
            // Unlike "Animation/Shorts", where the other movies are only in the same category.
            val (name, year) = parseReleaseName(folder.name)
            val isMovieFolder = year != null ||
                titles.keys.any { titleOf(pathOf(it)).startsWith(name.normalizedTitle()) }
            return isMovieFolder && titles.values.distinct().size == 1
        }
    }

    /** @param titlesByFolder what was read already. */
    private suspend fun findTitles(
        file: Path,
        root: Path,
        mediaKind: MediaKind,
        titlesByFolder: MutableMap<Path, Set<MetadataId>>,
    ): Set<MetadataId> {
        var folder = ExtraClassifier.parentFolder(file, root)
        if (folder == file.parent) {
            val namesakes = findNamesakes(file, mediaKind).values.toSet()
            // All files that aren't in a folder of their own are next to each other.
            if (namesakes.size == 1 || folder == root) return namesakes
        }
        while (true) {
            val titles = titlesByFolder.getOrPut(folder) { mediaLinkDao.findTitlesWithinPath(folder.toString()).values.toSet() }
            if (titles.isNotEmpty() || !isInTitleFolder(folder, root)) return titles
            folder = folder.parent
        }
    }

    /** Whether [folder] is only a part of a movie or show, like "Season 1" and "Disc 2". */
    private fun isInTitleFolder(
        folder: Path,
        root: Path,
    ): Boolean = folderLabel(folder.name, season = null) != null && folder.parent != root

    /** The files with the same name, like "Dune (2021) 1080p.mkv" for "Dune (2021)-trailer.mkv", and their titles. */
    private suspend fun findNamesakes(
        file: Path,
        mediaKind: MediaKind,
    ): Map<String, MetadataId> {
        val name = ExtraClassifier.nameWithoutSuffix(file, mediaKind).ifEmpty { return emptyMap() }
        return mediaLinkDao
            .findTitlesStartingWith(file.resolveSibling(name).toString())
            .filterKeys { isNamesake(file, pathOf(it), mediaKind) }
    }

    private fun isNamesake(
        extra: Path,
        file: Path,
        mediaKind: MediaKind,
    ): Boolean {
        val name = ExtraClassifier.nameWithoutSuffix(extra, mediaKind)
        return name.isNotEmpty() && extra.parent == file.parent && file.name.startsWith(name) &&
            !file.name[name.length].isLetterOrDigit() &&
            // "Alien-trailer" doesn't belong to "Alien Resurrection". The number of an episode is enough.
            (mediaKind == MediaKind.TV || titleOf(file) == titleOf(name))
    }

    private fun titleOf(file: Path): String = titleOf(file.nameWithoutExtension)

    private fun titleOf(name: String): String = parseReleaseName(name).title.substringBefore(" - ").normalizedTitle()

    private fun pathOf(filePath: String): Path = fs.getPath(filePath).titleFile()

    private suspend fun findRoot(file: Path): Path? =
        libraryDao
            .fetchLibraryRootDirectories()
            .map { fs.getPath(it.filePath) }
            .filter(file::startsWith)
            .maxByOrNull(Path::getNameCount)
}
