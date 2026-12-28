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

import anystream.acquisition.files.ArrFileNamePatternParser
import anystream.acquisition.files.EpisodeValue
import anystream.acquisition.files.EpisodeValues
import anystream.acquisition.files.FileNameKind
import anystream.acquisition.files.FileNameOptions
import anystream.acquisition.files.FileNamePatternProblem
import anystream.acquisition.files.FileNamePatternResult
import anystream.acquisition.files.FileNameValues
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.Revision
import anystream.library.files.MeasuredFile
import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.ReleaseNumbering
import anystream.models.api.FILE_NAME_PATTERN_LENGTH_MAX
import anystream.models.api.FileNameIssue
import anystream.models.api.FileNameIssueKind
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns

private const val SEASON_FOLDER = "Season {season:00}"
private const val SPECIALS_FOLDER = "Specials"

/** For the extension, and the language of subtitles. They have the same name as their video otherwise. */
private const val RESERVED_BYTES = 24

private typealias Naming = (FileNameValues, FileNameOptions) -> String

/** Names everything in a library by its patterns. */
internal class ImportNames private constructor(
    private val namings: Map<FileNamePatternField, Naming>,
    colonStyle: ColonStyle?,
    episodeStyle: EpisodeStyle?,
    /** Why some patterns can't be used. */
    val issues: List<FileNameIssue>,
) {
    private val folderOptions = FileNameOptions(colonStyle ?: ColonStyle.SMART, episodeStyle ?: EpisodeStyle.PREFIXED_RANGE)
    private val fileOptions = folderOptions.copy(reservedBytes = RESERVED_BYTES)

    fun has(field: FileNamePatternField): Boolean = field in namings

    /** Below the folder of the library, with slashes when the pattern has some. */
    fun nameTitleFolder(values: FileNameValues): String = name(FileNamePatternField.TITLE_FOLDER, values)

    /** Only for shows. */
    fun nameSeasonFolder(values: FileNameValues): String {
        val isSpecial = values.episodes?.season == 0
        return name(if (isSpecial) FileNamePatternField.SPECIALS_FOLDER else FileNamePatternField.SEASON_FOLDER, values)
    }

    /** Without an extension. */
    fun nameFile(
        values: FileNameValues,
        numbering: ReleaseNumbering? = null,
    ): String {
        val special = when (numbering) {
            ReleaseNumbering.DAILY -> FileNamePatternField.DAILY_FILE
            ReleaseNumbering.ABSOLUTE -> FileNamePatternField.ANIME_FILE
            ReleaseNumbering.STANDARD, null -> FileNamePatternField.FILE
        }
        return name(special.takeIf(::has) ?: FileNamePatternField.FILE, values)
    }

    private fun name(
        field: FileNamePatternField,
        values: FileNameValues,
    ): String {
        val isFolder = field.name.endsWith("FOLDER")
        return namings.getValue(field)(values, if (isFolder) folderOptions else fileOptions)
    }

    companion object {
        fun read(
            patterns: FileNamePatterns,
            kind: MediaKind,
        ): ImportNames {
            val texts = buildMap {
                put(FileNamePatternField.TITLE_FOLDER, patterns.titleFolder)
                put(FileNamePatternField.FILE, patterns.file)
                if (kind == MediaKind.TV) {
                    put(FileNamePatternField.SEASON_FOLDER, patterns.seasonFolder ?: SEASON_FOLDER)
                    put(FileNamePatternField.SPECIALS_FOLDER, patterns.specialsFolder ?: SPECIALS_FOLDER)
                    patterns.dailyFile?.let { put(FileNamePatternField.DAILY_FILE, it) }
                    patterns.animeFile?.let { put(FileNamePatternField.ANIME_FILE, it) }
                }
            }
            val issues = mutableListOf<FileNameIssue>()
            val namings = mutableMapOf<FileNamePatternField, Naming>()
            for ((field, text) in texts) {
                when (val result = readPattern(text, field, kind)) {
                    is Reading.Valid -> namings[field] = result.naming
                    is Reading.Invalid -> issues += result.issues
                }
            }
            return ImportNames(namings, patterns.colonStyle, patterns.episodeStyle, issues)
        }

        private sealed interface Reading {
            class Valid(
                val naming: Naming,
            ) : Reading

            class Invalid(
                val issues: List<FileNameIssue>,
            ) : Reading
        }

        private fun readPattern(
            text: String,
            field: FileNamePatternField,
            kind: MediaKind,
        ): Reading {
            if (text.length > FILE_NAME_PATTERN_LENGTH_MAX) {
                return Reading.Invalid(listOf(FileNameIssue(field, FileNameIssueKind.TOO_LONG)))
            }
            return when (val result = ArrFileNamePatternParser.parse(text, field.toKind(kind))) {
                is FileNamePatternResult.Valid -> {
                    Reading.Valid(result.pattern::format)
                }

                is FileNamePatternResult.Invalid -> {
                    // There is only one such folder, so it doesn't need a number.
                    val isPlain = field == FileNamePatternField.SPECIALS_FOLDER && '/' !in text &&
                        result.problems.all { it.kind == FileNamePatternProblem.Kind.MISSING_SEASON }
                    if (isPlain) {
                        val name = text.trim()
                        Reading.Valid { _, _ -> name }
                    } else {
                        Reading.Invalid(result.problems.map { it.toIssue(field) })
                    }
                }
            }
        }
    }
}

