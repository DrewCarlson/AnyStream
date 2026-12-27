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
package anystream.presentation.statistics

import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.StatsHours
import anystream.models.api.StatsKind
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsMethod
import anystream.models.api.StatsReason
import anystream.models.api.StatsTitleSort
import anystream.models.api.StatsUnit
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate

class StatsFilterTest :
    FunSpec({
        val today = LocalDate(2024, 3, 1)

        fun days(
            from: LocalDate,
            to: LocalDate,
        ) = from..to

        test("ranges have all their days, also in leap years") {
            StatsRange.AllTime.days(today).shouldBeNull()
            StatsRange.Last(30).days(today) shouldBe days(LocalDate(2024, 2, 1), today)
            StatsRange.Month(2024, 2).days(today) shouldBe days(LocalDate(2024, 2, 1), LocalDate(2024, 2, 29))
            StatsRange.Month(2023, 2).days(today) shouldBe days(LocalDate(2023, 2, 1), LocalDate(2023, 2, 28))
            StatsRange.Year(2024).days(today) shouldBe days(LocalDate(2024, 1, 1), LocalDate(2024, 12, 31))
            StatsRange.Day(today).days(today) shouldBe days(today, today)
        }

        test("only years, months and days have steps, which go over the end of a year") {
            StatsRange.Year(2024).moved(-1) shouldBe StatsRange.Year(2023)
            StatsRange.Month(2024, 1).moved(-1) shouldBe StatsRange.Month(2023, 12)
            StatsRange.Month(2023, 12).moved(1) shouldBe StatsRange.Month(2024, 1)
            StatsRange.Day(today).moved(-1) shouldBe StatsRange.Day(LocalDate(2024, 2, 29))
            listOf(StatsRange.AllTime, StatsRange.Last(7), StatsRange.Custom(LocalDate(2024, 1, 3), today))
                .mapNotNull { it.moved(1) }
                .shouldBeEmpty()
        }

        test("a time is compared with the one before it") {
            StatsRange.Year(2024).before(today) shouldBe StatsRange.Year(2023)
            StatsRange.Month(2024, 1).before(today) shouldBe StatsRange.Month(2023, 12)
            StatsRange.Last(7).before(today) shouldBe StatsRange.Custom(LocalDate(2024, 2, 17), LocalDate(2024, 2, 23))
            StatsRange.Custom(LocalDate(2024, 2, 10), LocalDate(2024, 2, 12)).before(today) shouldBe
                StatsRange.Custom(LocalDate(2024, 2, 7), LocalDate(2024, 2, 9))
            StatsRange.AllTime.before(today).shouldBeNull()
            StatsRange.Day(today).before(today).shouldBeNull()
        }

        test("the path leads from all time down to a day") {
            StatsRange.AllTime.path() shouldBe listOf(StatsRange.AllTime)
            StatsRange.Last(7).path() shouldBe listOf(StatsRange.AllTime, StatsRange.Last(7))
            StatsRange.Day(today).path() shouldBe
                listOf(StatsRange.AllTime, StatsRange.Year(2024), StatsRange.Month(2024, 3), StatsRange.Day(today))
        }

        test("whole years, months and single days get their names") {
            StatsRange.of(LocalDate(2024, 1, 1), LocalDate(2024, 12, 31)) shouldBe StatsRange.Year(2024)
            StatsRange.of(LocalDate(2024, 2, 1), LocalDate(2024, 2, 29)) shouldBe StatsRange.Month(2024, 2)
            StatsRange.of(LocalDate(2024, 2, 1), LocalDate(2024, 2, 28)) shouldBe
                StatsRange.Custom(LocalDate(2024, 2, 1), LocalDate(2024, 2, 28))
            StatsRange.of(today, today) shouldBe StatsRange.Day(today)
        }

        test("an address leads to the same place again") {
            val places = listOf(
                StatsPlace(),
                StatsPlace(StatsTab.HISTORY, StatsFilter(StatsRange.Last(30), measure = StatsMeasure.PLAYS)),
                StatsPlace(StatsTab.TITLES, StatsFilter(StatsRange.Month(2024, 2), genre = "Science & Fiction"), StatsTitleSort.AGAIN),
                StatsPlace(reviewYear = 2023),
                StatsPlace(
                    tab = StatsTab.PLAYBACK,
                    filter = StatsFilter(
                        range = StatsRange.Custom(LocalDate(2024, 1, 3), LocalDate(2024, 2, 5)),
                        userId = UserId("user"),
                        kind = StatsKind.SHOWS,
                        libraryId = LibraryId("library"),
                        device = "TV",
                        hours = StatsHours(6, 20, 2),
                        method = StatsMethod.TRANSCODE,
                        reason = StatsReason.BANDWIDTH,
                        isRemote = false,
                        compares = true,
                    ),
                    titleId = MetadataId("title"),
                ),
            )
            places.map { StatsPlace.parse(it.toParameters()) } shouldBe places
            StatsPlace().toParameters() shouldBe emptyMap()
        }

        test("what can't be read in an address is ignored") {
            val broken = mapOf(
                "view" to "nothing",
                "time" to "2024-02-30_2024-03-01",
                "media" to "",
                "hours" to "8-1-1",
                "by" to "weight",
                "review" to "x",
            )
            StatsPlace.parse(broken) shouldBe StatsPlace()
            StatsFilter.parse(mapOf("time" to "2024-03-01_2024-02-01")).range shouldBe StatsRange.AllTime
            StatsFilter.parse(mapOf("time" to "last0")).range shouldBe StatsRange.AllTime
        }

        test("chips are removed one by one, and resetting keeps the user and the measure") {
            val filter = StatsFilter(
                range = StatsRange.Year(2024),
                userId = UserId("user"),
                kind = StatsKind.MOVIES,
                genre = "Drama",
                isRemote = true,
                measure = StatsMeasure.PLAYS,
            )
            filter.chips(null) shouldBe
                listOf(StatsChip(StatsChipKind.GENRE, "Drama"), StatsChip(StatsChipKind.NETWORK, "Outside the home network"))
            filter.without(StatsChipKind.GENRE) shouldBe filter.copy(genre = null)
            filter.withoutChips() shouldBe filter.copy(genre = null, isRemote = null)
            filter.reset() shouldBe StatsFilter(userId = UserId("user"), measure = StatsMeasure.PLAYS)
            filter.chosenCount shouldBe 1
        }

        test("a query has the days of its range") {
            val query = StatsFilter(StatsRange.Month(2024, 2), compares = true).toQuery("Europe/Berlin", today, StatsUnit.DAY)
            listOf(query.from, query.to) shouldBe listOf(LocalDate(2024, 2, 1), LocalDate(2024, 2, 29))
            query.compares shouldBe true
            StatsFilter(compares = true).toQuery("UTC", today).run { listOf(from, to, compares) } shouldBe listOf(null, null, false)
        }
    })
