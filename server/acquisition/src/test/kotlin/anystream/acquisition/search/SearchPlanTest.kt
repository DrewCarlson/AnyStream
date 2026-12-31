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
package anystream.acquisition.search

import anystream.acquisition.decision.ImprovingTime
import anystream.acquisition.wanted.Availability
import anystream.db.ACQUISITION_TIME
import anystream.models.AvailabilityBasis
import anystream.models.WantedFileState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class SearchPlanTest :
    FunSpec({
        val start = ACQUISITION_TIME

        /** The first times when each search happens as planned and finds nothing. */
        fun plan(
            count: Int,
            availability: Availability,
            monitoredAt: Instant = start,
            fileState: WantedFileState = WantedFileState.NONE,
            importedAt: Instant? = null,
        ): List<Duration> =
            generateSequence(SearchPlan.findNext(availability, monitoredAt, fileState, importedAt, null)) { last ->
                SearchPlan.findNext(availability, monitoredAt, fileState, importedAt, last)
            }.take(count).map { it - start }.toList()

        fun home(at: Instant) = Availability(at, AvailabilityBasis.HOME_RELEASE)

        test("a new movie is searched often at first") {
            val expected = listOf(0.hours, 6.hours, 1.days, 3.days, 7.days, 14.days, 44.days, 74.days)
            plan(8, home(start)) shouldBe expected
            plan(8, home(start - 30.days)) shouldBe expected
            // From its release on when it was monitored before.
            plan(8, home(start), monitoredAt = start - 60.days) shouldBe expected
        }

        test("an old movie isn't") {
            plan(4, home(start - 31.days)) shouldBe listOf(0.days, 7.days, 37.days, 67.days)
        }

        fun aired(at: Instant) = Availability(at, AvailabilityBasis.AIR_DATE)

        test("a new episode is searched often at first, and every week for two months") {
            val expected = listOf(6.hours, 30.hours) + listOf(2, 4, 7, 14, 21, 28, 35, 42, 49, 56, 86, 116).map { it.days }
            plan(14, aired(start)) shouldBe expected
            plan(14, aired(start), monitoredAt = start - 60.days) shouldBe expected
        }

        test("an episode that aired some days before is searched at once, and then at the usual times") {
            plan(4, aired(start - 50.hours)) shouldBe listOf(0.hours, 46.hours, 118.hours, 286.hours)
            plan(3, aired(start - 2.hours)) shouldBe listOf(4.hours, 28.hours, 46.hours)
            // The next one would follow only an hour later.
            plan(2, aired(start - 29.hours)) shouldBe listOf(0.hours, 19.hours)
        }

        test("an old episode is searched at once, and then rarely") {
            plan(4, aired(start - 31.days)) shouldBe listOf(0.days, 7.days, 37.days, 67.days)
        }

        test("a show that is turned off and on isn't searched again at once") {
            fun findNext(
                airedAt: Instant,
                last: Instant,
            ) = SearchPlan.findNext(aired(airedAt), start, WantedFileState.NONE, null, last)
            findNext(start - 900.days, start - 1.hours) shouldBe start - 1.hours + 7.days
            findNext(start - 900.days, start - 30.days) shouldBe start
            findNext(start - 2.days, start - 1.hours) shouldBe start + 23.hours
            findNext(start - 2.days, start - 20.days) shouldBe start
        }

        test("a movie without an exact date is searched every week for half a year") {
            val times = plan(29, Availability(start, AvailabilityBasis.ESTIMATED))
            times.take(26) shouldBe List(26) { it.days * 7 }
            times.drop(26) shouldBe listOf(205.days, 235.days, 265.days)
        }

        test("before its release, a movie is searched every week when somebody wants that") {
            val availability = Availability(start, AvailabilityBasis.ANY_TIME, home(start + 17.days))
            plan(6, availability) shouldBe listOf(0.days, 7.days, 14.days, 17.days, 17.days + 6.hours, 18.days)
            plan(3, Availability(start, AvailabilityBasis.ANY_TIME, Availability(null, AvailabilityBasis.NO_DATE))) shouldBe
                listOf(0.days, 7.days, 14.days)
            val old = Availability(start - 900.days, AvailabilityBasis.ANY_TIME, home(start - 900.days))
            plan(3, old) shouldBe listOf(0.days, 7.days, 37.days)
        }

        test("there is one search after a long downtime") {
            val next = SearchPlan.findNext(home(start), start, WantedFileState.NONE, null, start + 200.days)
            next shouldBe start + 224.days
        }

        test("a better file is searched six times, and only for files that the server has imported") {
            fun planBetter(
                importedAt: Instant?,
                monitoredAt: Instant = start,
            ) = plan(9, home(start - 90.days), monitoredAt, WantedFileState.BELOW_TARGET, importedAt)
            planBetter(start) shouldBe List(6) { 30.days * (it + 1) }
            planBetter(start, monitoredAt = start + 100.days) shouldBe listOf(120.days, 150.days, 180.days)
            planBetter(null) shouldBe emptyList()
        }

        test("with a policy, a better file is searched often at first and only for some days") {
            fun planBetter(
                time: ImprovingTime,
                monitoredAt: Instant = start,
            ) = generateSequence(
                { SearchPlan.findNext(home(start), monitoredAt, WantedFileState.BELOW_TARGET, start, null, time) },
            ) { last ->
                SearchPlan.findNext(home(start), monitoredAt, WantedFileState.BELOW_TARGET, start, last, time)
            }.map { it - start }.toList()
            planBetter(ImprovingTime(start, start + 30.days, 60.minutes)) shouldBe
                listOf(1.hours, 6.hours, 24.hours, 3.days, 7.days, 14.days, 21.days)
            planBetter(ImprovingTime(start, start + 90.days, 60.minutes)).drop(7) shouldBe listOf(51.days, 81.days)
            planBetter(ImprovingTime(start, start + 5.days, 24.hours)) shouldBe listOf(1.days, 3.days)
            // Somebody has asked for it a year after the import.
            planBetter(ImprovingTime(start + 365.days, start + 367.days, 60.minutes)) shouldBe listOf(1, 6, 24).map { 365.days + it.hours }
        }

        test("nothing is searched without a date or for other files") {
            SearchPlan.findNext(Availability(null, AvailabilityBasis.NO_DATE), start, WantedFileState.NONE, null, null).shouldBeNull()
            (WantedFileState.entries - WantedFileState.NONE - WantedFileState.BELOW_TARGET).forEach {
                SearchPlan.findNext(home(start), start, it, start, null).shouldBeNull()
            }
        }
    })