internal fun FileNamePatternField.toKind(kind: MediaKind): FileNameKind =
    when (this) {
        FileNamePatternField.TITLE_FOLDER -> if (kind == MediaKind.MOVIE) FileNameKind.MOVIE_FOLDER else FileNameKind.SHOW_FOLDER
        FileNamePatternField.FILE -> if (kind == MediaKind.MOVIE) FileNameKind.MOVIE_FILE else FileNameKind.EPISODE_FILE
        FileNamePatternField.SEASON_FOLDER, FileNamePatternField.SPECIALS_FOLDER -> FileNameKind.SEASON_FOLDER
        FileNamePatternField.DAILY_FILE -> FileNameKind.DAILY_EPISODE_FILE
        FileNamePatternField.ANIME_FILE -> FileNameKind.ANIME_EPISODE_FILE
    }

private fun FileNamePatternProblem.toIssue(field: FileNamePatternField): FileNameIssue {
    val issue = when (kind) {
        FileNamePatternProblem.Kind.EMPTY -> FileNameIssueKind.EMPTY
        FileNamePatternProblem.Kind.UNKNOWN_TOKEN -> FileNameIssueKind.UNKNOWN_TOKEN
        FileNamePatternProblem.Kind.TOKEN_NOT_ALLOWED -> FileNameIssueKind.TOKEN_NOT_ALLOWED
        FileNamePatternProblem.Kind.UNCLOSED_BRACE -> FileNameIssueKind.UNCLOSED_BRACE
        FileNamePatternProblem.Kind.CHARACTER_NOT_ALLOWED -> FileNameIssueKind.CHARACTER_NOT_ALLOWED
        FileNamePatternProblem.Kind.MISSING_TITLE_OR_YEAR -> FileNameIssueKind.MISSING_TITLE_OR_YEAR
        FileNamePatternProblem.Kind.MISSING_EPISODE -> FileNameIssueKind.MISSING_EPISODE
        FileNamePatternProblem.Kind.MISSING_SEASON -> FileNameIssueKind.MISSING_SEASON
    }
    return FileNameIssue(field, issue, text, position)
}

internal fun LibraryImportRow.toPatterns(): FileNamePatterns =
    FileNamePatterns(
        titleFolder = titleFolderPattern,
        file = filePattern,
        seasonFolder = seasonFolderPattern,
        specialsFolder = specialsFolderPattern,
        dailyFile = dailyFilePattern,
        animeFile = animeFilePattern,
        colonStyle = colonStyle,
        episodeStyle = episodeStyle,
    )

/** @param episodes of one file, empty for its folder. Only those of the first one's season have a place in a name. */
internal fun ImportTitle.toValues(
    episodes: List<ImportEpisode> = emptyList(),
    release: ReleaseName? = null,
    measured: MeasuredFile? = null,
    originalFileName: String? = null,
): FileNameValues {
    val season = episodes.firstOrNull()
    return FileNameValues(
        title = title,
        originalTitle = originalTitle,
        year = year,
        collection = collection,
        certification = certification,
        imdbId = imdbId,
        tmdbId = tmdbId,
        tvdbId = tvdbId,
        episodes = season?.let {
            EpisodeValues(
                season = it.season,
                seasonTitle = it.seasonTitle,
                episodes = episodes.filter { episode -> episode.season == it.season }.map { episode ->
                    EpisodeValue(episode.number, episode.title, episode.airDate, episode.absolute)
                },
            )
        },
        edition = release?.edition,
        quality = release?.quality?.let { if (measured == null) it else it.measuredBy(measured) },
        revision = release?.revision ?: Revision(),
        media = measured?.toMediaValues(release ?: ReleaseName("")),
        releaseGroup = release?.group,
        releaseHash = release?.checksum,
        releaseTitle = release?.name,
        originalFileName = originalFileName,
    )
}
