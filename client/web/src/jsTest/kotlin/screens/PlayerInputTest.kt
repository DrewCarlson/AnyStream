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

import anystream.util.PlayerShortcut
import kotlinx.browser.document
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.Element
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerInputTest {
    private var activities = 0
    private val shortcuts = mutableListOf<PlayerShortcut>()

    @Test
    fun keysThatAControlHandlesAreActivity() =
        withPlayer { player ->
            val slider = player.querySelector("[role=slider]")!!
            slider.addEventListener("keydown", { it.preventDefault() })
            slider.press("ArrowRight")
            assertEquals(1, activities)
            player.querySelector("input")!!.press("ArrowUp")
            assertEquals(2, activities)
            assertEquals(emptyList(), shortcuts)
        }

    @Test
    fun otherKeysAreNoActivityWithoutAFocusedControl() =
        withPlayer { player ->
            player.press("x")
            document.body!!.press("x")
            assertEquals(0, activities)
            player.press("m")
            assertEquals(1, activities)
            assertEquals(listOf<PlayerShortcut>(PlayerShortcut.ToggleSound), shortcuts)
        }

    @Test
    fun touchingTheControlsIsActivity() =
        withPlayer { player ->
            val types = listOf("pointerdown", "pointermove", "pointerup")
            types.forEach { player.querySelector("[role=slider]")!!.dispatchEvent(Event(it, EventInit(bubbles = true))) }
            assertEquals(3, activities)
            // A tap there only shows the controls when they are hidden, and the buttons on it would move away from the finger.
            listOf("video", ".as-player-skip").forEach { selector ->
                types.forEach { player.querySelector(selector)!!.dispatchEvent(Event(it, EventInit(bubbles = true))) }
            }
            assertEquals(3, activities)
        }

    private fun Element.press(key: String) {
        dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = key, bubbles = true, cancelable = true)))
    }

    private fun withPlayer(test: (player: Element) -> Unit) {
        val player = document.createElement("div") as HTMLElement
        player.innerHTML =
            """
            <video></video>
            <div class="as-player-skip"></div>
            <div class="as-player-controls"><div role="slider"></div><input type="range"></div>
            """
        document.body!!.appendChild(player)
        val composition = renderComposable(document.createElement("div")) {
            PlayerInput(
                container = player,
                isInMiniMode = false,
                isMenuOpen = false,
                onActivity = { activities++ },
                onShortcut = { shortcuts += it },
            )
        }
        try {
            test(player)
        } finally {
            composition.dispose()
            player.remove()
        }
    }
}
