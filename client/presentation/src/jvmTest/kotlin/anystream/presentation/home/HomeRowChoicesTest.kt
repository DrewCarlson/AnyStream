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
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

private val usualRows = HomeRowType.entries.map { HomeRow(it.id, it.title) }
private val pinned = HomeRow("collection:a", "Kids")

private fun List<HomeRow>.shownTitles() = toChoices().filterNot(HomeRowChoice::isHidden).map(HomeRowChoice::title)

class HomeRowChoicesTest :
    FunSpec({
        test("only a few rows are shown until something is changed") {
            usualRows.withDefaults().shownTitles() shouldContainExactly
                listOf("Continue watching", "Continue reading", "Recently added", "Watchlist", HomeRowType.GENRE_FAVORITES.title)
            usualRows.withDefaults().map(HomeRow::id).toSet() shouldBe usualRows.map(HomeRow::id).toSet()
            emptyList<HomeRow>().withDefaults() shouldBe emptyList()
        }

        test("what was added comes before the suggestions, wherever the server puts it") {
            val expected = listOf(
                "Continue watching",
                "Continue reading",
                "Recently added",
                "Watchlist",
                "Kids",
                HomeRowType.GENRE_FAVORITES.title,
            )
            (usualRows.take(2) + pinned + usualRows.drop(2)).withDefaults().shownTitles() shouldContainExactly expected
            (usualRows + pinned).withDefaults().shownTitles() shouldContainExactly expected
        }

        test("rows that were changed stay as they are") {
            listOf(
                usualRows.move(0, 1),
                usualRows.map { it.copy(isHidden = it.id == HomeRowType.WATCHLIST.id) },
                listOf(pinned) + usualRows,
                usualRows.withDefaults(),
            ).forEach { it.withDefaults() shouldBe it }
        }

        test("the kinds of what was added last are moved and hidden together or one by one") {
            val choices = usualRows.toChoices()
            choices.map(HomeRowChoice::id).take(4) shouldContainExactly
                listOf(HomeRowType.CONTINUE_WATCHING.id, HomeRowType.WATCHLIST.id, RECENTLY_ADDED_ROW, HomeRowType.CONTINUE_READING.id)
            val recent = choices[2]
            recent.rows.size shouldBe 4
            recent.withShown(false).isHidden.shouldBeTrue()
            recent.withToggled(recent.rows[1]).run {
                isHidden.shouldBeFalse()
                rows.map(HomeRow::isHidden) shouldContainExactly listOf(false, true, false, false)
            }
            val moved = choices.move(2, -1).toRows()
            moved.slice(1..4) shouldContainExactly recent.rows
            moved.toChoices() shouldContainExactly choices.move(2, -1)
        }
    })
