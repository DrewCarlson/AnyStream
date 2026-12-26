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

import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.util.PlayerSeeker
import kotlinx.browser.document
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.promise
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(DelicateCoroutinesApi::class)
class PlayerSeekBarTest {
    private val duration = 2.hours + 1.minutes

    @Test
    fun isASliderForScreenReadersAndTheKeyboard() =
        GlobalScope.promise {
            val seeks = mutableListOf<Duration>()
            val position = 1.hours + 2.minutes + 3.seconds
            val seeker = PlayerSeeker(GlobalScope, { position }, { duration }) { seeks += it }
            val root = document.createElement("div") as HTMLElement
            val chapters = listOf(
                MediaMarker(MediaMarkerType.CHAPTER, ZERO, 1.hours, "One"),
                MediaMarker(MediaMarkerType.CHAPTER, 1.hours, duration, "Two"),
            )
            val composition = renderComposable(root) {
                SeekBar(position, duration, buffered = 0.6, chapters, previews = null, seeker)
            }
            val slider = root.querySelector("[role=slider]") as HTMLElement
            assertEquals("0", slider.getAttribute("tabindex"))
            assertEquals("3723", slider.getAttribute("aria-valuenow"))
            assertEquals("7260", slider.getAttribute("aria-valuemax"))
            assertEquals("1 hour 2 minutes 3 seconds of 2 hours 1 minute", slider.getAttribute("aria-valuetext"))
            // The first one starts with the video.
            assertEquals(1, root.querySelectorAll(".as-seek-chapter").length)

            listOf("ArrowRight", "ArrowUp", "ArrowLeft", "PageUp").forEach {
                slider.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = it, bubbles = true)))
            }
            delay(100.milliseconds)
            assertEquals("1 hour 3 minutes 13 seconds of 2 hours 1 minute", slider.getAttribute("aria-valuetext"))
            assertEquals("Two1:03:13", root.querySelector(".as-seek-preview")?.textContent)
            delay(200.milliseconds)
            assertEquals(listOf(position + 70.seconds), seeks)
            composition.dispose()
        }

    @Test
    fun previewsFollowThePointerUntilTheyReachTheEdge() {
        fun start(
            center: Double,
            width: Double,
        ) = previewStart(center, width, from = 8.0, to = 992.0)
        // The picture is at the edge already, the time is still in the middle of the pointer.
        assertEquals(8.0, start(center = 60.0, width = 240.0))
        assertEquals(30.0, start(center = 60.0, width = 60.0))
        assertEquals(752.0, start(center = 940.0, width = 240.0))
        assertEquals(910.0, start(center = 940.0, width = 60.0))
        assertEquals(380.0, start(center = 500.0, width = 240.0))
        assertEquals(932.0, start(center = 1000.0, width = 60.0))
    }

    @Test
    fun speaksTimes() {
        assertEquals("0 seconds", ZERO.spoken())
        assertEquals("1 minute 1 second", 61.seconds.spoken())
        assertEquals("2 hours", 2.hours.spoken())
    }
}
