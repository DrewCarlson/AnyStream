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
package anystream.acquisition.files

import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.media.file.FileNameParser
import anystream.media.file.ParsedFileNameResult
import kotlinx.datetime.LocalDate
import java.text.Normalizer
import kotlin.io.path.Path
import kotlin.io.path.extension

private const val EXTENSION = ".mkv"
private val AND = Regex("""\band\b""")

/** Suggested to users who don't have patterns yet. */
val defaultFileNamePatterns: Map<FileNameKind, String> = mapOf(
    FileNameKind.MOVIE_FOLDER to "{Movie Title} ({Release Year})",
    FileNameKind.MOVIE_FILE to "{Movie Title} ({Release Year}) {edition-{Edition Tags}} - {Quality Resolution}",
    FileNameKind.SHOW_FOLDER to "{Series TitleWithoutYear} ({Series Year})",
    FileNameKind.SEASON_FOLDER to "Season {season:00}",
    FileNameKind.EPISODE_FILE to
        "{Series TitleWithoutYear} ({Series Year}) - S{season:00}E{episode:00} - {Episode Title} - {Quality Resolution}",
    FileNameKind.DAILY_EPISODE_FILE to
        "{Series TitleWithoutYear} ({Series Year}) - {Air-Date} - {Episode Title} - {Quality Resolution}",
    FileNameKind.ANIME_EPISODE_FILE to
        "{Series TitleWithoutYear} ({Series Year}) - S{season:00}E{episode:00} - {absolute:000} - {Episode Title} - {Quality Resolution}",
)

data class FileNamePreview(
    /** With folders if the pattern has some, but without an extension. */
    val name: String,
    /** Whether the scanner of the library reads the same title or episode from it. */
    val isReadable: Boolean,
)

/** What the [examples] would be called. The [parser] is the one that the library uses for this kind of files. */
fun FileNamePattern.preview(
    parser: FileNameParser,
    options: FileNameOptions = FileNameOptions(),
    examples: List<FileNameValues> = fileNameExamples(kind),
): List<FileNamePreview> =
    examples.map { values ->
        val name = format(values, options)
        FileNamePreview(name, isReadable(name, kind, values, parser))
    }

/** Whether the [parser] finds in the last part of [name] what the [values] say. */
fun isReadable(
    name: String,
    kind: FileNameKind,
    values: FileNameValues,
    parser: FileNameParser,
): Boolean {
    val lastPart = name.substringAfterLast('/')
    val path = when {
        // The parsers ask the disk whether it's a folder, but this one doesn't exist. So its dots need care.
        kind == FileNameKind.SHOW_FOLDER || kind == FileNameKind.SEASON_FOLDER -> {
            Path(lastPart).let { if (it.extension.isEmpty()) it else Path("$lastPart.") }
        }

        else -> {
            Path(lastPart + EXTENSION)
        }
    }
    return when (val result = parser.parseFileName(path)) {
        is ParsedFileNameResult.MovieFile -> kind.isMovie && values.hasTitle(result.name) && result.year == values.year
        is ParsedFileNameResult.Tv.ShowFolder -> kind == FileNameKind.SHOW_FOLDER && values.isShow(result)
        is ParsedFileNameResult.Tv.SeasonFolder -> kind == FileNameKind.SEASON_FOLDER && result.seasonNumber == values.episodes?.season
        is ParsedFileNameResult.Tv.EpisodeFile -> kind.isEpisodeFile && values.episodes?.isSameAs(result) == true
        else -> false
    }
}

private fun FileNameValues.isShow(folder: ParsedFileNameResult.Tv.ShowFolder): Boolean =
    hasTitle(folder.name) && (folder.year == null || folder.year == year)

private fun FileNameValues.hasTitle(name: String): Boolean =
    (listOfNotNull(title, title.withoutYear(), originalTitle) + translatedTitles.values).any { it.comparable() == name.comparable() }

private fun EpisodeValues.isSameAs(file: ParsedFileNameResult.Tv.EpisodeFile): Boolean {
    file.airDate?.let { date -> return episodes.all { it.airDate == date } }
    val numbers = if (file.absoluteNumber != null) {
        episodes.map { it.absoluteNumber ?: return false }
    } else {
        if (file.seasonNumber != season) return false
        episodes.map(EpisodeValue::number)
    }
    val first = numbers.minOrNull() ?: return false
    val last = numbers.max().takeIf { it != first }
    return (file.absoluteNumber ?: file.episodeNumber) == first && file.lastEpisodeNumber == last
}

