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
package anystream.presentation.home

import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType

/** What is shown until the user chooses something else. */
private val defaultIds = listOf(
    HomeRowType.CONTINUE_WATCHING,
    HomeRowType.CONTINUE_READING,
    HomeRowType.RECENTLY_ADDED_MOVIES,
    HomeRowType.RECENTLY_ADDED_TV,
    HomeRowType.RECENTLY_ADDED_MUSIC,
    HomeRowType.RECENTLY_ADDED_AUDIOBOOKS,
    HomeRowType.RECENTLY_ADDED_BOOKS,
    HomeRowType.WATCHLIST,
    HomeRowType.GENRE_FAVORITES,
).map(HomeRowType::id)

private val usualIds = HomeRowType.entries.map(HomeRowType::id)

/**
 * Servers show all rows until the user changes them, which is more than most need. What the user has added comes before the
 * suggestions. Rows that were changed stay as they are.
 */
fun List<HomeRow>.withDefaults(): List<HomeRow> {
    val (usual, others) = partition { it.id in usualIds }
    val isInUsualOrder = usual.map(HomeRow::id) == usualIds.filter { id -> usual.any { it.id == id } }
    // Servers add rows after those that belong to the user, and a reset leaves them at the end.
    val isUntouched = isInUsualOrder && none(HomeRow::isHidden) &&
        (this == usual + others || this == usual.take(2) + others + usual.drop(2))
    if (!isUntouched) return this
    val (shown, hidden) = usual.partition { it.id in defaultIds }
    val places = defaultIds.withIndex().associate { (index, id) -> id to index }
    return (others + shown).sortedBy { places[it.id] ?: defaultIds.lastIndex } + hidden.map { it.copy(isHidden = true) }
}
