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
package anystream.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.all
import anystream.presentation.player.ButtonReveal
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.FocusEvent
import org.w3c.dom.events.FocusEventInit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class PlayerPillsTest {
    @Test
    fun aButtonShowsItselfAndThenComesWithTheControls() =
        runTest {
            var areControlsVisible by mutableStateOf(false)
            var isOffered by mutableStateOf(true)
            var clicks = 0
            val reveal = ButtonReveal(300.milliseconds).apply { start() }
            val root = document.createElement("div").also { document.body!!.appendChild(it) }
            val composition = renderComposable(root) {
                PlayerPills(
                    pills = if (isOffered) listOf(PlayerPill("Skip intro", "bi-fast-forward-fill") { clicks++ }) else emptyList(),
                    reveal = reveal,
                    areControlsVisible = areControlsVisible,
                    isRaised = true,
                    isPlaying = true,
                )
            }

            fun isVisible() = root.querySelector(".as-player-skip.is-visible") != null
            assertTrue(isVisible())
            assertEquals("Skip intro", root.all("button").single().textContent)
            waitUntil { !isVisible() }
            assertFalse(reveal.isActive)
            // It can still be reached with the keyboard.
            assertEquals(1, root.all("button").size)

            areControlsVisible = true
            waitUntil { isVisible() }
            (root.querySelector("button") as HTMLElement).click()
            assertEquals(1, clicks)

            isOffered = false
            waitUntil { !isVisible() }
            root.all("button").forEach { it.click() }
            assertEquals(1, clicks)
            waitUntil { root.all("button").isEmpty() }
            assertTrue(root.all("button").isEmpty())
            composition.dispose()
            root.remove()
        }

    @Test
    fun aButtonDoesntWaitBecauseTheOneBeforeItWasUsed() =
        runTest {
            val reveal = ButtonReveal(300.milliseconds).apply { start() }
            var label by mutableStateOf("Skip recap")
            val root = document.createElement("div").also { document.body!!.appendChild(it) }
            val composition = renderComposable(root) {
                val pill = PlayerPill(label, "bi-fast-forward-fill") {
                    label = "Skip intro"
                    reveal.start()
                }
                PlayerPills(listOf(pill), reveal, areControlsVisible = false, isRaised = false, isPlaying = true)
            }

            fun isVisible() = root.querySelector(".as-player-skip.is-visible") != null
            val button = root.all("button").single()
            settle(50)
            button.dispatchEvent(FocusEvent("focusin", FocusEventInit(bubbles = true)))
            settle(600)
            assertTrue(isVisible())
            button.click()
            waitUntil { root.all("button").single().textContent == "Skip intro" }
            assertTrue(isVisible())
            waitUntil { !isVisible() }
            assertFalse(isVisible())
            composition.dispose()
            root.remove()
        }

    @Test
    fun aButtonStaysVisibleWhileItIsPressed() =
        runTest {
            val reveal = ButtonReveal(300.milliseconds).apply { start() }
            val root = document.createElement("div").also { document.body!!.appendChild(it) }
            val composition = renderComposable(root) {
                val pill = PlayerPill("Skip intro", "bi-fast-forward-fill") {}
                PlayerPills(listOf(pill), reveal, areControlsVisible = false, isRaised = true, isPlaying = true)
            }

            fun has(name: String) = root.querySelector(".as-player-skip.$name") != null
            val button = root.all("button").single()
            settle(50)
            button.dispatchEvent(Event("pointerdown", EventInit(bubbles = true)))
            settle(600)
            assertTrue(has("is-visible"))
            button.dispatchEvent(Event("pointerup", EventInit(bubbles = true)))
            waitUntil { !has("is-visible") }
            assertFalse(has("is-visible"))
            composition.dispose()
            root.remove()
        }

    @Test
    fun aMenuDoesntStartTheButtonAgain() =
        runTest {
            val reveal = ButtonReveal(300.milliseconds).apply { start() }
            var isCovered by mutableStateOf(false)
            var clicks = 0
            val root = document.createElement("div").also { document.body!!.appendChild(it) }
            val composition = renderComposable(root) {
                val pill = PlayerPill("Skip intro", "bi-fast-forward-fill") { clicks++ }
                PlayerPills(listOf(pill), reveal, areControlsVisible = false, isRaised = false, isPlaying = true, isCovered = isCovered)
            }

            fun isVisible() = root.querySelector(".as-player-skip.is-visible") != null
            val time = root.querySelector(".as-player-pill-time")
            isCovered = true
            waitUntil { !isVisible() }
            settle(600)
            assertFalse(isVisible())
            assertTrue(reveal.isActive)
            root.all("button").single().click()
            assertEquals(0, clicks)
            isCovered = false
            waitUntil { isVisible() }
            assertTrue(isVisible())
            assertSame(time, root.querySelector(".as-player-pill-time"))
            composition.dispose()
            root.remove()
        }
}
