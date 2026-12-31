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
package anystream.acquisition.wanted

import anystream.db.ACQUISITION_TIME
import anystream.models.AvailabilityBasis
import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.TitleAvailability
import anystream.models.TitleReleaseDateRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class AvailabilityTest :
    FunSpec({
        val now = ACQUISITION_TIME
        val addedAt = now - 5.days

        fun day(text: String) = Instant.parse("${text}T00:00:00Z")

        fun rowsOf(vararg dates: Pair<ReleaseDateType, String>) =
            dates.mapIndexed { index, (type, date) -> TitleReleaseDateRow(MetadataId("movie"), type, "C$index", LocalDate.parse(date)) }

        fun find(
            vararg dates: Pair<ReleaseDateType, String>,
            rule: TitleAvailability? = null,
            year: Int? = null,
        ): Availability = Availability.find(rule, rowsOf(*dates), year, addedAt, now)

        test("an episode is available from the start of its day in UTC on") {
            val expected = Availability(day("2026-03-01"), AvailabilityBasis.AIR_DATE)
            listOf("00:00:00Z", "23:59:59Z").forEach { Availability.ofEpisode(Instant.parse("2026-03-01T$it")) shouldBe expected }
            // Dates come without a time, so the zone of a person must not change them.
            Availability.ofEpisode(Instant.parse("2026-03-01T14:00:00+14:00")) shouldBe expected
            Availability.ofEpisode(Instant.parse("2026-03-01T12:00:00-11:00")) shouldBe expected
            Availability.ofEpisode(null) shouldBe Availability(null, AvailabilityBasis.NO_DATE)
        }

        test("the first release for home counts, in any country") {
            val expected = Availability(day("2026-03-01"), AvailabilityBasis.HOME_RELEASE)
            find(
                ReleaseDateType.PREMIERE to "2025-12-01",
                ReleaseDateType.CINEMA to "2025-12-20",
                ReleaseDateType.DISC to "2026-05-01",
                ReleaseDateType.DIGITAL to "2026-03-01",
                ReleaseDateType.DIGITAL to "2026-04-01",
            ) shouldBe expected
            find(ReleaseDateType.TV to "2026-03-01", rule = TitleAvailability.DIGITAL_OR_DISC) shouldBe expected
        }

        test("without one, it's calculated from the cinemas, any other date or the year") {
            find(ReleaseDateType.PREMIERE to "2026-01-01", ReleaseDateType.CINEMA to "2026-02-01") shouldBe
                Availability(day("2026-05-02"), AvailabilityBasis.ESTIMATED)
            find(ReleaseDateType.PREMIERE to "2026-01-01") shouldBe Availability(day("2027-01-01"), AvailabilityBasis.ESTIMATED)
            find(ReleaseDateType.OTHER to "1995-06-01") shouldBe Availability(day("1996-05-31"), AvailabilityBasis.ESTIMATED)
            find(year = 2025) shouldBe Availability(day("2026-12-31"), AvailabilityBasis.ESTIMATED)
            find() shouldBe Availability(null, AvailabilityBasis.NO_DATE)
        }

        test("the cinema counts when somebody wants that") {
            val dates = arrayOf(ReleaseDateType.CINEMA to "2026-02-01", ReleaseDateType.DIGITAL to "2026-04-01")
            find(*dates, rule = TitleAvailability.CINEMA) shouldBe Availability(day("2026-02-01"), AvailabilityBasis.CINEMA)
            find(dates.last(), rule = TitleAvailability.CINEMA) shouldBe Availability(day("2026-04-01"), AvailabilityBasis.HOME_RELEASE)
        }

        test("at any time, a movie is available since it was added, and an old one since its release") {
            find(ReleaseDateType.DIGITAL to "2027-04-01", rule = TitleAvailability.ANY_TIME) shouldBe
                Availability(addedAt, AvailabilityBasis.ANY_TIME, Availability(day("2027-04-01"), AvailabilityBasis.HOME_RELEASE))
            find(ReleaseDateType.DIGITAL to "2010-04-01", rule = TitleAvailability.ANY_TIME).at shouldBe day("2010-04-01")
            find(rule = TitleAvailability.ANY_TIME).at shouldBe addedAt
        }

        test("uploads aren't only from cinemas since about the home release, and of old movies since long before it") {
            fun start(
                vararg dates: Pair<ReleaseDateType, String>,
                year: Int? = null,
            ) = Availability.findHomeStart(rowsOf(*dates), year, now)
            start(ReleaseDateType.CINEMA to "2026-02-01", ReleaseDateType.DIGITAL to "2026-04-01") shouldBe day("2026-03-31")
            // An edition of 2019 is the only date that is known.
            start(ReleaseDateType.DIGITAL to "2019-04-01", year = 1994) shouldBe day("1995-12-30")
            start(ReleaseDateType.CINEMA to "1994-01-01", ReleaseDateType.DISC to "2019-04-01") shouldBe day("1994-12-31")
            // It was at a festival two years before.
            start(
                ReleaseDateType.PREMIERE to "2024-01-01",
                ReleaseDateType.CINEMA to "2026-02-01",
                ReleaseDateType.DIGITAL to "2026-04-01",
                year = 2024,
            ) shouldBe day("2026-03-31")
            start() shouldBe null
        }

        test("impossible dates are ignored") {
            val cinema = ReleaseDateType.CINEMA to "2026-11-01"
            val estimated = Availability(day("2027-01-30"), AvailabilityBasis.ESTIMATED)
            // The disc of an older movie with the same name.
            find(cinema, ReleaseDateType.DISC to "2004-01-01") shouldBe estimated
            find(cinema, ReleaseDateType.DISC to "1700-01-01") shouldBe estimated
            find(cinema, ReleaseDateType.DIGITAL to "2099-01-01") shouldBe estimated
            // Some appear at home first.
            find(cinema, ReleaseDateType.DIGITAL to "2026-10-20").basis shouldBe AvailabilityBasis.HOME_RELEASE
            find(year = 0).basis shouldBe AvailabilityBasis.NO_DATE
            find(year = 9999).basis shouldBe AvailabilityBasis.NO_DATE
        }
    })
