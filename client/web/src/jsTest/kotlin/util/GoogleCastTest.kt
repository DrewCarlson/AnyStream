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

import anystream.client.cast.CastSubtitle
import anystream.models.SubtitleTrack
import js.objects.unsafeJso
import kotlinx.browser.document
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class GoogleCastTest {
    @Test
    fun nothingIsLoadedFromGoogleByItself() {
        assertFalse(GoogleCast.canCast)
        assertNull(document.querySelector("script[src*=gstatic]"))
    }

    @Test
    fun tellsWhatTheTvDoes() {
        val state = unsafeJso<dynamic> {
            playerState = "PLAYING"
            getEstimatedTime = { 12.0 }
        }
        val media = CastMedia(null, state.unsafeCast<Any>())
        assertEquals(CastPlayback.PLAYING, media.playback)
        assertEquals(12.seconds, media.position)
        state.playerState = "IDLE"
        state.idleReason = "FINISHED"
        assertEquals(CastPlayback.ENDED, media.playback)
        state.idleReason = "ERROR"
        assertEquals(CastPlayback.FAILED, media.playback)
        state.idleReason = "INTERRUPTED"
        assertEquals(CastPlayback.STOPPED, media.playback)
        state.playerState = "BUFFERING"
        assertEquals(CastPlayback.LOADING, media.playback)
    }

    @Test
    fun showsOnlyTheChosenSubtitle() {
        val subtitles = listOf("a", "b").mapIndexed { index, id -> CastSubtitle(index + 1, SubtitleTrack(id, "subrip"), "/$id") }
        assertContentEquals(arrayOf(2), subtitles.activeTrackIds("b"))
        assertContentEquals(emptyArray(), subtitles.activeTrackIds(null))
    }

    @Test
    fun aScriptThatDidNotLoadIsLoadedAgain() {
        val head = document.head!!
        val scripts = mutableListOf<HTMLElement>()
        // Nothing may really be loaded.
        head.asDynamic().appendChild = { node: HTMLElement ->
            scripts += node
            node
        }
        try {
            GoogleCast.turnOn()
            GoogleCast.turnOn()
            assertEquals(1, scripts.size)
            scripts.last().dispatchEvent(Event("error"))
            GoogleCast.turnOn()
            assertEquals(2, scripts.size)
        } finally {
            // The next test starts as if nothing was loaded.
            scripts.last().dispatchEvent(Event("error"))
            GoogleCast.turnOff()
            js("delete document.head.appendChild")
        }
    }
}
