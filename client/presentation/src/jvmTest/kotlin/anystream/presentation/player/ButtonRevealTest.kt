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
package anystream.presentation.player

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ButtonRevealTest :
    FunSpec({
        test("a button shows itself for its time") {
            val reveal = ButtonReveal()
            reveal.isActive shouldBe false
            reveal.advance(1.seconds)
            reveal.isActive shouldBe false

            reveal.start()
            reveal.share shouldBe 1f
            reveal.advance(REVEAL_TIME / 2)
            reveal.run { isActive to share } shouldBe (true to 0.5f)
            reveal.advance(REVEAL_TIME)
            reveal.run { isActive to share } shouldBe (false to 0f)

            reveal.start()
            reveal.end()
            reveal.isActive shouldBe false
        }

        test("the time stands still while it is held, and in the background") {
            runTest {
                val clock = BroadcastFrameClock()
                var now = 0.seconds
                var isHeld by mutableStateOf(true)
                val reveal = ButtonReveal(2.seconds)

                fun frames(count: Int) =
                    repeat(count) {
                        Snapshot.sendApplyNotifications()
                        runCurrent()
                        now += 100.milliseconds
                        clock.sendFrame(now.inWholeNanoseconds)
                        runCurrent()
                    }
                reveal.start()
                val job = launch(clock) { reveal.countDown { isHeld } }
                frames(30)
                reveal.share shouldBe 1f
                clock.hasAwaiters shouldBe false

                isHeld = false
                // The first one only starts the time.
                frames(11)
                reveal.share shouldBe 0.5f
                isHeld = true
                frames(30)
                val shareWhileHeld = reveal.share
                (shareWhileHeld >= 0.4f) shouldBe true

                isHeld = false
                frames(1)
                now += 60.seconds
                frames(1)
                reveal.isActive shouldBe true
                frames(20)
                reveal.isActive shouldBe false
                job.isCompleted shouldBe true
            }
        }
    })
