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
package anystream.models.api

import kotlinx.serialization.Serializable

/** The id of the order that a show has when nobody chooses another one. */
const val DEFAULT_EPISODE_ORDER = "default"

@Serializable
enum class EpisodeOrderKind {
    DEFAULT,
    AIRED,
    DVD,
    ABSOLUTE,
    DIGITAL,
    STORY_ARC,
    PRODUCTION,
    TV,
    REGIONAL,
    OTHER,
}

/** A way to arrange the episodes of a show in seasons. */
@Serializable
data class EpisodeOrderOption(
    /** [DEFAULT_EPISODE_ORDER], or the id that the provider has for it. */
    val id: String,
    val name: String,
    val kind: EpisodeOrderKind,
    /** Where the order comes from, like `tmdb`. */
    val source: String,
    /** Without specials. */
    val seasonCount: Int,
    /** Without specials. */
    val episodeCount: Int,
)

/** Has to be shown where an order of the [source] is. */
@Serializable
data class EpisodeOrderSource(
    val source: String,
    /** The words that the source asks for. */
    val text: String? = null,
    val url: String? = null,
)

@Serializable
data class EpisodeOrdersResponse(
    /** The default order comes first. Empty when the provider of the show only knows one. */
    val options: List<EpisodeOrderOption>,
    /** The [EpisodeOrderOption.id] of the order that the show has. It isn't in the [options] when the source removed it. */
    val current: String = DEFAULT_EPISODE_ORDER,
    /** The one that the numbers in the names of the files belong to. */
    val fileOrder: String = DEFAULT_EPISODE_ORDER,
    /** Whether somebody chose the order, instead of the server. */
    val isChosen: Boolean = false,
    /** Whether the episodes still have to be moved to the [current] order, or the files are being matched again. */
    val isUpdating: Boolean = false,
    val sources: List<EpisodeOrderSource> = emptyList(),
)

@Serializable
data class ChooseEpisodeOrderBody(
    /** The [EpisodeOrderOption.id]. */
    val id: String,
    /**
     * Whether the names of the files are numbered in this order too, so that all of them are matched again by it.
     * Otherwise they keep their episodes.
     */
    val matchFiles: Boolean = false,
)
