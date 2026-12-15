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
package anystream.service.calendar

import anystream.models.MetadataId
import anystream.models.api.UpcomingEpisode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

class CalendarFeedTest :
    FunSpec({
        val now = Instant.parse("2026-01-10T18:05:09Z")

        fun episode(
            title: String = "Pilot",
            showTitle: String = "Show",
        ) = UpcomingEpisode(MetadataId("e1"), title, MetadataId("show"), showTitle, 1, 2, LocalDate(2026, 1, 31))

        test("an episode is an event of a whole day") {
            listOf(episode()).toCalendar(now) shouldBe listOf(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//AnyStream//Upcoming episodes//EN",
                "METHOD:PUBLISH",
                "X-WR-CALNAME:Upcoming episodes",
                "REFRESH-INTERVAL;VALUE=DURATION:PT12H",
                "X-PUBLISHED-TTL:PT12H",
                "BEGIN:VEVENT",
                "UID:e1@anystream",
                "DTSTAMP:20260110T180509Z",
                "DTSTART;VALUE=DATE:20260131",
                "DTEND;VALUE=DATE:20260201",
                "SUMMARY:Show S1 E2",
                "DESCRIPTION:Pilot",
                "TRANSP:TRANSPARENT",
                "END:VEVENT",
                "END:VCALENDAR",
                "",
            ).joinToString("\r\n")
        }

        test("titles can't add lines of their own") {
            val lines = listOf(episode(title = "One, two; \\three\r\nEND:VEVENT", showTitle = "A\tB").copy(isSeasonEnd = true))
                .toCalendar(now)
                .split("\r\n")
            lines shouldContain "SUMMARY:AB S1 E2"
            lines shouldContain "DESCRIPTION:One\\, two\\; \\\\three\\nEND:VEVENT\\nLast episode of the season"
            lines.count { it == "END:VEVENT" } shouldBe 1
        }

        test("long lines are folded without dividing a character") {
            val title = "Ünïcödé 🎬 ".repeat(20).trim()
            val calendar = listOf(episode(title)).toCalendar(now)
            calendar.split("\r\n").forEach { it.toByteArray().size shouldBeLessThanOrEqual 75 }
            calendar.replace("\r\n ", "").split("\r\n") shouldContain "DESCRIPTION:$title"
        }
    })
