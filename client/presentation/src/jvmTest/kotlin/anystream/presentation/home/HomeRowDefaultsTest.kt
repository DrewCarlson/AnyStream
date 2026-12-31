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
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

private val usualRows = HomeRowType.entries.map { HomeRow(it.id, it.title) }
private val pinned = HomeRow("collection:a", "Kids")

private val continued = listOf("watching", "listening", "reading").map { "Continue $it" }

private val recent = listOf("movies", "shows", "music", "audiobooks", "books").map { "Recently added $it" }

private fun List<HomeRow>.shownTitles() = filterNot(HomeRow::isHidden).map(HomeRow::title)

class HomeRowDefaultsTest :
    FunSpec({
        test("only a few rows are shown until something is changed") {
            usualRows.withDefaults().shownTitles() shouldContainExactly
                continued + recent + listOf("Watchlist", HomeRowType.GENRE_FAVORITES.title)
            usualRows.withDefaults().map(HomeRow::id).toSet() shouldBe usualRows.map(HomeRow::id).toSet()
            emptyList<HomeRow>().withDefaults() shouldBe emptyList()
        }

        test("what was added comes before the suggestions, wherever the server puts it") {
            val expected = continued + recent + listOf("Watchlist", "Kids", HomeRowType.GENRE_FAVORITES.title)
            (usualRows.take(2) + pinned + usualRows.drop(2)).withDefaults().shownTitles() shouldContainExactly expected
            (usualRows + pinned).withDefaults().shownTitles() shouldContainExactly expected
        }

        test("a new row doesn't make an older order look changed") {
            val listening = usualRows.single { it.id == HomeRowType.CONTINUE_LISTENING.id }
            val older = usualRows - listening
            val expected = (usualRows + pinned).withDefaults()
            listOf(
                older.take(2) + listening + pinned + older.drop(2),
                older.take(2) + pinned + listening + older.drop(2),
                older.take(2) + listening + older.drop(2) + pinned,
                older + listening + pinned,
            ).forEach { it.withDefaults() shouldBe expected }
        }

        test("rows that were changed stay as they are") {
            listOf(
                usualRows.move(0, 1),
                usualRows.map { it.copy(isHidden = it.id == HomeRowType.WATCHLIST.id) },
                listOf(pinned) + usualRows,
                usualRows.withDefaults(),
            ).forEach { it.withDefaults() shouldBe it }
        }
    })
