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

import anystream.acquisition.files.EpisodeValues
import anystream.acquisition.files.FileNameKind
import anystream.acquisition.files.FileNameValues
import anystream.acquisition.files.defaultFileNamePatterns
import anystream.acquisition.files.fileNameExamples
import anystream.acquisition.files.isReadable
import anystream.media.file.MovieFileNameParser
import anystream.media.file.TvFileNameParser
import anystream.models.MediaKind
import anystream.models.ReleaseNumbering
import anystream.models.api.FileNameExample
import anystream.models.api.FileNameIssue
import anystream.models.api.FileNameIssueKind
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import anystream.models.api.FileNamePreset
import anystream.models.api.FileNamePresetInfo
import anystream.models.api.FileNamePreviewResponse

internal val fileNamePresets: List<FileNamePresetInfo> = listOf(
    FileNamePresetInfo(
        FileNamePreset.SIMPLE,
        MediaKind.MOVIE,
        FileNamePatterns(
            titleFolder = "{Movie Title} ({Release Year})",
            file = "{Movie Title} ({Release Year})",
        ),
    ),
    FileNamePresetInfo(
        FileNamePreset.WITH_QUALITY,
        MediaKind.MOVIE,
        FileNamePatterns(
            titleFolder = defaultFileNamePatterns.getValue(FileNameKind.MOVIE_FOLDER),
            file = defaultFileNamePatterns.getValue(FileNameKind.MOVIE_FILE),
        ),
    ),
    FileNamePresetInfo(
        FileNamePreset.SIMPLE,
        MediaKind.TV,
        FileNamePatterns(
            titleFolder = "{Series Title}",
            file = "{Series Title} - S{season:00}E{episode:00} - {Episode Title}",
            seasonFolder = "Season {season:00}",
        ),
    ),
    FileNamePresetInfo(
        FileNamePreset.WITH_QUALITY,
        MediaKind.TV,
        FileNamePatterns(
            titleFolder = defaultFileNamePatterns.getValue(FileNameKind.SHOW_FOLDER),
            file = defaultFileNamePatterns.getValue(FileNameKind.EPISODE_FILE),
            seasonFolder = defaultFileNamePatterns.getValue(FileNameKind.SEASON_FOLDER),
            dailyFile = defaultFileNamePatterns.getValue(FileNameKind.DAILY_EPISODE_FILE),
            animeFile = defaultFileNamePatterns.getValue(FileNameKind.ANIME_EPISODE_FILE),
        ),
    ),
)

private val NOT_IN_RELEASES = Regex("""[^\p{L}\p{N}]+""")
private val movieParser = MovieFileNameParser()
private val showParser = TvFileNameParser()

/**
 * Whether the patterns can be used, and what they result in.
 *
 * @param titles of the library, shown instead of the invented ones.
 */
internal fun previewFileNames(
    patterns: FileNamePatterns,
    kind: MediaKind,
    titles: List<FileNameValues>,
): FileNamePreviewResponse {
    val names = ImportNames.read(patterns, kind)
    val fields = FileNamePatternField.entries.filter(names::has)
    // The invented ones have everything that is difficult, so the answer doesn't depend on the library.
    val unreadable = fields.filter { field ->
        findExamples(field, kind).any { !isReadable(names.name(field, it), field.toKind(kind), it, kind.parser) }
    }
    val issues = names.issues + unreadable.map { FileNameIssue(it, FileNameIssueKind.NOT_READABLE) }
    val examples = fields.flatMap { field ->
        val values = titles.map { it.adaptTo(field) }.ifEmpty { findExamples(field, kind) }
        values.chooseFor(field).map { value ->
            val name = names.name(field, value)
            FileNameExample(field, names.locate(field, value, name), isReadable(name, field.toKind(kind), value, kind.parser))
        }
    }
    return FileNamePreviewResponse(examples.distinctBy { it.field to it.path }, issues)
}

