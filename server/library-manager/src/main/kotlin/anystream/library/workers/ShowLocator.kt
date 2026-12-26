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
import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.media.file.ReleaseName
import anystream.media.file.TvFileNameParser
import anystream.media.file.episodeTitle
import anystream.media.file.folderLabel
import anystream.media.file.foldersBelow
import anystream.media.file.normalizedTitle
import anystream.media.file.parseEpisode
import anystream.media.file.parseShowName
import anystream.media.file.seasonBehindTitle
import anystream.media.file.titleFile
import anystream.metadata.core.api.ProviderMatch
import anystream.models.ContentAccess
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

/** The season of files that don't tell it, no folder is called like that. */
internal const val UNKNOWN_SEASON = -1

/** What is known about the show of an episode without asking a provider. */
internal sealed interface ShowLocation {
    /** False when the names of the file and its folders leave room for another show. */
    val isCertain: Boolean

    /**
     * Other files of the show are linked to [show] already.
     *
     * @property folder Null when the root of the library is the folder of the show.
     * @property wasThere Whether these files were there before the file was moved to them.
     * @property isChosen Whether the user chose the title of one of these files.
     */
    data class Linked(
        val show: Metadata,
        val folder: ShowFolder?,
        val wasThere: Boolean,
        val isChosen: Boolean,
        override val isCertain: Boolean,
    ) : ShowLocation