/** Compares titles like the library does, which ignores accents, punctuation and "and". */
private fun String.comparable(): String {
    val title = Normalizer.normalize(lowercase(), Normalizer.Form.NFKD)
    return title.replace(AND, "").filter(Char::isLetterOrDigit).ifEmpty { title.filter(Char::isLetterOrDigit) }
}

/**
 * Different enough to show what a pattern does, also when values are missing. The first ones are shown to users, so they are
 * well known and have simple titles without numbers.
 */
fun fileNameExamples(kind: FileNameKind): List<FileNameValues> =
    when (kind) {
        FileNameKind.MOVIE_FOLDER, FileNameKind.MOVIE_FILE -> {
            listOf(
                movieExample,
                movieExample.copy(edition = "Director's Cut"),
                movieExample.copy(title = "Mission: Impossible", year = 1996, imdbId = "tt0117060", tmdbId = 954, collection = null),
                FileNameValues(title = "Alien", year = 1979),
            )
        }

        FileNameKind.SHOW_FOLDER, FileNameKind.SEASON_FOLDER, FileNameKind.EPISODE_FILE -> {
            listOf(
                showExample,
                showExample.withEpisodes(EpisodeValue(1, "Pilot"), EpisodeValue(2, "Traces to Nowhere")),
                showExample.withEpisodes(EpisodeValue(1)).copy(quality = null, media = null, releaseGroup = null),
            )
        }

        FileNameKind.DAILY_EPISODE_FILE -> {
            listOf(
                showExample.withEpisodes(EpisodeValue(1, "Pilot", LocalDate(1990, 4, 8))),
                showExample.withEpisodes(EpisodeValue(1)),
            )
        }

        FileNameKind.ANIME_EPISODE_FILE -> {
            listOf(
                showExample.withEpisodes(EpisodeValue(1, "Pilot", absoluteNumber = 14)).copy(releaseHash = "0123ABCD"),
                showExample.withEpisodes(
                    EpisodeValue(1, "Pilot", absoluteNumber = 14),
                    EpisodeValue(2, "Traces to Nowhere", absoluteNumber = 15),
                ),
                showExample.withEpisodes(EpisodeValue(1)),
            )
        }
    }

private val movieExample = FileNameValues(
    title = "Alien",
    originalTitle = "Alien",
    originalLanguage = "eng",
    year = 1979,
    collection = "Alien Collection",
    certification = "R",
    imdbId = "tt0078748",
    tmdbId = 348,
    quality = Quality(Resolution.P1080, ReleaseSource.BLURAY),
    media = MediaValues("x265", 10, "HDR", "HDR10", false, "DTS-HD MA", "5.1", listOf("en", "de"), listOf("en")),
    releaseGroup = "GROUP",
    releaseTitle = "Alien.1979.1080p.BluRay.x265-GROUP",
    originalFileName = "alien.1979.1080p.bluray.x265-group",
)

private val showExample = FileNameValues(
    title = "Twin Peaks",
    originalTitle = "Twin Peaks",
    originalLanguage = "eng",
    year = 1990,
    imdbId = "tt0098936",
    tmdbId = 1920,
    episodes = EpisodeValues(1, "Season 1", listOf(EpisodeValue(1, "Pilot"))),
    quality = Quality(Resolution.P1080, ReleaseSource.WEB_DL),
    media = MediaValues("x264", 8, null, null, false, "EAC3", "5.1", listOf("en", "de"), listOf("en")),
    releaseGroup = "GROUP",
    releaseTitle = "Twin.Peaks.S01E01.1080p.WEB-DL.x264-GROUP",
    originalFileName = "twin.peaks.s01e01.1080p.web-dl.x264-group",
)

private fun FileNameValues.withEpisodes(vararg episodes: EpisodeValue): FileNameValues =
    copy(episodes = EpisodeValues(1, "Season 1", episodes.toList()), releaseTitle = null, originalFileName = null)
