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
package anystream.service.stream.viewing

import anystream.db.ViewedDay
import anystream.models.api.ViewingDay
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ViewingAllowanceTest :
    FunSpec({
        val zone = TimeZoneContext.System.get("Europe/Berlin")
        val date = LocalDate(2026, 1, 5)
        val midnight = Instant.parse("2026-01-04T23:00:00Z")

        /** From 8:00 to 20:00, for one hour. */
        val hours = ViewingDay(maxMinutes = 60, fromMinute = 8 * 60, untilMinute = 20 * 60)

        fun allow(
            limits: ViewingDay,
            time: Duration,
            viewed: ViewedDay = ViewedDay(),
        ) = ViewingAllowance(limits, date, zone, viewed, midnight + time)

        test("what ends first counts") {
            allow(ViewingDay(), 23.hours).run { left to message } shouldBe (null to null)
            allow(ViewingDay(maxMinutes = 60), 23.hours + 30.minutes, ViewedDay(20.minutes)).left shouldBe 40.minutes
            allow(hours, 12.hours).left shouldBe 60.minutes
            allow(hours, 19.hours + 50.minutes).left shouldBe 10.minutes
            // The next day has its own hours.
            allow(ViewingDay(fromMinute = 8 * 60), 23.hours).left.shouldBeNull()
        }

        test("outside of the limits it tells why") {
            allow(hours, 7.hours).run { left to message } shouldBe (ZERO to "It's too early to watch. You can start at 8:00.")
            allow(hours, 20.hours).message.shouldNotBeNull() shouldContain "too late"
            allow(hours, 12.hours, ViewedDay(61.minutes)).run {
                left shouldBe ZERO
                message.shouldNotBeNull() shouldContain "is over"
            }
            allow(ViewingDay(maxMinutes = 0), 12.hours).message.shouldNotBeNull() shouldContain "no watching time"
        }

        test("more time is added to what is left") {
            fun extended(
                limits: ViewingDay,
                time: Duration,
                viewed: ViewedDay = ViewedDay(),
            ) = allow(limits, time, allow(limits, time, viewed).extend(15.minutes)).left

            extended(hours, 12.hours, ViewedDay(20.minutes)) shouldBe 55.minutes
            // More was watched than allowed, for example because the limit was changed.
            extended(hours, 12.hours, ViewedDay(3.hours)) shouldBe 15.minutes
            extended(hours, 19.hours + 50.minutes) shouldBe 25.minutes
            extended(hours, 6.hours) shouldBe 15.minutes
            extended(hours, 22.hours, ViewedDay(60.minutes)) shouldBe 15.minutes
            // Tomorrow has its own time.
            extended(ViewingDay(untilMinute = 20 * 60), 23.hours + 50.minutes).shouldBeNull()
            allow(ViewingDay(), 12.hours).extend(15.minutes) shouldBe ViewedDay()
        }

        test("time added in the morning doesn't open the evening") {
            val viewed = allow(hours, 6.hours).extend(15.minutes)
            allow(hours, 6.hours + 15.minutes, viewed).left shouldBe ZERO
            allow(hours, 8.hours, viewed).left shouldBe 60.minutes
            allow(hours, 20.hours, viewed).left shouldBe ZERO
        }

        test("the messages fit into the frame that closes a socket") {
            listOf(
                allow(hours, 7.hours),
                allow(hours, 21.hours),
                allow(hours, 12.hours, ViewedDay(2.hours)),
                allow(ViewingDay(maxMinutes = 0), 12.hours),
            ).forEach {
                (
                    it.message
                        .shouldNotBeNull()
                        .encodeToByteArray()
                        .size <= 123
                ) shouldBe true
            }
        }
    })
