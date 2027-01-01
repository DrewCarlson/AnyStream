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

import anystream.acquisition.download.withoutTags
import anystream.acquisition.files.FileNameKind
import anystream.acquisition.files.isReadable
import anystream.library.files.MeasuredFile
import anystream.media.file.MovieFileNameParser
import anystream.media.file.TvFileNameParser
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseNumbering
import anystream.models.StreamEncoding
import anystream.models.api.RenameMode
import anystream.models.api.RenameSuggestion
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension

data class ExistingNames(
    val file: String,
    val titleFolder: String? = null,
    val seasonFolder: String? = null,
    val problem: String? = null,
)

/** A read-only counterpart of ImportTargets. Never choose a different root or save a preferred folder. */
class ExistingFileNames(
    settings: LibraryImportRow?,
    private val kind: MediaKind,
    requested: RenameMode?,
) {
    val mode = requested ?: if (settings == null) RenameMode.TITLES else RenameMode.DOWNLOAD
    private val patterns = settings?.toPatterns()
    private val names = patterns?.let { ImportNames.read(it, kind) }
    val rules = when (mode) {
        RenameMode.TITLES -> listOf("Correct titles and keep the current layout, numbering and release details.")

        RenameMode.DOWNLOAD -> listOfNotNull(
            patterns?.titleFolder,
            patterns?.seasonFolder,
            patterns?.specialsFolder,
            patterns?.file,
            patterns?.dailyFile,
            patterns?.animeFile,
        )
    }

    fun describe(
        file: Path,
        title: ImportTitle,
        link: MediaLink,
        episodeIds: List<MetadataId>,
        numbering: ReleaseNumbering?,
        streams: List<StreamEncoding>,
        release: MediaLinkReleaseRow?,
        original: String,
        folderName: String?,
    ): ExistingNames {
        val episodes = episodeIds.mapNotNull(title::findEpisode).sortedBy { it.number }
        if (kind == MediaKind.TV && (
                episodes.isEmpty() || episodes.size != episodeIds.size ||
                    episodes.any { it.season != episodes.first().season } ||
                    episodes.zipWithNext().any { (first, second) -> first.number + 1 != second.number }
            )
        ) {
            return ExistingNames("", problem = "Check the episode numbers and file order before renaming.")
        }
        val measured = streams.takeIf { it.isNotEmpty() }?.let { MeasuredFile(null, it) }
        val values = title.toValues(episodes, release?.release?.let(::decodeRelease), measured, original.withoutTags())
        val parser = if (kind == MediaKind.TV) TvFileNameParser() else MovieFileNameParser()
        if (mode == RenameMode.TITLES) {
            val corrected = correctTitle(file.nameWithoutExtension, title.title, title.year)?.let { name ->
                val episode = episodes.singleOrNull()
                if (episode == null) name else correctEpisodeTitle(name, episode.title)
            }
            return ExistingNames(
                corrected?.let { it + "." + file.extension }.orEmpty(),
                titleFolder = folderName?.let { correctTitle(it, title.title, title.year) },
                problem = if (corrected == null) "Check the title in this name." else null,
            )
        }
        if (names == null || names.issues.isNotEmpty()) return ExistingNames("", problem = "Check File names in Downloads.")
        val stem = names.nameFile(values.copy(edition = link.edition ?: values.edition), numbering)
        val type = if (kind == MediaKind.MOVIE) FileNameKind.MOVIE_FILE else FileNameKind.EPISODE_FILE
        val problem = when {
            !isReadable(stem, type, values, parser) -> "The new name could change the match. Check the naming rules."
            !link.edition.isNullOrBlank() && !stem.contains(link.edition.orEmpty(), ignoreCase = true) -> "Keep the edition in the name."
            else -> null
        }
        return ExistingNames(
            file = stem + "." + file.extension,
            titleFolder = names.nameTitleFolder(title.toValues()),
            seasonFolder = episodes.firstOrNull()?.let { names.nameSeasonFolder(values) },
            problem = problem,
        )
    }
}

