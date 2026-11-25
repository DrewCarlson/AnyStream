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
import anystream.models.UserPublic
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Instant

/** A movie or episode that the user played, with the names it had then. */
@Serializable
data class HistoryEntry(
    val id: Int,
    val title: String,
    /** Null for movies. */
    val showTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /** Only for files with several episodes. */
    val lastEpisode: Int? = null,
    /** Null when the library doesn't have the title anymore. */
    val metadataId: MetadataId? = null,
    val showId: MetadataId? = null,
    val startedAt: Instant,
    /** How long it was playing, without pauses and what was skipped. */
    val watched: Duration,
    val isComplete: Boolean = false,
)

/** @property nextCursor for older entries, null when there are none. */
@Serializable
data class HistoryResponse(
    /** The newest is first. */
    val entries: List<HistoryEntry>,
    val nextCursor: String? = null,
)

/** What all users played, without what they removed from their history. */
@Serializable
data class PlaybackStats(
    val plays: Int = 0,
    val watched: Duration = Duration.ZERO,
    /** Everyone who played something, those who watched the most are first. */
    val users: List<UserPlaybackStats> = emptyList(),
    /** The movies and shows that were watched the most. */
    val titles: List<TitlePlaybackStats> = emptyList(),
)

@Serializable
data class UserPlaybackStats(
    val user: UserPublic,
    val plays: Int,
    val watched: Duration,
    val lastPlayedAt: Instant,
)

@Serializable
data class TitlePlaybackStats(
    val title: String,
    val isShow: Boolean,
    val plays: Int,
    /** How many users played it. */
    val users: Int,
    val watched: Duration,
)
