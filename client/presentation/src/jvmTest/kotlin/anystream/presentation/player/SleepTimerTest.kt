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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerTest :
    FunSpec({
        class Fixture(
            scope: TestScope,
        ) {
            var pauses = 0
            val timer = SleepTimer(scope.backgroundScope) { pauses += 1 }
            val minutesLeft get() = timer.state.value?.minutesLeft
        }

        test("pauses once after the chosen time") {
            runTest {
                Fixture(this).run {
                    timer.choose(SleepTime.MINUTES_15)
                    minutesLeft shouldBe 15
                    advanceTimeBy(14.minutes + 30.seconds)
                    minutesLeft shouldBe 1
                    // Episodes that end don't matter.
                    timer.onEnded()
                    pauses shouldBe 0
                    advanceTimeBy(31.seconds)
                    pauses shouldBe 1
                    timer.state.value shouldBe null
                    advanceTimeBy(60.minutes)
                    pauses shouldBe 1
                }
            }
        }

        test("starts again when it is chosen again, and can be turned off") {
            runTest {
                Fixture(this).run {
                    timer.choose(SleepTime.MINUTES_30)
                    advanceTimeBy(29.minutes)
                    timer.choose(SleepTime.MINUTES_30)
                    advanceTimeBy(29.minutes + 1.seconds)
                    pauses shouldBe 0
                    minutesLeft shouldBe 1
                    timer.choose(null)
                    timer.state.value shouldBe null
                    advanceTimeBy(60.minutes)
                    timer.onEnded()
                    pauses shouldBe 0
                }
            }
        }

        test("pauses at the end, whenever that is") {
            runTest {
                Fixture(this).run {
                    timer.choose(SleepTime.MINUTES_15)
                    timer.choose(SleepTime.END)
                    runCurrent()
                    timer.state.value shouldBe SleepTimer.State(SleepTime.END, minutesLeft = null)
                    advanceTimeBy(200.minutes)
                    pauses shouldBe 0
                    timer.onEnded()
                    timer.onEnded()
                    pauses shouldBe 1
                    timer.state.value shouldBe null
                }
            }
        }
    })
