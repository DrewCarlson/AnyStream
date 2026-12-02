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
package anystream.client.together

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class ClockSyncTest :
    FunSpec({
        test("nothing is known before the first answer") {
            ClockSync().offset.shouldBeNull()
        }

        test("the fastest answer counts") {
            val clock = ClockSync()
            // The way back took much longer than the way there.
            clock.add(sentAt = 1_000, receivedAt = 1_900, serverTime = 51_010)
            clock.offset shouldBe 49_560
            clock.add(sentAt = 2_000, receivedAt = 2_020, serverTime = 52_010)
            clock.offset shouldBe 50_000
            clock.add(sentAt = 3_000, receivedAt = 3_800, serverTime = 53_010)
            clock.offset shouldBe 50_000
        }

        test("an old answer is forgotten, clocks don't run at the same speed") {
            val clock = ClockSync()
            clock.add(sentAt = 0, receivedAt = 2, serverTime = 1_001)
            repeat(8) { clock.add(sentAt = 10_000L * it, receivedAt = 10_000L * it + 20, serverTime = 10_000L * it + 1_110) }
            clock.offset shouldBe 1_100
        }

        test("answers from before the device slept are ignored") {
            val clock = ClockSync()
            clock.add(sentAt = 100, receivedAt = 50, serverTime = 1_000)
            clock.offset.shouldBeNull()
        }
    })
