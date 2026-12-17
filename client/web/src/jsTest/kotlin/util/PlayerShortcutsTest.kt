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
package anystream.util

import anystream.util.PlayerShortcut.*
import kotlinx.browser.document
import org.w3c.dom.asList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PlayerShortcutsTest {
    private val arrows = listOf("ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown")

    @Test
    fun mapsTheKeys() {
        mapOf(
            " " to TogglePlayback,
            "k" to TogglePlayback,
            "K" to TogglePlayback,
            "ArrowLeft" to SeekBy((-10).seconds),
            "ArrowRight" to SeekBy(10.seconds),
            "j" to SeekBy((-30).seconds),
            "l" to SeekBy(30.seconds),
            "ArrowUp" to ChangeVolume(1),
            "ArrowDown" to ChangeVolume(-1),
            "m" to ToggleSound,
            "f" to ToggleFullscreen,
            "c" to ToggleSubtitles,
            "g" to DelaySubtitles((-100).milliseconds),
            "h" to DelaySubtitles(100.milliseconds),
            "p" to PreviousEpisode,
            "n" to NextEpisode,
            "0" to SeekTo(0.0),
            "9" to SeekTo(0.9),
            "Escape" to Back,
            "?" to ShowKeys,
            "Tab" to null,
            "Enter" to null,
            "x" to null,
            "F5" to null,
            "Unidentified" to null,
            "" to null,
            // A digit, but not on the keys that are meant.
            "\u0663" to null,
        ).forEach { (key, shortcut) -> assertEquals(shortcut, playerShortcut(key), "'$key'") }
    }

    @Test
    fun onlyExplainsKeysThatWork() {
        val names = mapOf("Space" to " ", "Esc" to "Escape") + listOf("←", "→", "↑", "↓").zip(arrows)
        PLAYER_KEYS.flatMap { it.keys }.flatMap { if ('–' in it) it.split('–') else listOf(it) }.forEach { key ->
            assertNotNull(playerShortcut(names[key] ?: key), key)
        }
    }

    @Test
    fun leavesTextAlone() {
        (arrows + listOf(" ", "k", "0", "Escape")).forEach { assertEquals(null, playerShortcut(it, KeyTarget.TEXT)) }
    }

    @Test
    fun spacePressesTheFocusedButton() {
        assertEquals(null, playerShortcut(" ", KeyTarget.BUTTON))
        assertEquals(TogglePlayback, playerShortcut("k", KeyTarget.BUTTON))
        assertEquals(SeekBy(10.seconds), playerShortcut("ArrowRight", KeyTarget.BUTTON))
    }

    @Test
    fun arrowsBelongToSlidersAndTheMenu() {
        arrows.forEach { key ->
            assertEquals(null, playerShortcut(key, KeyTarget.SLIDER))
            assertEquals(null, playerShortcut(key, isMenuOpen = true))
        }
        assertEquals(TogglePlayback, playerShortcut(" ", KeyTarget.SLIDER))
        assertEquals(Back, playerShortcut("Escape", KeyTarget.BUTTON, isMenuOpen = true))
    }

    @Test
    fun onlySmallStepsRepeat() {
        assertTrue(listOf(SeekBy(10.seconds), ChangeVolume(1), DelaySubtitles(100.milliseconds)).all { it.isRepeatable })
        assertFalse(listOf(TogglePlayback, SeekTo(0.5), ToggleSound, NextEpisode, Back).any { it.isRepeatable })
    }

    @Test
    fun knowsWhatHasTheFocus() {
        val root = document.createElement("div")
        root.innerHTML = """
            <button><i data-target="BUTTON"></i></button>
            <a href="/"><b data-target="BUTTON"></b></a>
            <input data-target="TEXT">
            <input type="search" data-target="TEXT">
            <textarea data-target="TEXT"></textarea>
            <select data-target="TEXT"></select>
            <div contenteditable="true"><p data-target="TEXT"></p></div>
            <input type="range" data-target="SLIDER">
            <input type="checkbox" data-target="BUTTON">
            <video data-target="OTHER"></video>
        """
        root.querySelectorAll("[data-target]").asList().map { it as org.w3c.dom.Element }.forEach {
            assertEquals(it.getAttribute("data-target"), it.toKeyTarget().name, it.outerHTML)
        }
        assertEquals(KeyTarget.OTHER, null.toKeyTarget())
    }
}
