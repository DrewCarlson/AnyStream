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
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** An episode of a followed show that can't be played yet. */
@Serializable
data class UpcomingEpisode(
    val metadataId: MetadataId,
    val title: String,
    val showId: MetadataId,
    val showTitle: String,
    val season: Int? = null,
    val episode: Int? = null,
    val airDate: LocalDate,
    val isSeasonStart: Boolean = false,
    /** Whether no later episode of the season is known. */
    val isSeasonEnd: Boolean = false,
)

/** What airs from yesterday on, the next one is first. */
@Serializable
data class UpcomingEpisodesResponse(
    val episodes: List<UpcomingEpisode> = emptyList(),
)

/** @property path of the calendar on the server, null when the user hasn't turned it on. Whoever knows it can read it. */
@Serializable
data class CalendarFeedResponse(
    val path: String? = null,
)