/** One is enough to imagine it, and another one for a file with several episodes or an edition. Daily shows never have those. */
private fun List<FileNameValues>.chooseFor(field: FileNamePatternField): List<FileNameValues> {
    val (several, single) = partition { (it.episodes?.episodes?.size ?: 0) > 1 }
    val first = single.firstOrNull()
    val special = several.firstOrNull() ?: single.find { it.edition != first?.edition }
    return listOfNotNull(first, special.takeIf { field == FileNamePatternField.FILE })
}

/**
 * With a file that the title could have, as nobody has downloaded one yet.
 *
 * @param withSpecialFile adds one with two episodes or an edition.
 */
internal fun ImportTitle.toExamples(withSpecialFile: Boolean): List<FileNameValues> {
    if (kind == MediaKind.MOVIE) {
        val example = toExample(emptyList())
        return listOfNotNull(example, example.copy(edition = "Director's Cut").takeIf { withSpecialFile })
    }
    val first = episodes.firstOrNull { it.season > 0 } ?: episodes.firstOrNull() ?: return emptyList()
    val second = episodes.find { it.season == first.season && it.number == first.number + 1 }?.takeIf { withSpecialFile }
    return listOfNotNull(toExample(listOf(first)), second?.let { toExample(listOf(first, it)) })
}

private fun ImportTitle.toExample(episodes: List<ImportEpisode>): FileNameValues {
    val file = fileNameExamples(FileNamePatternField.FILE.toKind(kind)).first()
    val season = episodes.firstOrNull()?.season
    val part = if (season == null) year?.toString() else "S${season.padded}" + episodes.joinToString("") { "E${it.number.padded}" }
    val name = listOfNotNull(title.split(NOT_IN_RELEASES).filter(String::isNotEmpty).joinToString("."), part, "1080p.BluRay.x265-GROUP")
        .joinToString(".")
    return toValues(episodes).copy(
        quality = file.quality,
        media = file.media,
        releaseGroup = file.releaseGroup,
        releaseTitle = name,
        originalFileName = name.lowercase(),
    )
}

private val Int.padded: String get() = toString().padStart(2, '0')

private val MediaKind.parser get() = if (this == MediaKind.MOVIE) movieParser else showParser

private fun findExamples(
    field: FileNamePatternField,
    kind: MediaKind,
): List<FileNameValues> = fileNameExamples(field.toKind(kind)).map { it.adaptTo(field) }

private fun FileNameValues.adaptTo(field: FileNamePatternField): FileNameValues {
    if (field != FileNamePatternField.SPECIALS_FOLDER) return this
    return copy(episodes = episodes?.let { EpisodeValues(season = 0, seasonTitle = null, episodes = it.episodes) })
}

private fun ImportNames.name(
    field: FileNamePatternField,
    values: FileNameValues,
): String =
    when (field) {
        FileNamePatternField.TITLE_FOLDER -> nameTitleFolder(values)
        FileNamePatternField.SEASON_FOLDER, FileNamePatternField.SPECIALS_FOLDER -> nameSeasonFolder(values)
        FileNamePatternField.FILE -> nameFile(values)
        FileNamePatternField.DAILY_FILE -> nameFile(values, ReleaseNumbering.DAILY)
        FileNamePatternField.ANIME_FILE -> nameFile(values, ReleaseNumbering.ABSOLUTE)
    }

/** With the folders above it, as far as their patterns can be used. */
private fun ImportNames.locate(
    field: FileNamePatternField,
    values: FileNameValues,
    name: String,
): String {
    if (field == FileNamePatternField.TITLE_FOLDER) return name
    val titleFolder = if (has(FileNamePatternField.TITLE_FOLDER)) nameTitleFolder(values) else null
    val isFolder = field == FileNamePatternField.SEASON_FOLDER || field == FileNamePatternField.SPECIALS_FOLDER
    val seasonField = if (values.episodes?.season == 0) FileNamePatternField.SPECIALS_FOLDER else FileNamePatternField.SEASON_FOLDER
    val seasonFolder = if (!isFolder && values.episodes != null && has(seasonField)) nameSeasonFolder(values) else null
    return listOfNotNull(titleFolder, seasonFolder, if (isFolder) name else "$name.mkv").joinToString("/")
}