private val numberingBoundary = Regex("""(?i)(?:^|[ ._-])(?:s\d{1,3}e\d+|\d{1,3}x\d+|\d{4}[-.]\d{2}[-.]\d{2})(?=\D|$)""")
private val leadingGroup = Regex("""^\[([\p{L}\d_-]+)]\s*(?=\p{L}|\d)""")
private val yearBoundary = Regex("""(?:^|[ ._-])\(?(?:19|20)\d{2}\)?(?=$|[ ._-])""")
private val plainTitle = Regex("""[\p{L}][\p{L}'’ ]*""")
private val separators = Regex("""[._ ]+""")

/** Only replace a clearly delimited episode title. Leave unclassified suffixes intact. */
internal fun correctEpisodeTitle(
    name: String,
    episode: String?,
): String {
    if (episode.isNullOrBlank()) return name
    val marker = numberingBoundary.find(name) ?: return name
    val suffix = name.substring(marker.range.last + 1)
    if (!suffix.startsWith(" - ")) return name
    val current = suffix.removePrefix(" - ").substringBefore(" [")
    if (!plainTitle.matches(current)) return name
    return name.take(marker.range.last + 1) + " - " + episode + suffix.drop(current.length + 3)
}

/** Preserve uncertain suffixes by declining the suggestion when there's no clear title boundary. */
internal fun correctTitle(
    stem: String,
    title: String,
    year: Int?,
): String? {
    val prefix = leadingGroup.find(stem)?.value.orEmpty()
    val body = stem.removePrefix(prefix)
    val episode = numberingBoundary.find(body)
    val date = yearBoundary.findAll(body).lastOrNull { it.range.first > 0 && it.range.first < (episode?.range?.first ?: body.length) }
    if (date != null && (year == null || !date.value.contains(year.toString()))) return null
    if (episode?.range?.first == 0) return "$prefix$title - $body"
    val end = (date ?: episode)?.range?.first ?: if (plainTitle.matches(body)) body.length else return null
    val current = body.take(end).trimEnd(' ', '.', '_', '-')
    if (current.isEmpty() || current.contains('[') || current.contains('(')) return null
    val separator = when {
        ' ' in current -> " "
        '.' in current -> "."
        '_' in current -> "_"
        else -> " "
    }
    return prefix + title.replace(" ", separator) + body.drop(current.length)
}

/** Alternatives for a search, never an automatic change of identity or filename. */
fun suggestSearches(
    stem: String,
    showFolder: String?,
): List<RenameSuggestion> {
    val alternatives = linkedMapOf<String, String>()
    val marker = numberingBoundary.find(stem)
    val title = (marker?.let { stem.take(it.range.first) } ?: stem).trim(' ', '-', '.', '_')
    if (!showFolder.isNullOrBlank()) alternatives[showFolder] = "Use the show folder."
    val clean = title.replace(separators, " ").trim()
    val group = leadingGroup.find(clean)?.value
    val withoutGroup = group?.let { clean.removePrefix(it) } ?: clean
    val year = yearBoundary.findAll(withoutGroup).lastOrNull { it.range.first > 0 }
    val words = withoutGroup.take(year?.range?.first ?: withoutGroup.length).trim().split(' ')
    val half = words.size / 2
    val repeated = half > 0 && words.take(half) == words.drop(half)
    if (repeated) {
        val simple = words.take(half).joinToString(" ") + year?.let { withoutGroup.drop(it.range.first) }.orEmpty()
        alternatives[simple] = if (group == null) "The full title appears twice." else "Try without ${group.trim()} and the repeated title."
    }
    if (group != null) alternatives[withoutGroup] = "Try without ${group.trim()}. It may be a release group."
    if (clean.isNotBlank()) alternatives.putIfAbsent(clean, "Try the title from the file name.")
    alternatives.putIfAbsent(stem, "Search the original name.")
    return alternatives.map { RenameSuggestion(it.key, it.value) }
}

fun existingTitleFolder(
    file: Path,
    root: Path,
    kind: MediaKind,
): Path? = findTitleFolder(file, root, kind)?.takeUnless { it == root }

fun existingSeasonFolder(
    file: Path,
    root: Path,
): Path? = generateSequence(file.parent) { it.parent }.takeWhile { it != root }.firstOrNull { it.seasonOfFolder != null }
