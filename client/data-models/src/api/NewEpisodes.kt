/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.models.MetadataId
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** An episode of a followed show that the user hasn't watched. */
@Serializable
data class NewEpisode(
    val metadataId: MetadataId,
    val title: String,
    val showId: MetadataId,
    val showTitle: String,
    val season: Int? = null,
    val episode: Int? = null,
    /** When its first file could be played. */
    val arrivedAt: Instant,
    /** Whether it arrived after the user looked at the list. */
    val isNew: Boolean = false,
)

/** What arrived in the last weeks. */
@Serializable
data class NewEpisodesResponse(
    /** The newest is first. */
    val episodes: List<NewEpisode> = emptyList(),
    /** Whether shows are followed when an episode was watched. */
    val followsWatched: Boolean = true,
)

@Serializable
data class NewEpisodesCount(
    val count: Int = 0,
)

/** @property until when the newest episode arrived that the user has seen in the list. */
@Serializable
data class SeenEpisodesBody(
    val until: Instant,
)

@Serializable
data class NewEpisodesSettings(
    val followsWatched: Boolean,
)
