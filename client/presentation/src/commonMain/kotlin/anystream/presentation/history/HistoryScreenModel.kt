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
package anystream.presentation.history

import anystream.models.api.HistoryEntry
import anystream.models.asFriendlyString
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.toDateString
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

data class HistoryScreenModel(
    /** The newest is first, null until they are loaded. */
    val entries: List<HistoryEntry>? = null,
    /** Whether there are older ones, also when [entries] is empty. */
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val hasFailedToLoad: Boolean = false,
    val hasFailedToDelete: Boolean = false,
    val onLoadMore: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onDelete: (HistoryEntry) -> Unit = {},
    val onDeleteAll: () -> Unit = {},
    /** Forgets the music that was played, which isn't in [entries]. Null without any library with music. */
    val onClearListens: (() -> Unit)? = null,
    val areListensCleared: Boolean = false,
    val onStatsClicked: () -> Unit = {},
) : ScreenModel

/** The movie or show. */
val HistoryEntry.heading: String
    get() = (showTitle ?: title).ifEmpty { "Unknown title" }

/** The episodes and how long they were watched, like "S1 · E1–E2 · Pilot · 42 min · Finished". */
val HistoryEntry.details: String
    get() {
        val episodes = listOfNotNull(episode, lastEpisode).distinct().joinToString("–") { "E$it" }
        return listOfNotNull(
            season?.let { "S$it" },
            episodes,
            title.takeIf { showTitle != null },
            watched.asFriendlyString(),
            "Finished".takeIf { isComplete },
        ).filter(String::isNotEmpty).joinToString(" · ")
    }

/** What makes [HistoryEntry.heading] unique for a screen reader. */
val HistoryEntry.label: String
    get() = listOfNotNull(heading, episode?.let { "season $season episode $it" }).joinToString(" ")

/** By the day in [zone], like "Today" or "Jan 5, 2024". */
fun List<HistoryEntry>.groupByDay(
    now: Instant,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
): Map<String, List<HistoryEntry>> = groupBy { it.startedAt.toDayLabel(now, zone) }

internal fun Instant.toDayLabel(
    now: Instant,
    zone: TimeZone,
): String = toLocalDateTime(zone).date.toDayLabel(now.toLocalDateTime(zone).date)

internal fun LocalDate.toDayLabel(today: LocalDate): String =
    when (this) {
        today -> "Today"
        today.minus(DatePeriod(days = 1)) -> "Yesterday"
        today.plus(DatePeriod(days = 1)) -> "Tomorrow"
        else -> toDateString()
    }
