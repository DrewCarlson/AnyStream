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
package anystream.presentation.calendar

import anystream.models.MetadataId
import anystream.models.api.UpcomingEpisode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate

class UpcomingItemsTest :
    FunSpec({
        val today = LocalDate(2026, 1, 9)

        fun episode(
            number: Int,
            day: Int,
            show: String = "show",
            isStart: Boolean = false,
        ) = UpcomingEpisode(
            MetadataId("$show-$number"),
            "Episode $number",
            MetadataId(show),
            show,
            1,
            number,
            LocalDate(2026, 1, day),
            isStart,
        )

        test("episodes of a season on the same day are one item") {
            val days = listOf(episode(1, 10, isStart = true), episode(2, 10), episode(7, 10, "other"), episode(3, 17)).toCalendarDays(today)
            days.map { it.label } shouldBe listOf("Tomorrow", "Sat, Jan 17")
            days.flatMap { day -> day.items.map { it.details } } shouldBe
                listOf("S1 · E1–E2", "S1 · E7 · Episode 7", "S1 · E3 · Episode 3")
            days.first().items.map { it.tag } shouldBe listOf("Season premiere", null)
            // The season isn't known, so that several episodes lead to their show.
            days.flatMap { day -> day.items.map { it.opens.value } } shouldBe listOf("show", "other-7", "show-3")
        }

        test("one from yesterday without a file isn't upcoming") {
            listOf(episode(1, 8), episode(2, 9))
                .toCalendarDays(today)
                .flatMap { it.items }
                .map { it.state } shouldBe listOf(CalendarState.NOT_AVAILABLE, CalendarState.UPCOMING)
        }
    })
