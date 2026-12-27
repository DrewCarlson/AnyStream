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
import anystream.acquisition.release.Revision
import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import kotlinx.datetime.LocalDate

/** Everything that can be part of a name. What is null or empty is left out together with the text around it. */
data class FileNameValues(
    /** Of the movie or the show. */
    val title: String,
    val originalTitle: String? = null,
    /** An ISO 639-2/T code. */
    val originalLanguage: String? = null,
    /** Titles in other languages by their ISO 639-1 code, for tokens like `{Movie Title:DE}`. */
    val translatedTitles: Map<String, String> = emptyMap(),
    val year: Int? = null,
    val collection: String? = null,
    val certification: String? = null,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val tvdbId: Int? = null,
    /** Null for movies. */
    val episodes: EpisodeValues? = null,
    val edition: String? = null,
    val quality: Quality? = null,
    val revision: Revision = Revision(),
    val media: MediaValues? = null,
    val releaseGroup: String? = null,
    /** The checksum in names of anime. */
    val releaseHash: String? = null,
    /** The complete name of the release. */
    val releaseTitle: String? = null,
    /** Of the downloaded file, without its extension. */
    val originalFileName: String? = null,
    /** Names of the preferences that the release fulfils, for `{Custom Formats}`. */
    val preferences: List<String> = emptyList(),
)

/** The episodes of one file, all in the same season. */
data class EpisodeValues(
    /** 0 for specials. */
    val season: Int,
    val seasonTitle: String? = null,
    val episodes: List<EpisodeValue>,
)

data class EpisodeValue(
    val number: Int,
    val title: String? = null,
    val airDate: LocalDate? = null,
    val absoluteNumber: Int? = null,
)

/** What was measured in the file. */
data class MediaValues(
    /** As it's usually written in names, like `x265`. */
    val videoCodec: String? = null,
    val bitDepth: Int? = null,
    /** `HDR` or null. */
    val dynamicRange: String? = null,
    /** Like `DV HDR10`. */
    val dynamicRangeType: String? = null,
    val is3d: Boolean = false,
    /** Like `DTS-HD MA`. */
    val audioCodec: String? = null,
    /** Like `5.1`. */
    val audioChannels: String? = null,
    /** ISO 639-1 codes in the order of the file. */
    val audioLanguages: List<String> = emptyList(),
    val subtitleLanguages: List<String> = emptyList(),
)

data class FileNameOptions(
    val colonStyle: ColonStyle = ColonStyle.SMART,
    val episodeStyle: EpisodeStyle = EpisodeStyle.PREFIXED_RANGE,
    /** For each part of a path, in UTF-8. The title of the episode is shortened first. */
    val maximumBytes: Int = 240,
    /** Taken off the last part, for the extension that is added later. */
    val reservedBytes: Int = 0,
)
