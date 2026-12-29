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

import android.database.Cursor
import android.provider.BaseColumns
import androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms
import anystream.models.Episode
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.HomeResponse
import anystream.models.api.toServerAddress
import anystream.models.asFriendlyString
import anystream.routing.DeepLink
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val MAX_ENTRIES = 20

/** A movie or episode in the row of the launcher where the user continues watching. */
data class WatchNextEntry(
    val id: MetadataId,
    /** The name of the show for an episode. */
    val title: String,
    val overview: String,
    val artworkId: MetadataId,
    val episode: Episode? = null,
    /** Null when it is the next episode of a show. */
    val position: Position? = null,
    /** Null when an older server doesn't tell it. */
    val watchedAt: Instant? = position?.updatedAt,
) {
    data class Position(
        val position: Duration,
        val runtime: Duration,
        val updatedAt: Instant,
    )

    /** Like "S1 E2 · 24 min left". */
    val facts: String
        get() {
            val remaining = position?.let { it.runtime - it.position }?.takeIf { it.isPositive() }
            return listOfNotNull(
                episode?.let { "S${it.seasonNumber} E${it.number}" },
                remaining?.let { if (it < 1.minutes) "Less than a minute left" else "${it.asFriendlyString()} left" },
            ).joinToString(" · ")
        }

    /** How much was watched, null when it wasn't started. */
    val percent: Int?
        get() = position?.takeIf { it.runtime.isPositive() }?.let { (it.position / it.runtime * 100).toInt().coerceIn(0, 100) }
}

/** In the order of the home screen, what was watched last comes first. */
fun HomeResponse.toWatchNext(): List<WatchNextEntry> {
    val watching = currentlyWatching.playbackStates.mapNotNull { state ->
        val position = WatchNextEntry.Position(state.position, state.runtime, state.updatedAt)
        currentlyWatching.movies[state.id]?.let { WatchNextEntry(it.id, it.title, it.overview, it.id, position = position) }
            ?: currentlyWatching.tvShows[state.id]?.let { (episode, show) ->
                WatchNextEntry(episode.id, show.name, episode.overview, show.id, episode, position)
            }
    }
    val next = nextUp.map {
        val episode = it.upNext.episode
        WatchNextEntry(episode.id, it.show.name, episode.overview, it.show.id, episode, watchedAt = it.watchedAt)
    }
    return (watching + next)
        .sortedByDescending { it.watchedAt ?: Instant.DISTANT_PAST }
        .distinctBy(WatchNextEntry::id)
        .take(MAX_ENTRIES)
}

/** An entry that the launcher has, in its own row or in the channel of the app. */
internal data class WatchNextRow(
    val rowId: Long,
    val id: String?,
    /** False after the user removed it there. */
    val isVisible: Boolean,
    val engagedAt: Instant,
)

/** @param engagedColumn has the time of [WatchNextRow.engagedAt]. */
internal fun Cursor.readRows(engagedColumn: String): List<WatchNextRow> {
    val rowId = getColumnIndexOrThrow(BaseColumns._ID)
    val id = getColumnIndexOrThrow(PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID)
    val isBrowsable = getColumnIndexOrThrow(PreviewPrograms.COLUMN_BROWSABLE)
    val engagedAt = getColumnIndexOrThrow(engagedColumn)
    return buildList {
        while (moveToNext()) {
            add(
                WatchNextRow(
                    rowId = getLong(rowId),
                    id = getString(id),
                    isVisible = getInt(isBrowsable) == 1,
                    engagedAt = Instant.fromEpochMilliseconds(getLong(engagedAt)),
                ),
            )
        }
    }
}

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
            entry.watchedAt != null && entry.watchedAt.isAfter(row.engagedAt) -> added += entry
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
fun createResumeLink(
    id: MetadataId,
    serverUrl: String?,
) = DeepLink(id, serverUrl?.takeIf { it.toServerAddress() != null }, isPlaying = true)
