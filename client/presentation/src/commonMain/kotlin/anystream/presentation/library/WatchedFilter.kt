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
package anystream.presentation.library

import anystream.models.LibraryFilters
import anystream.models.LibraryQuery

/** How much of a title the user has watched, of which only one can be chosen. */
enum class WatchedFilter(
    val label: String,
) {
    UNWATCHED("Unwatched"),
    STARTED("Started"),
    WATCHED("Watched"),
}

val WatchedFilter.bookLabel: String
    get() = when (this) {
        WatchedFilter.UNWATCHED -> "Unread"
        WatchedFilter.STARTED -> "In progress"
        WatchedFilter.WATCHED -> "Finished"
    }

val WatchedFilter.audiobookLabel: String get() = if (this == WatchedFilter.UNWATCHED) "Not finished" else bookLabel

/** Null for all titles. */
val LibraryQuery.watchedFilter: WatchedFilter?
    get() = when {
        isStarted == true -> WatchedFilter.STARTED
        watched == true -> WatchedFilter.WATCHED
        watched == false -> WatchedFilter.UNWATCHED
        else -> null
    }

fun LibraryQuery.withWatched(filter: WatchedFilter?): LibraryQuery =
    copy(
        watched = when (filter) {
            WatchedFilter.WATCHED -> true
            WatchedFilter.UNWATCHED -> false
            WatchedFilter.STARTED, null -> null
        },
        isStarted = if (filter == WatchedFilter.STARTED) true else null,
    )

/** What can be chosen, null for all titles. [selected] is there even if the server doesn't offer it. */
fun LibraryFilters.watchedFilters(selected: WatchedFilter?): List<Pair<WatchedFilter?, String>> {
    val offered = WatchedFilter.entries.filter { it != WatchedFilter.STARTED || hasMoreFilters || it == selected }
    return listOf(null to "All") + offered.map { it to it.label }
}
