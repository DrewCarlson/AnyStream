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
package anystream.ui.launcher

import anystream.models.Episode
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.HomeResponse
import anystream.routing.DeepLink
import anystream.routing.toServerAddress
import kotlin.time.Duration
import kotlin.time.Instant

private const val MAX_ENTRIES = 20

/** A movie or episode in the row of the launcher where the user continues watching. */
internal data class WatchNextEntry(
    val id: MetadataId,
    /** The name of the show for an episode. */
    val title: String,
    val overview: String,
    val artworkId: MetadataId,
    val episode: Episode? = null,
    /** Null when it is the next episode of a show. */
    val position: Position? = null,
) {
    data class Position(
        val position: Duration,
        val runtime: Duration,
        val updatedAt: Instant,
    )
}

/** In the order of the home screen, what was watched last comes first. */
internal fun HomeResponse.toWatchNext(): List<WatchNextEntry> {
    val watching = currentlyWatching.playbackStates.mapNotNull { state ->
        val position = WatchNextEntry.Position(state.position, state.runtime, state.updatedAt)
        currentlyWatching.movies[state.id]?.let {
            state.updatedAt to
                WatchNextEntry(it.id, it.title, it.overview, it.id, position = position)
        }
            ?: currentlyWatching.tvShows[state.id]?.let { (episode, show) ->
                state.updatedAt to WatchNextEntry(episode.id, show.name, episode.overview, show.id, episode, position)
            }
    }
    val next = nextUp.map {
        val episode = it.upNext.episode
        (it.watchedAt ?: Instant.DISTANT_PAST) to WatchNextEntry(episode.id, it.show.name, episode.overview, it.show.id, episode)
    }
    return (watching + next)
        .sortedByDescending { (watchedAt, _) ->
            watchedAt
        }.map { (_, entry) -> entry }
        .distinctBy(WatchNextEntry::id)
        .take(MAX_ENTRIES)
}

/** An entry that the launcher has. */
internal data class WatchNextRow(
    val rowId: Long,
    val id: String?,
    /** False after the user removed it there. */
    val isVisible: Boolean,
    val engagedAt: Instant,
)

internal data class WatchNextChanges(
    val removed: List<Long>,
    val added: List<WatchNextEntry>,
    val updated: Map<Long, WatchNextEntry>,
)

/** The launcher only keeps milliseconds. */
private fun Instant.isAfter(other: Instant) = toEpochMilliseconds() > other.toEpochMilliseconds()

/** What was removed in the launcher only returns after the user has watched it again. */
internal fun findWatchNextChanges(
    rows: List<WatchNextRow>,
    entries: List<WatchNextEntry>,
): WatchNextChanges {
    val rowsById = rows.associateBy(WatchNextRow::id)
    val added = mutableListOf<WatchNextEntry>()
    val updated = mutableMapOf<Long, WatchNextEntry>()
    val kept = mutableSetOf<Long>()
    entries.forEach { entry ->
        val row = rowsById[entry.id.value]
        when {
            row == null -> added += entry
            row.isVisible -> updated[row.rowId] = entry
            entry.position != null && entry.position.updatedAt.isAfter(row.engagedAt) -> added += entry
            else -> kept += row.rowId
        }
    }
    return WatchNextChanges(rows.map(WatchNextRow::rowId) - updated.keys - kept, added, updated)
}

/** @param publishedFor null for the rows of older versions, which are of the user who is still signed in. */
internal fun isOfSomeoneElse(
    publishedFor: String?,
    userId: UserId?,
): Boolean = userId == null || (publishedFor != null && publishedFor != userId.value)

/** Links can't name every address that the login accepts. Without one they open on the server in use, like the row. */
internal fun createResumeLink(
    id: MetadataId,
    serverUrl: String?,
) = DeepLink(id, serverUrl?.takeIf { it.toServerAddress() != null }, isPlaying = true)
