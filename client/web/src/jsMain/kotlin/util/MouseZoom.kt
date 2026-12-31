/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.events.WheelEvent
import kotlin.math.exp
import kotlin.math.hypot

private const val MAX_ZOOM = 4.0

/** One step of a wheel is 100 pixels and enlarges the page by a fifth. */
private const val WHEEL_SPEED = 0.002

/** Two fingers on a touchpad are reported like a wheel with Ctrl, in much smaller steps. */
private const val PINCH_SPEED = 0.01

/** Some browsers count the lines of a wheel instead of pixels. */
private const val LINE_HEIGHT = 33.0

/** A click that moves less than this doesn't move the page. */
private const val MIN_DRAG = 4.0

/** Enlarges what [area] scrolls, which has to become [scale] times as large. */
@Stable
internal class MouseZoom {
    var scale by mutableStateOf(1.0)
        private set
    var area: HTMLElement? = null

    /** Where the area is scrolled to as soon as it has the new size. */
    private var place: Pair<Double, Double>? = null

    val isZoomed: Boolean get() = scale > 1

    /** What is under the pointer stays there. */
    fun onWheel(event: WheelEvent) {
        val area = area ?: return
        val distance = event.deltaY * if (event.deltaMode == WheelEvent.DOM_DELTA_LINE) LINE_HEIGHT else 1.0
        val newScale = (scale * exp(-distance * if (event.ctrlKey) PINCH_SPEED else WHEEL_SPEED)).coerceIn(1.0, MAX_ZOOM)
        val change = newScale / scale
        if (change == 1.0) return
        scale = newScale
        val bounds = area.getBoundingClientRect()
        val x = event.clientX - bounds.left
        val y = event.clientY - bounds.top
        val (left, top) = place ?: (area.scrollLeft to area.scrollTop)
        place = ((left + x) * change - x).coerceAtLeast(0.0) to ((top + y) * change - y).coerceAtLeast(0.0)
    }

    fun onResized() {
        val (left, top) = place ?: return
        place = null
        area?.scrollTo(left, top)
    }
}

/**
 * The wheel zooms, and a pressed mouse moves what is enlarged. Also over the buttons in it, which aren't clicked by that.
 *
 * @param scrolls whether the wheel scrolls instead, and only zooms together with Ctrl.
 * @return removes it again.
 */
internal fun HTMLElement.onMouseZoom(
    scrolls: () -> Boolean,
    zoom: () -> MouseZoom,
): () -> Unit {
    var last: MouseEvent? = null
    var hasMoved = false
    val onWheel = { event: Event ->
        event as WheelEvent
        if (event.deltaY != 0.0 && (event.ctrlKey || !scrolls())) {
            event.preventDefault()
            zoom().onWheel(event)
        }
    }
    val onDown = { event: Event ->
        event as MouseEvent
        hasMoved = false
        last = event.takeIf { it.button.toInt() == 0 && zoom().isZoomed }
        // The browser would drag the picture away.
        if (last != null) event.preventDefault()
    }
    val onMove = move@{ event: Event ->
        event as MouseEvent
        val from = last ?: return@move
        // The button was released outside of the window.
        if (event.buttons.toInt() and 1 == 0) {
            last = null
            return@move
        }
        val x = (event.clientX - from.clientX).toDouble()
        val y = (event.clientY - from.clientY).toDouble()
        if (!hasMoved && hypot(x, y) < MIN_DRAG) return@move
        hasMoved = true
        last = event
        zoom().area?.scrollBy(-x, -y)
    }
    val onUp = { _: Event -> last = null }
    val onClick = { event: Event ->
        if (hasMoved) {
            event.preventDefault()
            event.stopPropagation()
        }
        hasMoved = false
    }
    addEventListener("wheel", onWheel, js("({ passive: false })"))
    addEventListener("mousedown", onDown)
    addEventListener("click", onClick, true)
    window.addEventListener("mousemove", onMove)
    window.addEventListener("mouseup", onUp)
    return {
        removeEventListener("wheel", onWheel)
        removeEventListener("mousedown", onDown)
        removeEventListener("click", onClick, true)
        window.removeEventListener("mousemove", onMove)
        window.removeEventListener("mouseup", onUp)
    }
}
