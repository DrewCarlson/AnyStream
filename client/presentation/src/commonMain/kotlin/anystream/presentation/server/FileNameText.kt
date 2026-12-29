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
package anystream.presentation.server

import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import anystream.models.MediaKind
import anystream.models.api.FileNameIssue
import anystream.models.api.FileNameIssueKind
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import anystream.models.api.FileNamePreset

fun FileNamePatternField.label(kind: MediaKind): String =
    when (this) {
        FileNamePatternField.TITLE_FOLDER -> if (kind == MediaKind.MOVIE) "Movie folder" else "Show folder"
        FileNamePatternField.FILE -> if (kind == MediaKind.MOVIE) "Movie file" else "Episode file"
        FileNamePatternField.SEASON_FOLDER -> "Season folder"
        FileNamePatternField.SPECIALS_FOLDER -> "Specials folder"
        FileNamePatternField.DAILY_FILE -> "Episode file of daily shows"
        FileNamePatternField.ANIME_FILE -> "Episode file of anime"
    }

/** Null for presets that only newer servers know. */
val FileNamePreset?.label: String?
    get() = when (this) {
        FileNamePreset.SIMPLE -> "Simple"
        FileNamePreset.WITH_QUALITY -> "With quality"
        null -> null
    }

/** What becomes of the colon in "Mission: Impossible". */
val ColonStyle.label: String
    get() = when (this) {
        ColonStyle.SMART -> "Dash, with spaces if needed"
        ColonStyle.DELETE -> "Remove"
        ColonStyle.DASH -> "Dash"
        ColonStyle.SPACE_DASH -> "Space and dash"
        ColonStyle.SPACE_DASH_SPACE -> "Dash between spaces"
    }

/** By the example of a file with three episodes. */
val EpisodeStyle.label: String
    get() = when (this) {
        EpisodeStyle.PREFIXED_RANGE -> "S01E01-E03"
        EpisodeStyle.RANGE -> "S01E01-03"
        EpisodeStyle.SCENE -> "S01E01-E02-E03"
        EpisodeStyle.REPEAT -> "S01E01E02E03"
        EpisodeStyle.EXTEND -> "S01E01-02-03"
        EpisodeStyle.DUPLICATE -> "S01E01.S01E02.S01E03"
    }

private val TITLE_PLACEHOLDER = Regex("\\{[^{}]*title[^{}]*\\}", RegexOption.IGNORE_CASE)
private val YEAR_PLACEHOLDER = Regex("\\{[^{}]*release[ ._-]*year[^{}]*\\}", RegexOption.IGNORE_CASE)

/** @param pattern the one with the issue, to name only what it doesn't have. */
fun FileNameIssue.message(
    kind: MediaKind,
    pattern: String = "",
): String {
    val quoted = text?.takeIf { it.isNotBlank() }?.let { "\"$it\"" }
    return when (this.kind) {
        FileNameIssueKind.EMPTY -> {
            "Enter a name."
        }

        FileNameIssueKind.UNKNOWN_TOKEN -> {
            if (quoted == null) "There's a placeholder that doesn't exist." else "The placeholder $quoted doesn't exist."
        }

        FileNameIssueKind.TOKEN_NOT_ALLOWED -> {
            if (quoted == null) "One of the placeholders can't be used here." else "The placeholder $quoted can't be used here."
        }

        FileNameIssueKind.UNCLOSED_BRACE -> {
            "A curly bracket is missing."
        }

        FileNameIssueKind.CHARACTER_NOT_ALLOWED -> {
            if (quoted == null) "One of the characters can't be used in names." else "The character $quoted can't be used in names."
        }

        FileNameIssueKind.MISSING_TITLE_OR_YEAR -> {
            if (kind == MediaKind.MOVIE) {
                val missing = listOfNotNull(
                    "{Movie Title}".takeUnless { TITLE_PLACEHOLDER in pattern },
                    "{Release Year}".takeUnless { YEAR_PLACEHOLDER in pattern },
                ).ifEmpty { listOf("{Movie Title}", "{Release Year}") }
                "Add ${missing.joinToString(" and ")}, so the movie is recognized."
            } else {
                "Add {Series Title}, so the show is recognized."
            }
        }

        FileNameIssueKind.MISSING_EPISODE -> {
            "Add the number or the air date of the episode, like S{season:00}E{episode:00}."
        }

        FileNameIssueKind.MISSING_SEASON -> {
            "Add the number of the season, like {season:00}."
        }

        FileNameIssueKind.TOO_LONG -> {
            "This is too long."
        }

        FileNameIssueKind.NOT_READABLE -> {
            "The library couldn't recognize titles by these names."
        }

        null -> {
            "This can't be used."
        }
    }
}

/** A part of a pattern that is replaced, with what it stands for. */
class FileNamePlaceholder(
    val token: String,
    val meaning: String,
)

class FileNamePlaceholders(
    val label: String,
    val placeholders: List<FileNamePlaceholder>,
)

/** The useful ones of the server, by what they are about. */
fun fileNamePlaceholders(kind: MediaKind): List<FileNamePlaceholders> =
    listOf(if (kind == MediaKind.MOVIE) MOVIE else SHOW, IDS) +
        listOfNotNull(EPISODE.takeIf { kind != MediaKind.MOVIE }, FILE)

private fun placeholders(
    label: String,
    vararg placeholders: Pair<String, String>,
) = FileNamePlaceholders(label, placeholders.map { (token, meaning) -> FileNamePlaceholder(token, meaning) })

