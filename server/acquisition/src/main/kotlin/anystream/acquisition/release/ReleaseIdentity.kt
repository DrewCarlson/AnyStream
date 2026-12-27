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

import anystream.models.MetadataId

/** Whether a release is of a certain title. */
enum class TitleMatch {
    EXACT,
    OTHER_TITLE,

    /** The title is right, but the year belongs to another one. */
    OTHER_YEAR,

    /** Several known titles have this name, and the release doesn't say which one it is. */
    UNCERTAIN,
}

/** Which episodes of the server a release has. */
sealed interface EpisodeMatch {
    /** All that it has, in the order of the release. */
    data class Certain(
        val episodes: List<MetadataId>,
        /** Whether it only has part of a season. */
        val isPartialSeason: Boolean = false,
        val seasonCount: Int = 1,
    ) : EpisodeMatch

    /** The orders of the show have different episodes for the same number. */
    data class Uncertain(
        val possible: List<EpisodeChoice>,
    ) : EpisodeMatch

    /** The show has no such episode, or the name has no number. */
    data object None : EpisodeMatch
}

data class EpisodeChoice(
    /** The order of the episodes that this belongs to. */
    val orderId: String,
    val episodes: List<MetadataId>,
)

/** What a release is, compared with a title of the server. */
data class ReleaseIdentity(
    val title: TitleMatch,
    /** Null for movies. */
    val episodes: EpisodeMatch? = null,
)
