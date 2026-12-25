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

/** The [HomeRowChoice.id] of the new titles of all kinds. */
const val RECENTLY_ADDED_ROW = "recently-added"

private val recentIds = listOf(
    HomeRowType.RECENTLY_ADDED_MOVIES,
    HomeRowType.RECENTLY_ADDED_TV,
    HomeRowType.RECENTLY_ADDED_MUSIC,
    HomeRowType.RECENTLY_ADDED_BOOKS,
).map(HomeRowType::id)

/** What is shown until the user chooses something else. */
private val defaultIds = listOf(HomeRowType.CONTINUE_WATCHING.id, HomeRowType.CONTINUE_READING.id) + recentIds +
    listOf(HomeRowType.WATCHLIST.id, HomeRowType.GENRE_FAVORITES.id)

private val usualIds = HomeRowType.entries.map(HomeRowType::id)

/** A row as it is on the screen. What was added last is only one, although the server has a row for each kind. */
data class HomeRowChoice(
    val id: String,
    val title: String,
    val rows: List<HomeRow>,
) {
    val isHidden: Boolean get() = rows.all(HomeRow::isHidden)
    val isPinned: Boolean get() = rows.any(HomeRow::isPinned)

    fun withShown(isShown: Boolean): HomeRowChoice = copy(rows = rows.map { it.copy(isHidden = !isShown) })

    /** Shows or hides one of the [rows], which are the kinds of what was added last. */
    fun withToggled(row: HomeRow): HomeRowChoice = copy(rows = rows.map { if (it.id == row.id) it.copy(isHidden = !it.isHidden) else it })
}

/** Those that belong together are where the first shown one of them is. */
fun List<HomeRow>.toChoices(): List<HomeRowChoice> {
    val recent = filter { it.id in recentIds }
    val firstId = (recent.firstOrNull { !it.isHidden } ?: recent.firstOrNull())?.id
    return mapNotNull { row ->
        when (row.id) {
            firstId -> HomeRowChoice(RECENTLY_ADDED_ROW, "Recently added", recent)
            in recentIds -> null
            else -> HomeRowChoice(row.id, row.title, listOf(row))
        }
    }
}

fun List<HomeRowChoice>.toRows(): List<HomeRow> = flatMap(HomeRowChoice::rows)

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

/** Of one of the rows in the choice for [RECENTLY_ADDED_ROW]. */
val HomeRow.kindLabel: String
    get() = when (id) {
        HomeRowType.RECENTLY_ADDED_MOVIES.id -> "Movies"
        HomeRowType.RECENTLY_ADDED_TV.id -> "Shows"
        HomeRowType.RECENTLY_ADDED_MUSIC.id -> "Music"
        HomeRowType.RECENTLY_ADDED_BOOKS.id -> "Books"
        else -> title
    }
