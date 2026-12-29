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
package anystream.presentation.calendar

import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.api.CalendarDownload
import anystream.models.api.CalendarEntry
import anystream.models.api.CalendarKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth

internal fun createEpisode(
    date: LocalDate,
    number: Int = 1,
    show: String = "show",
    isAvailable: Boolean = false,
    download: CalendarDownload? = null,
) = CalendarEntry(
    metadataId = MetadataId("$show-$number"),
    kind = CalendarKind.EPISODE,
    title = "Episode $number",
    showId = MetadataId(show),
    showTitle = "The $show",
    seasonId = MetadataId("$show-s2"),
    season = 2,
    episode = number,
    date = date,
    isAvailable = isAvailable,
    download = download,
    isSeasonStart = number == 1,
)

class CalendarGridTest :
    FunSpec({
        val today = LocalDate(2026, 1, 10)

        test("months have four to six weeks, depending on the first day of the week") {
            fun count(
                year: Int,
                month: Int,
                first: DayOfWeek,
            ) = YearMonth(year, month).weeks(first).size
            // It starts on a Monday and has 28 days.
            count(2027, 2, DayOfWeek.MONDAY) shouldBe 4
            count(2027, 2, DayOfWeek.SUNDAY) shouldBe 5
            count(2026, 8, DayOfWeek.MONDAY) shouldBe 6
            count(2026, 2, DayOfWeek.SUNDAY) shouldBe 4
            for (month in 1..12) {
                for (first in DayOfWeek.entries) {
                    val weeks = YearMonth(2026, month).weeks(first)
                    weeks.all { it.size == 7 && it.first().dayOfWeek == first } shouldBe true
                    weeks.flatten().zipWithNext().all { (a, b) -> a.toEpochDays() + 1 == b.toEpochDays() } shouldBe true
                    weeks.flatten().count { it.month.ordinal == month - 1 } shouldBe YearMonth(2026, month).numberOfDays
                }
            }
        }

        test("a week can be in two years") {
            val week = LocalDate(2027, 1, 1).week(DayOfWeek.MONDAY)
            week.first() shouldBe LocalDate(2026, 12, 28)
            week.last() shouldBe LocalDate(2027, 1, 3)
            week.toWeekLabel() shouldBe "Dec 28, 2026 – Jan 3, 2027"
            LocalDate(2026, 1, 7).week(DayOfWeek.SUNDAY).toWeekLabel() shouldBe "Jan 4 – 10, 2026"
            LocalDate(2026, 1, 31).week(DayOfWeek.MONDAY).toWeekLabel() shouldBe "Jan 26 – Feb 1, 2026"
            weekdaysFrom(DayOfWeek.SUNDAY).map { it.shortLabel } shouldBe listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        }

        test("days have names that fit to today") {
            listOf(9, 10, 11, 16).map { LocalDate(2026, 1, it).toCalendarDay(today) } shouldBe
                listOf("Yesterday", "Today", "Tomorrow", "Fri, Jan 16")
            LocalDate(2027, 1, 8).toCalendarDay(today) shouldBe "Fri, Jan 8, 2027"
            LocalDate(2027, 1, 8).toSpokenDay(3) shouldBe "Friday, January 8, 3 releases"
            LocalDate(2026, 3, 3).toNextRelease(today) shouldBe "Next release: Mar 3"
            YearMonth(2026, 12).label shouldBe "December 2026"
        }

        test("several episodes of a season on a day are one item that opens the season") {
            val episodes = (1..8).map { createEpisode(today, it, isAvailable = it <= 3) }
            val other = createEpisode(today, 4, show = "other")
            val (item, single) = (episodes + other).toItems(today, newIds = setOf(MetadataId("show-3")))
            listOf(item.title, item.details, item.status, item.tag) shouldBe
                listOf("The show", "S2 · E1–E8", "3 of 8 available", "Season premiere")
            item.opens shouldBe MetadataId("show-s2")
            item.posterId shouldBe MetadataId("show")
            item.isNew shouldBe true
            listOf(single.details, single.status, single.tag) shouldBe listOf("S2 · E4 · Episode 4", "Upcoming", null)
            single.opens shouldBe MetadataId("other-4")
            single.isNew shouldBe false
            listOf(createEpisode(today, 1), createEpisode(today, 3)).toItems(today).single().details shouldBe "S2 · 2 episodes"
        }

        test("the releases of a movie on the same day are one item") {
            fun movie(
                date: LocalDate,
                release: ReleaseDateType?,
            ) = CalendarEntry(MetadataId("movie"), CalendarKind.MOVIE, "Movie", date = date, release = release)
            val items = listOf(
                movie(today, ReleaseDateType.DIGITAL),
                movie(today, ReleaseDateType.DISC),
                movie(LocalDate(2026, 2, 1), null),
            ).toItems(today)
            items.map { it.details } shouldBe listOf("Digital · Disc", "Release")
            items.map { it.key }.distinct().size shouldBe 2
            items.first().opens shouldBe MetadataId("movie")
            items.first().status shouldBe "Upcoming"
        }

        test("something is missing once its day is over where the user is") {
            fun state(
                day: Int,
                isAvailable: Boolean = false,
                download: CalendarDownload? = null,
            ) = listOf(createEpisode(LocalDate(2026, 1, day), isAvailable = isAvailable, download = download)).toItems(today).single().state
            state(9) shouldBe CalendarState.NOT_AVAILABLE
            state(10) shouldBe CalendarState.UPCOMING
            state(11) shouldBe CalendarState.UPCOMING
            state(11, isAvailable = true) shouldBe CalendarState.AVAILABLE
            state(9, download = CalendarDownload.MISSING) shouldBe CalendarState.MISSING
            state(10, download = CalendarDownload.MISSING) shouldBe CalendarState.MONITORED
            state(9, download = CalendarDownload.MONITORED) shouldBe CalendarState.MONITORED
            state(9, download = CalendarDownload.DOWNLOADING) shouldBe CalendarState.DOWNLOADING
        }

        test("kinds that only newer servers know are left out") {
            listOf(createEpisode(today).copy(kind = null)).toItems(today).shouldBeEmpty()
        }
    })
