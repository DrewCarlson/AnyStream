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

import js.objects.unsafeJso
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes

class BrowserMediaSessionTest {
    private val handlers = mutableMapOf<String, dynamic>()
    private val positions = mutableListOf<Pair<Double, Double>>()
    private val browser = unsafeJso<dynamic> {
        setActionHandler = { action: String, handler: dynamic ->
            if (action == "seekto") throw IllegalArgumentException("unknown action")
            handlers[action] = handler
        }
        setPositionState = { state: dynamic ->
            if (state != null) positions += Pair(state.position as Double, state.duration as Double)
        }
    }

    @Test
    fun goesOnWithoutTheActionsThatTheBrowserDoesNotKnow() {
        var actions = 0
        val session = BrowserMediaSession(browser, onAction = { actions += 1 })
        var plays = 0
        session.setHandler("seekto") {}
        session.setHandler("play") { plays += 1 }
        handlers["play"](null)
        assertEquals(1 to 1, plays to actions)

        session.clear()
        assertEquals(mapOf<String, dynamic>("play" to null), handlers)
        assertEquals("none", browser.playbackState)
    }

    @Test
    fun whatIsClosedLeavesTheControlsToWhatPlaysNow() {
        val video = BrowserMediaSession(browser)
        val music = BrowserMediaSession(browser)
        video.setHandler("play") {}
        video.setHandler("seekforward") {}
        var plays = 0
        music.setHandler("play") { plays += 1 }
        assertEquals(null, handlers["seekforward"])

        assertFalse(video.clear())
        handlers["play"](null)
        assertEquals(1, plays)
        assertTrue(music.clear())
        assertEquals(null, handlers["play"])
    }

    @Test
    fun onlyReportsValidPositions() {
        val session = BrowserMediaSession(browser)
        session.setProgress(1.minutes, ZERO, speed = 1f, isPlaying = true)
        assertEquals(emptyList(), positions)
        assertEquals("playing", browser.playbackState)
        session.setProgress(3.minutes, 2.minutes, speed = 1f, isPlaying = false)
        assertEquals(listOf(120.0 to 120.0), positions)
        assertEquals("paused", browser.playbackState)
    }

    @Test
    fun worksWithoutAMediaSession() {
        val session = BrowserMediaSession(undefined)
        session.setHandler("play") {}
        session.setProgress(ZERO, 1.minutes, speed = 1f, isPlaying = true)
        session.clear()
    }
}
