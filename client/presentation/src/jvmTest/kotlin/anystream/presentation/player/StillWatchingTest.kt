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
package anystream.presentation.player

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

class StillWatchingTest :
    FunSpec({
        test("it is unsure after three automatic starts and two hours without input") {
            val time = TestTimeSource()
            val stillWatching = StillWatching(time)
            repeat(2) { stillWatching.onAutomaticStart() }
            time += 3.hours
            stillWatching.isUnsure shouldBe false
            stillWatching.onAutomaticStart()
            stillWatching.isUnsure shouldBe true
        }

        test("short episodes go on for two hours, and any input starts over") {
            val time = TestTimeSource()
            val stillWatching = StillWatching(time)
            repeat(5) {
                time += 20.minutes
                stillWatching.onAutomaticStart()
            }
            stillWatching.isUnsure shouldBe false
            time += 20.minutes
            stillWatching.isUnsure shouldBe true

            stillWatching.onInput()
            stillWatching.isUnsure shouldBe false
            time += 2.hours
            stillWatching.isUnsure shouldBe false
            repeat(3) { stillWatching.onAutomaticStart() }
            stillWatching.isUnsure shouldBe true
        }

        test("it can be turned off at any time") {
            var isOn = true
            val time = TestTimeSource()
            val stillWatching = StillWatching(time, isOn = { isOn })
            repeat(3) { stillWatching.onAutomaticStart() }
            time += 2.hours
            stillWatching.isUnsure shouldBe true
            isOn = false
            stillWatching.isUnsure shouldBe false
        }
    })
