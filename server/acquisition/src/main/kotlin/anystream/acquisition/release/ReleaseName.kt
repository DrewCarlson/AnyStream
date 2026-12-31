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
package anystream.acquisition.release

import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What the name of a release says. It's stored as JSON with downloads and files, so new properties need a default, and
 * present ones keep their names.
 */
@Serializable
data class ReleaseName(
    /** The complete name, as it was found. */
    val name: String,
    /** All possible titles, the most likely one first. Several for names with an AKA or two languages. */
    val titles: List<String> = emptyList(),
    val year: Int? = null,
    /** Null for movies, and when no episode was found. */
    val episodes: ReleaseEpisodes? = null,
    val edition: String? = null,
    val quality: Quality = Quality(),
    val revision: Revision = Revision(),
    val videoCodec: VideoCodec? = null,
    val bitDepth: Int? = null,
    val hdr: Set<HdrKind> = emptySet(),
    val audio: List<AudioFormat> = emptyList(),
    val languages: ReleaseLanguages = ReleaseLanguages(),
    val is3d: Boolean = false,
    /** The streaming service, by its usual short name like `AMZN`. */
    val service: String? = null,
    val group: String? = null,
    /** The number of a movie in several files, like 1 for `CD1`. */
    val part: Int? = null,
    /** Stated by the name. Not a proof, since they can be wrong. */
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val tvdbId: Int? = null,
    /** The checksum in names of anime, 8 hexadecimal digits. */
    val checksum: String? = null,
    /** What the name says about these, but can be read in more than one way. */
    val unclear: Set<ReleasePart> = emptySet(),
    /** What stands between the number of the episode and the quality. */
    val episodeTitle: String? = null,
    /** Only trailers, interviews and the like. For a complete season, see [ReleaseEpisodes.Seasons.isExtras]. */
    val isBonusMaterial: Boolean = false,
)

enum class ReleasePart { TITLE, YEAR, EPISODES, QUALITY, LANGUAGES }

/** The codes are ISO 639-2/T with three letters, like eng or deu. */
@Serializable
data class ReleaseLanguages(
    /** Stated for the sound. Empty when nothing is said, which usually means the original language. */
    val audio: Set<String> = emptySet(),
    /** Says that the original language is included, without naming it. */
    val hasOriginal: Boolean = false,
    /** Says that there are several without naming all of them, like `MULTI` and `DUAL`. */
    val hasSeveral: Boolean = false,
    /** Whether [hasSeveral] means exactly two, like for `DUAL`. Most likely the original one and that of the people who made it. */
    val isDual: Boolean = false,
    val subtitles: Set<String> = emptySet(),
    val hasBurnedInSubtitles: Boolean = false,
) {
    val isStated: Boolean get() = audio.isNotEmpty() || hasOriginal || hasSeveral
}

/** Which episodes a release says to have, in its own numbers. */
@Serializable
sealed interface ReleaseEpisodes {
    /** `S01E02`, also with several. Season 0 has the specials. */
    @Serializable
    @SerialName("numbers")
    data class Numbers(
        val season: Int,
        val episodes: List<Int>,
        /** The same episodes counted through all seasons, when the name has both. */
        val absolute: List<Int> = emptyList(),
    ) : ReleaseEpisodes

    /** `2026-12-27` */
    @Serializable
    @SerialName("date")
    data class AirDate(
        val date: LocalDate,
        /** For a show with several episodes on one day. */
        val part: Int? = null,
    ) : ReleaseEpisodes

    /** Counted through all seasons, like in `[Group] Show - 153`. A pack of several has all of them. */
    @Serializable
    @SerialName("absolute")
    data class Absolute(
        val episodes: List<Int>,
        /** Whether it's a batch and not a single file with several episodes. */
        val isPack: Boolean = false,
    ) : ReleaseEpisodes

    /** Complete seasons. */
    @Serializable
    @SerialName("seasons")
    data class Seasons(
        val seasons: List<Int>,
        /** The number in `S03 Part 2` or `Vol 1`, the season isn't complete then. */
        val part: Int? = null,
        /** Only has bonus material. */
        val isExtras: Boolean = false,
    ) : ReleaseEpisodes

    /** All seasons, without naming them. */
    @Serializable
    @SerialName("series")
    data object CompleteSeries : ReleaseEpisodes

    /** `Part 1` and `1of6` without a season. Also the names of some movies. */
    @Serializable
    @SerialName("parts")
    data class Parts(
        val parts: List<Int>,
        val total: Int? = null,
    ) : ReleaseEpisodes

    /** A special without a number, which can only be found by its title. */
    @Serializable
    @SerialName("special")
    data class Special(
        val title: String? = null,
        val season: Int? = null,
    ) : ReleaseEpisodes
}
