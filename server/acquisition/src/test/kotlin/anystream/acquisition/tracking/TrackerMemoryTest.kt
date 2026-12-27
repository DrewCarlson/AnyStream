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
package anystream.acquisition.tracking

import anystream.acquisition.TestClock
import anystream.models.AcquisitionId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class TrackerMemoryTest :
    FunSpec({
        val id = AcquisitionId("a")

        test("only time between two answers counts") {
            val clock = TestClock()
            val memory = TrackerMemory(clock)
            memory.countPresent(id) shouldBe Duration.ZERO
            clock.advance(5.seconds)
            memory.countPresent(id) shouldBe 5.seconds
            // The computer was asleep.
            clock.advance(8.hours)
            memory.countPresent(id) shouldBe 5.minutes
            clock.advance((-1).hours)
            memory.countPresent(id) shouldBe Duration.ZERO
            memory.countNothing(id)
            clock.advance(1.minutes)
            memory.countPresent(id) shouldBe Duration.ZERO
        }

        test("a download is gone after several answers and some time") {
            val clock = TestClock()
            val memory = TrackerMemory(clock)
            memory.countAbsent(id) shouldBe false
            memory.countAbsent(id) shouldBe false
            clock.advance(1.minutes)
            memory.countAbsent(id) shouldBe true
            // The client was away, so it starts anew.
            memory.countNothing(id)
            memory.countAbsent(id) shouldBe false
        }

        test("attempts get rarer") {
            val clock = TestClock()
            val memory = TrackerMemory(clock)
            val waits = (1..8).map {
                memory.canTry(id) shouldBe true
                memory.countAttempt(id)
                var minutes = 0
                while (!memory.canTry(id)) {
                    clock.advance(1.minutes)
                    minutes++
                }
                minutes
            }
            waits shouldBe listOf(1, 2, 4, 8, 16, 32, 60, 60)
            memory.countAttempt(id)
            memory.keepOnly(emptySet())
            memory.canTry(id) shouldBe true
        }

        test("a clock that is set back doesn't stop attempts for longer than usual") {
            val clock = TestClock()
            val memory = TrackerMemory(clock)
            memory.countAttempt(id) shouldBe 1
            memory.canTry(id) shouldBe false
            clock.advance((-24).hours)
            memory.canTry(id) shouldBe true
        }
    })