    /**
     * The show has the name of [folder].
     *
     * @param parent The folder of the show in case [folder] is a season with an unusual name.
     * @param renamedShow The show of the other files in [folder], which were renamed and not looked up since.
     */
    data class Named(
        val folder: ShowFolder,
        val parent: ShowFolder?,
        override val isCertain: Boolean,
        val renamedShow: Metadata?,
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
    /** Which episode the [file] in [directory] is, going by its name and the season of its folder. */
    suspend fun parseEpisode(
        directory: Directory,
        file: Path,
    ): EpisodeFile? {
        val root = rootOf(directory) ?: return null
        return tvParser.parseEpisode(file, file.foldersBelow(fs.getPath(root.filePath)))
    }

    /** The names that the show of the [file] in [directory] can have. */
    suspend fun namesOfShow(
        directory: Directory,
        file: Path,
    ): List<ReleaseName> {
        val root = rootOf(directory) ?: return emptyList()
        val place = placeOf(file, fs.getPath(root.filePath))
        return listOfNotNull(place.folder, place.parent).map { ReleaseName(it.name, it.year) } + listOfNotNull(place.otherTitle)
    }

    /**
     * Null when the [file] in [directory] has no folder of a show.
     *
     * @param renamedAt when the file got its name, null when it is new.
     */
    suspend fun locate(
        directory: Directory,
        file: Path,
        renamedAt: Long?,
    ): ShowLocation? {
        val root = rootOf(directory) ?: return null
        val rootPath = fs.getPath(root.filePath)
        val place = placeOf(file, rootPath)
        val folder = place.folder
        // The root itself is the folder of a show when it has nothing but seasons.
        if (folder == null && !hasOnlySeasons(root, file)) return null

        val links = mediaLinkDao
            .findByBasePathAndDescriptors((folder?.path ?: rootPath).toString(), listOf(Descriptor.VIDEO, Descriptor.AUDIO))
            .filter { it.rootMetadataId != null && it.extraType == null }
            .map { it to fs.getPath(it.filePath!!).titleFile() }
            .filter { (_, path) -> path != file }
            .map { (link, path) -> link to placeOf(path, rootPath) }
        if (folder == null && links.any { (_, other) -> other.folder != null }) return null

        val siblings = links.filter { (_, other) -> other.isSameShow(place) }
        // Renamed files only tell which show it was.
        val settled = siblings.map { (link, _) -> link }.filter { it.renamedAt == null }
        // Those that were renamed together with the file have changed since.
        val residents = settled.filter { renamedAt != null && it.updatedAt.toEpochMilliseconds() <= renamedAt }
        val showOfResidents = findLinkedShow(folder, residents, isMoved = true)
        val show = showOfResidents ?: findLinkedShow(folder, settled)
        if (show != null) {
            val linked = siblings.filter { (link, _) -> link.rootMetadataId == show.id && link in settled }
            val toReview = mediaLinkDao.findIdsWithProblem(folder?.path?.toString() ?: root.filePath, ProblemCode.UNCERTAIN_MATCH)
            val isCertain = linked.any { (link, other) ->
                link.id !in toReview && (place.isCertain || !other.isCertain)
            }
            return ShowLocation.Linked(
                show = show,
                folder = folder,
                wasThere = showOfResidents != null,
                isChosen = settled.any { it.chosenAt != null },
                isCertain = isCertain,
            )
        }
        val renamedShow = findLinkedShow(folder, siblings.map { (link, _) -> link })
        return folder?.let { ShowLocation.Named(it, place.parent, place.isCertain, renamedShow) }
    }

    /** The folder with all files of the show that the [file] in [directory] belongs to. */
    suspend fun folderOfShow(
        directory: Directory,
        file: Path,
    ): Path? {
        val root = rootOf(directory) ?: return null
        val rootPath = fs.getPath(root.filePath)
        return placeOf(file, rootPath).folder?.path ?: rootPath.takeIf { hasOnlySeasons(root, file) }
    }

    /** What the names of the [file] in [directory] and the other files of its show tell about their episodes. */
    suspend fun findEpisodeNames(
        directory: Directory,
        file: Path,
    ): List<Pair<MediaLink, NamedEpisode>> {
        val root = rootOf(directory) ?: return emptyList()
        val rootPath = fs.getPath(root.filePath)
        val place = placeOf(file, rootPath)
        return mediaLinkDao
            .findByBasePathAndDescriptors((place.folder?.path ?: rootPath).toString(), listOf(Descriptor.VIDEO, Descriptor.AUDIO))
            .filter { it.extraType == null }
            .mapNotNull { link ->
                val path = fs.getPath(link.filePath ?: return@mapNotNull null).titleFile()
                if (path != file && !placeOf(path, rootPath).isSameShow(place)) return@mapNotNull null
                val episode = tvParser.parseEpisode(path, path.foldersBelow(rootPath)) ?: return@mapNotNull null
                link to NamedEpisode(
                    path = link.filePath!!,
                    folder = path.parent.toString(),
                    episode = episode,
                    title = tvParser.episodeTitle(path.nameWithoutExtension),
                )
            }
    }

    /** The library folder that contains [directory]. */
    suspend fun rootOf(directory: Directory): Directory? {
        val parentId = directory.parentId ?: return directory
        return libraryDao.fetchDirectory(parentId)?.let { rootOf(it) }
    }

    private suspend fun hasOnlySeasons(
        root: Directory,
        file: Path,
    ): Boolean =
        file.parent.toString() != root.filePath &&
            libraryDao.fetchChildDirectories(root.id).all { folderLabel(fs.getPath(it.filePath).name, season = null) != null }

    /**
     * The show that [siblings], the other files of the show in [folder], are linked to.
     *
     * @param isMoved whether a file was moved to them, which is enough to know that it belongs to them.
     */
    private suspend fun findLinkedShow(
        folder: ShowFolder?,
        siblings: List<MediaLink>,
        isMoved: Boolean = false,
    ): Metadata? {
        val shows = siblings.mapNotNull { it.rootMetadataId }.distinct().mapNotNull { metadataDao.find(it) }
        if (folder == null) return shows.singleOrNull()
        // Another title was chosen by hand, unless the show is in a folder next to this one
        // too. Older versions linked files to the show of their neighbors.
        return shows.firstOrNull { show ->
            listOf(show, metadataDao.findAsProvided(show)).any { folder.isNamed(it.title.orEmpty(), it.releaseYear) }
        }
            ?: shows.singleOrNull()?.takeIf { show ->
                isMoved || mediaLinkDao
                    .findByRootMetadataIds(listOf(show.id), ContentAccess.All)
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
        val folders = file.foldersBelow(root)
        val season = tvParser.parseEpisode(file, folders)?.run { seasonNumber ?: airDate?.year ?: UNKNOWN_SEASON }
        val (episodeFolders, otherFolders) = folders.partition { tvParser.parseEpisode(it.name) != null }
        val titleInFile = showTitle(tvParser.textBeforeFileEpisode(fileName), season)
        val title = titleInFile ?: episodeFolders.firstNotNullOfOrNull { showTitle(it, season) }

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
            ?: return Place(episodeFolders.firstOrNull { showTitle(it, season) != null }?.toShowFolder(), null, null, false)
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

    private fun showTitle(
        folder: Path,
        season: Int?,
    ): ReleaseName? = showTitle(tvParser.textBeforeEpisode(folder.name), season)

    /** The title in the [text] in front of the episode, null for names like "Staffel 1 - S01E01". */
    private fun showTitle(
        text: String?,
        season: Int?,
    ): ReleaseName? =
        text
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

internal val Metadata.releaseYear: Int?
    get() = firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.year

/** How well a title fits a name, the best comes last. */
internal enum class TitleFit { UNCERTAIN, PARTIAL, SAME }

/** The fit of the name that has the most in common with [title]. The [otherTitles] only count when they are the same. */
internal fun List<ReleaseName>.fitOf(
    title: String,
    year: Int?,
    otherTitles: List<String> = emptyList(),
): TitleFit =
    maxOfOrNull {
        when {
            (listOf(title) + otherTitles).any { known -> isSameTitle(it.title, it.year, known, year) } -> TitleFit.SAME
            isUncertainMatch(it.title, it.year, title, year) -> TitleFit.UNCERTAIN
            else -> TitleFit.PARTIAL
        }
    } ?: TitleFit.UNCERTAIN

/** Years in the names of files are often wrong, which doesn't matter when the provider has a single title of this name. */
private const val MAX_YEAR_DISTANCE = 5

/** The fit of what a provider found, which knows whether there are others with the same name. */
internal fun List<ReleaseName>.fitOf(match: ProviderMatch): TitleFit {
    if (match.isConfirmed) return TitleFit.SAME
    val fit = fitOf(match.title, match.year, match.otherTitles)
    val titles = listOf(match.title) + match.otherTitles
    val named = filter { name -> titles.any { hasSameName(name.title, it) || hasSameNameWithoutCountry(name.title, it) } }
    if (match.isOnlyOfName) {
        val isYearLikely = named.any { it.year == null || match.year == null || abs(it.year - match.year!!) <= MAX_YEAR_DISTANCE }
        return if (isYearLikely) TitleFit.SAME else fit
    }
    // There can be one of each country.
    val isOfOtherCountry = named.isNotEmpty() && named.all { name -> titles.none { name.title.comparableTitle() == it.comparableTitle() } }
    return if (isOfOtherCountry) TitleFit.UNCERTAIN else fit
}

/** Whether [match] is neither called like the file nor from a similar time. */
internal fun List<ReleaseName>.areUnrelated(match: ProviderMatch): Boolean {
    val titles = listOf(match.title) + match.otherTitles
    return all { name ->
        val year = match.year
        name.year != null && (year == null || abs(name.year - year) > MAX_YEAR_DISTANCE) && titles.none { hasSameName(name.title, it) }
    }
}

private val COUNTRY = Regex("""(?<=\S)\s+(?:\((?i:US|UK|AU|CA|NZ|IE|JP|KR)\)|US|UK)$""")
private val BRAND = Regex("""^(?:DC|Marvel|Disney)['’`]?s\s+(?=\S)""", RegexOption.IGNORE_CASE)
private val LATER_WORD = Regex("""(?<=[\s:-])[ivx]{1,5}(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
private val ROMAN_NUMBERS = listOf("ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x", "xi", "xii", "xiii", "xiv", "xv")
    .withIndex()
    .associate { (index, number) -> number to "${index + 2}" }

/** [normalizedTitle] without the brand in "Marvel's Daredevil", and with the same spelling of "Rocky II" and "Rocky 2". */
internal fun String.comparableTitle(): String {
    val title = trim().replace(BRAND, "")
    return LATER_WORD.replace(title) { ROMAN_NUMBERS[it.value.lowercase()] ?: it.value }.normalizedTitle()
}

private fun hasSameName(
    name: String,
    title: String,
): Boolean = name.comparableTitle().let { it.isNotEmpty() && it == title.comparableTitle() }

/** Whether only one of them ends in a country, like "Shameless (US)", which can be another show than "Shameless". */
private fun hasSameNameWithoutCountry(
    name: String,
    title: String,
): Boolean = hasSameName(name.trim().replace(COUNTRY, ""), title) || hasSameName(name, title.trim().replace(COUNTRY, ""))

/** Unlike [isUncertainMatch], this doesn't accept titles that only contain the other one. */
internal fun isSameTitle(
    parsedName: String,
    parsedYear: Int?,
    title: String,
    titleYear: Int?,
): Boolean {
    val name = parsedName.normalizedTitle()
    // The year in "Blade Runner 1982" could also be part of the title.
    val isSameName = hasSameName(parsedName, title) || isTitleWithYear(title, titleYear, parsedName)
    return name.isNotEmpty() && (isTitleWithYear(parsedName, parsedYear, title) || isSameName) &&
        !isUncertainMatch(parsedName, parsedYear, title, titleYear)
}

internal fun isUncertainMatch(
    parsedName: String,
    parsedYear: Int?,
    matchTitle: String,
    matchYear: Int?,
): Boolean {
    if (isTitleWithYear(parsedName, parsedYear, matchTitle) || isTitleWithYear(matchTitle, matchYear, parsedName)) return false
    if (parsedYear != null && matchYear != null && abs(parsedYear - matchYear) > 1) return true
    if (hasSameName(parsedName, matchTitle)) return false
    // Many titles contain the words of another one.
    if (parsedYear != null && matchYear == null) return true
    val parsed = parsedName.comparableTitle()
    val found = matchTitle.comparableTitle()
    if (parsedYear == null && isSequelOf(parsed, found)) return true
    if (parsed.isEmpty() || found.isEmpty() || parsed in found || found in parsed) return false
    return parsedYear == null || !hasAllWords(parsedName, matchTitle)
}

/** Whether one of two titles is the other one with a number, like "Mission: Impossible" and "Mission: Impossible II". */
private fun isSequelOf(
    title: String,
    other: String,
): Boolean {
    val (shorter, longer) = listOf(title, other).sortedBy { it.length }
    return shorter.isNotEmpty() && longer != shorter && longer.startsWith(shorter) && longer.drop(shorter.length).all(Char::isDigit)
}

/** "Bleach Hell Verse" is "Bleach the Movie: Hell Verse". Fewer words say little. */
private fun hasAllWords(
    name: String,
    title: String,
): Boolean {
    val words = name.toWords()
    return words.size >= 3 && title.toWords().containsAll(words)
}

private fun String.toWords(): List<String> = split(NO_WORD).map { it.normalizedTitle() }.filter { it.isNotEmpty() && it != "and" }

private val NO_WORD = Regex("""[^\p{L}\p{N}\p{M}'’]+""")

/** The year in "Wonder.Woman.1984" belongs to its title. */
private fun isTitleWithYear(
    name: String,
    year: Int?,
    title: String,
): Boolean = year != null && title.normalizedTitle() == "$name $year".normalizedTitle()
