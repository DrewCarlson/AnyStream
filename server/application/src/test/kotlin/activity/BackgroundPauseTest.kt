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
package anystream.activity

import anystream.db.SettingsDao
import anystream.models.api.ActivityPauseRequest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class BackgroundPauseTest :
    FunSpec({
        var saved = ""
        val settings = mockk<SettingsDao> {
            coEvery { getText(any()) } answers { saved }
            coEvery { savePausedUntil(any()) } answers { saved = firstArg() }
        }
        val start = Instant.fromEpochMilliseconds(0)

        fun TestScope.createPause(dao: SettingsDao = settings) =
            BackgroundPause(
                dao,
                backgroundScope,
                object : Clock {
                    override fun now() = Instant.fromEpochMilliseconds(currentTime)
                },
            )

        beforeTest { saved = "" }

        test("a pause ends by itself") {
            runTest {
                val pause = createPause()
                pause.isPaused() shouldBe false
                pause.set(ActivityPauseRequest(isPaused = true, until = start + 1.hours))
                pause.state.value shouldBe PauseState(isPaused = true, until = start + 1.hours)
                advanceTimeBy(59.minutes)
                pause.isPaused() shouldBe true
                advanceTimeBy(2.minutes)
                pause.state.value shouldBe PauseState()
                createPause().isPaused() shouldBe false
            }
        }

        test("a pause is kept after a restart, until somebody ends it") {
            runTest {
                createPause().set(ActivityPauseRequest(isPaused = true, until = start + 1.hours))
                createPause().run {
                    isPaused() shouldBe true
                    state.value.until shouldBe start + 1.hours
                    set(ActivityPauseRequest(isPaused = true))
                }
                advanceTimeBy(48.hours)
                val pause = createPause()
                pause.isPaused() shouldBe true
                pause.state.value.until shouldBe null
                pause.set(ActivityPauseRequest(isPaused = false))
                pause.isPaused() shouldBe false
                createPause().isPaused() shouldBe false
            }
        }

        test("a pause is kept when it can't be read at first") {
            runTest {
                val broken = mockk<SettingsDao> {
                    coEvery { getText(any()) } throws IOException("Locked") andThen "resumed"
                }
                val pause = createPause(broken)
                pause.isPaused() shouldBe true
                pause.state.value shouldBe PauseState(isPaused = true)
            }
        }

        test("times in the past and broken values are no pause") {
            runTest {
                val pause = createPause()
                pause.set(ActivityPauseRequest(isPaused = true, until = start))
                pause.isPaused() shouldBe false
                saved = "something"
                createPause().isPaused() shouldBe false
            }
        }
    })
