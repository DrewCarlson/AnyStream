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
package anystream.screens

import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.presentation.player.StillWatching
import anystream.settle
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.hours
import kotlin.time.TestTimeSource

class WatchInputTest {
    @Test
    fun everythingTheUserDoesOnThePageCounts() =
        runTest {
            val time = TestTimeSource()
            val stillWatching = StillWatching(time)
            val root = document.createElement("div")
            val composition = renderComposable(root) {
                FakeApp(FakeServer().client, FakeRouter()) { WatchInput(stillWatching) }
            }
            settle()

            fun isUnsureAfter(event: Event?): Boolean {
                repeat(3) { stillWatching.onAutomaticStart() }
                time += 2.hours
                event?.let(document.body!!::dispatchEvent)
                return stillWatching.isUnsure
            }

            fun mouseEvent(movement: Int) =
                Event("pointermove").also {
                    it.asDynamic().movementX = movement
                    it.asDynamic().movementY = 0
                }
            assertEquals(true, isUnsureAfter(null))
            assertEquals(false, isUnsureAfter(KeyboardEvent("keydown")))
            assertEquals(false, isUnsureAfter(Event("pointerdown")))
            assertEquals(false, isUnsureAfter(mouseEvent(3)))
            assertEquals(true, isUnsureAfter(mouseEvent(0)))
            composition.dispose()
            assertEquals(true, isUnsureAfter(KeyboardEvent("keydown")))
        }
}
