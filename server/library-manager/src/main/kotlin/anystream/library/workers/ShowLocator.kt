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
import anystream.db.MetadataDao
import anystream.media.file.FolderKind
import anystream.media.file.ReleaseName
import anystream.media.file.TvFileNameParser
import anystream.media.file.folderLabel
import anystream.media.file.parseShowName
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.MediaLink
import anystream.models.Metadata
import anystream.models.ProblemCode
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.math.abs

/** What is known about the show of an episode without asking a provider. */
internal sealed interface ShowLocation {
    /** False when the names of the file and its folders leave room for another show. */
    val isCertain: Boolean

    /** Other files of the show are linked to [show] already. */
    data class Linked(
        val show: Metadata,
        override val isCertain: Boolean,
    ) : ShowLocation

    /**
     * The show has the name of [folder].
     *
     * @param parent The folder of the show in case [folder] is a season with an unusual name.
     */
    data class Named(
        val folder: ShowFolder,
        val parent: ShowFolder?,
        override val isCertain: Boolean,
    ) : ShowLocation
}

internal data class ShowFolder(
    val path: Path,
    val name: String,
    val year: Int?,
) {
    fun isNamed(
        title: String,
        titleYear: Int?,
    ): Boolean = isSameTitle(name, year, title, titleYear)
}

/** Finds the folder of the show an episode belongs to, going by the names of the file and its folders. */
internal class ShowLocator(
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: MediaLinkDao,
    private val metadataDao: MetadataDao,
    private val fs: FileSystem,
    private val tvParser: TvFileNameParser,
) {
    /** Null when the [file] in [directory] has no folder of a show. */
    suspend fun locate(
        directory: Directory,
        file: Path,
    ): ShowLocation? {
        val root = rootOf(directory) ?: return null
        val rootPath = fs.getPath(root.filePath)
        val place = placeOf(file, rootPath)
        val folder = place.folder
        // The root itself is the folder of a show when it has nothing but seasons.
        if (folder == null && !hasOnlySeasons(root, file)) return null

        val links = mediaLinkDao
            .findByBasePathAndDescriptors((folder?.path ?: rootPath).toString(), listOf(Descriptor.VIDEO, Descriptor.AUDIO))
            .filter { it.rootMetadataId != null }
            .map { it to placeOf(fs.getPath(it.filePath!!), rootPath) }
        if (folder == null && links.any { (_, other) -> other.folder != null }) return null

        val siblings = links.filter { (_, other) -> other.isSameShow(place) }
        findLinkedShow(folder, siblings.map { (link, _) -> link })?.let { show ->
            val toReview = mediaLinkDao.findIdsWithProblem(folder?.path?.toString() ?: root.filePath, ProblemCode.UNCERTAIN_MATCH)
            val isCertain = siblings.any { (link, other) ->
                link.rootMetadataId == show.id && link.id !in toReview && (place.isCertain || !other.isCertain)
            }
            return ShowLocation.Linked(show, isCertain)
        }
        return folder?.let { ShowLocation.Named(it, place.parent, place.isCertain) }
    }

    private suspend fun rootOf(directory: Directory): Directory? {
        val parentId = directory.parentId ?: return directory
        return libraryDao.fetchDirectory(parentId)?.let { rootOf(it) }
    }

    private suspend fun hasOnlySeasons(
        root: Directory,
        file: Path,
    ): Boolean =
        file.parent.toString() != root.filePath &&
            libraryDao.fetchChildDirectories(root.id).all { folderLabel(fs.getPath(it.filePath).name, season = null) != null }

    /** The show that [siblings], the other files of the show in [folder], are linked to. */
    private suspend fun findLinkedShow(
        folder: ShowFolder?,
        siblings: List<MediaLink>,
    ): Metadata? {
        val shows = siblings.mapNotNull { it.rootMetadataId }.distinct().mapNotNull { metadataDao.find(it) }
        if (folder == null) return shows.singleOrNull()
        // Another title was chosen by hand, unless the show is in a folder next to this one
        // too. Older versions linked files to the show of their neighbors.
        return shows.firstOrNull { folder.isNamed(it.title.orEmpty(), it.firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.year) }
            ?: shows.singleOrNull()?.takeIf { show ->
                mediaLinkDao
                    .findByRootMetadataIds(listOf(show.id))
                    .mapNotNull { link -> link.filePath?.let(fs::getPath) }
                    .filter { it.startsWith(folder.path.parent) }
                    .all { folder.path.fileName in it }
            }
    }

    /**
     * @property folder The likeliest folder of the show, null when there are only seasons.
     * @property parent The next folder that could be the one of the show.
     * @property otherTitle The title in the file name when [folder] has another one.
     */
    private data class Place(
        val folder: ShowFolder?,
        val parent: ShowFolder?,
        val otherTitle: ReleaseName?,
        val isCertain: Boolean,
    ) {
        fun isSameShow(other: Place): Boolean =
            folder?.path == other.folder?.path &&
                (folder?.year == null || other.folder?.year == null || folder.year == other.folder.year) &&
                otherTitle?.title?.normalizedTitle() == other.otherTitle?.title?.normalizedTitle() &&
                (otherTitle?.year == null || other.otherTitle?.year == null || otherTitle.year == other.otherTitle.year)
    }

    private fun placeOf(
        file: Path,
        root: Path,
    ): Place {
        val fileName = file.nameWithoutExtension
        val season = tvParser.parseEpisode(fileName)?.seasonNumber
        val folders = generateSequence(file.parent) { it.parent }.takeWhile { it != root }.toList()
        val (episodeFolders, otherFolders) = folders.partition { tvParser.parseEpisode(it.name) != null }
        val titleInFile = showTitle(fileName, season)
        val title = titleInFile ?: episodeFolders.firstNotNullOfOrNull { showTitle(it.name, season) }

        if (title != null) {
            val named = { folders: List<Path> ->
                folders.map { it.toShowFolder() }.filter { it.isNamed(title.title, title.year) }
            }
            val showFolders = named(otherFolders.filter { !isSeason(it.name, season) })
            // The folder above a season pack has the seasons that are linked already.
            val folder = showFolders.firstOrNull { it.year != null }
                ?: showFolders.lastOrNull()
                ?: named(episodeFolders).firstOrNull()
            if (folder != null) {
                val isCertain = titleInFile != null && folderLabel(folder.path.name, season) == null
                return Place(folder.copy(year = folder.year ?: title.year), null, null, isCertain)
            }
        }

        var isCertain = title == null
        var isShow = false
        val candidates = otherFolders.dropWhile { path ->
            val label = folderLabel(path.name, season) ?: return@dropWhile false
            val isSpecials = label.kind == FolderKind.SPECIALS
            if (!label.isWholeName || (isSpecials && season != 0)) isCertain = false
            // There are shows called "Extras" and "Specials".
            if (isSpecials && season != 0 && (isShow || path == folders.last())) return@dropWhile false
            if (label.kind == FolderKind.SEASON) isShow = true
            true
        }
        val closest = candidates.firstOrNull()?.toShowFolder()
            ?: return Place(episodeFolders.firstOrNull { showTitle(it.name, season) != null }?.toShowFolder(), null, null, false)
        val parent = candidates
            .drop(1)
            .firstOrNull { !isShow && folderLabel(it.name, season) == null }
            ?.toShowFolder()
        val hasSameName = parent != null && closest.isNamed(parent.name, parent.year)
        return Place(
            folder = if (parent != null && hasSameName && closest.year == null) parent else closest,
            parent = parent.takeUnless { hasSameName },
            otherTitle = title,
            isCertain = isCertain,
        )
    }

    /** The title in front of the episode number, null for names like "Staffel 1 - S01E01". */
    private fun showTitle(
        name: String,
        season: Int?,
    ): ReleaseName? =
        tvParser
            .textBeforeEpisode(name)
            ?.let(::parseShowName)
            ?.takeIf { it.title.normalizedTitle().isNotEmpty() && !isSeason(it.title, season) }

    private fun isSeason(
        name: String,
        season: Int?,
    ): Boolean = folderLabel(name, season).let { it != null && it.isWholeName && (it.kind != FolderKind.SPECIALS || season == 0) }

    private fun Path.toShowFolder(): ShowFolder {
        val (title, year) = parseShowName(tvParser.textBeforeEpisode(name) ?: name)
        return ShowFolder(this, title, year)
    }
}