private val MOVIE = placeholders(
    "Movie",
    "{Movie Title}" to "Mission - Impossible",
    "{Movie CleanTitle}" to "Title without punctuation",
    "{Movie TitleThe}" to "Matrix, The",
    "{Movie OriginalTitle}" to "Title in the original language",
    "{Movie TitleFirstCharacter}" to "First letter of the title",
    "{Movie Collection}" to "Collection it belongs to",
    "{Movie Certification}" to "Age rating",
    "{Release Year}" to "1996",
)

private val SHOW = placeholders(
    "Show",
    "{Series Title}" to "Doctor Who",
    "{Series CleanTitle}" to "Title without punctuation",
    "{Series TitleThe}" to "Office, The",
    "{Series TitleYear}" to "Doctor Who (2005)",
    "{Series TitleWithoutYear}" to "Title without a year in it",
    "{Series Year}" to "2005",
    "{season:00}" to "Season number with two digits",
    "{Season Title}" to "Name of the season",
    "{Season CleanTitle}" to "Name without punctuation",
)

private val EPISODE = placeholders(
    "Episode",
    "{episode:00}" to "Episode number with two digits",
    "{absolute:000}" to "Number across all seasons",
    "{Air-Date}" to "2024-03-01",
    "{Episode Title}" to "Name of the episode",
    "{Episode CleanTitle}" to "Name without punctuation",
)

private val IDS = placeholders(
    "IDs",
    "{ImdbId}" to "tt0117060",
    "{TmdbId}" to "954",
)

private val FILE = placeholders(
    "File, only in the names of files",
    "{Quality Full}" to "WEBDL-1080p Proper",
    "{Quality Title}" to "WEBDL-1080p",
    "{Quality Resolution}" to "1080p",
    "{Edition Tags}" to "Director's Cut",
    "{MediaInfo VideoCodec}" to "x265",
    "{MediaInfo VideoDynamicRangeType}" to "DV HDR10",
    "{MediaInfo AudioCodec}" to "EAC3 Atmos",
    "{MediaInfo AudioChannels}" to "5.1",
    "{MediaInfo AudioLanguages}" to "Languages of the audio",
    "{MediaInfo SubtitleLanguages}" to "Languages of the subtitles",
    "{Release Group}" to "Group that made the release",
    "{Original Title}" to "Name of the release",
    "{Original Filename}" to "Name of the downloaded file",
)

/** What an empty field stands for, null when it has to have a value. */
val FileNamePatternField.default: String?
    get() = when (this) {
        FileNamePatternField.TITLE_FOLDER, FileNamePatternField.FILE -> null
        FileNamePatternField.SEASON_FOLDER -> "Season {season:00}"
        FileNamePatternField.SPECIALS_FOLDER -> "Specials"
        FileNamePatternField.DAILY_FILE, FileNamePatternField.ANIME_FILE -> "Same as the episode file"
    }

/** With one pattern changed. Empty ones that aren't required are the usual ones. */
fun FileNamePatterns.with(
    field: FileNamePatternField,
    value: String,
): FileNamePatterns {
    val optional = value.takeIf { it.isNotBlank() }
    return FileNamePatterns(
        titleFolder = if (field == FileNamePatternField.TITLE_FOLDER) value else titleFolder,
        file = if (field == FileNamePatternField.FILE) value else file,
        seasonFolder = if (field == FileNamePatternField.SEASON_FOLDER) optional else seasonFolder,
        specialsFolder = if (field == FileNamePatternField.SPECIALS_FOLDER) optional else specialsFolder,
        dailyFile = if (field == FileNamePatternField.DAILY_FILE) optional else dailyFile,
        animeFile = if (field == FileNamePatternField.ANIME_FILE) optional else animeFile,
        colonStyle = colonStyle,
        episodeStyle = episodeStyle,
    )
}

fun FileNamePatterns.with(
    colonStyle: ColonStyle? = this.colonStyle,
    episodeStyle: EpisodeStyle? = this.episodeStyle,
): FileNamePatterns = FileNamePatterns(titleFolder, file, seasonFolder, specialsFolder, dailyFile, animeFile, colonStyle, episodeStyle)

operator fun FileNamePatterns.get(field: FileNamePatternField): String =
    when (field) {
        FileNamePatternField.TITLE_FOLDER -> titleFolder
        FileNamePatternField.FILE -> file
        FileNamePatternField.SEASON_FOLDER -> seasonFolder.orEmpty()
        FileNamePatternField.SPECIALS_FOLDER -> specialsFolder.orEmpty()
        FileNamePatternField.DAILY_FILE -> dailyFile.orEmpty()
        FileNamePatternField.ANIME_FILE -> animeFile.orEmpty()
    }

/** The usual fields first, then those that are only needed for some shows. */
fun mainFieldsOf(kind: MediaKind): List<FileNamePatternField> =
    listOfNotNull(
        FileNamePatternField.TITLE_FOLDER,
        FileNamePatternField.SEASON_FOLDER.takeIf { kind != MediaKind.MOVIE },
        FileNamePatternField.FILE,
    )

fun furtherFieldsOf(kind: MediaKind): List<FileNamePatternField> =
    if (kind == MediaKind.MOVIE) {
        emptyList()
    } else {
        listOf(FileNamePatternField.SPECIALS_FOLDER, FileNamePatternField.DAILY_FILE, FileNamePatternField.ANIME_FILE)
    }