/** Unlike [isUncertainMatch], this doesn't accept titles that only contain the other one. */
internal fun isSameTitle(
    parsedName: String,
    parsedYear: Int?,
    title: String,
    titleYear: Int?,
): Boolean {
    val name = parsedName.normalizedTitle()
    return name.isNotEmpty() && (isTitleWithYear(parsedName, parsedYear, title) || name == title.normalizedTitle()) &&
        !isUncertainMatch(parsedName, parsedYear, title, titleYear)
}

internal fun isUncertainMatch(
    parsedName: String,
    parsedYear: Int?,
    matchTitle: String,
    matchYear: Int?,
): Boolean {
    if (isTitleWithYear(parsedName, parsedYear, matchTitle)) return false
    val yearsDiffer = parsedYear != null && matchYear != null && abs(parsedYear - matchYear) > 1
    val parsed = parsedName.normalizedTitle()
    val found = matchTitle.normalizedTitle()
    val namesDiffer = parsed.isNotEmpty() && found.isNotEmpty() && !parsed.contains(found) && !found.contains(parsed)
    return yearsDiffer || namesDiffer
}

/** The year in "Wonder.Woman.1984" belongs to its title. */
private fun isTitleWithYear(
    name: String,
    year: Int?,
    title: String,
): Boolean = year != null && title.normalizedTitle() == "$name $year".normalizedTitle()

private fun String.normalizedTitle(): String = lowercase().filter(Char::isLetterOrDigit)
