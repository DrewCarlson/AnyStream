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

import kotlinx.browser.window
import org.w3c.dom.events.EventTarget
import kotlin.math.abs

private const val MIN_DISTANCE = 48.0

/** @param action is called when a finger was moved quickly to the side, forward is to the left. */
internal fun EventTarget.onSwipe(action: (isForward: Boolean) -> Unit) {
    var start: dynamic = null
    var startTime = 0.0
    addEventListener("touchstart", { event ->
        val touches = event.asDynamic().touches
        // Two fingers enlarge the page, which is moved with one afterwards.
        val isZoomed = (window.asDynamic().visualViewport?.scale ?: 1.0).unsafeCast<Double>() > 1.01
        start = if (touches.length == 1 && !isZoomed) touches[0] else null
        startTime = event.timeStamp.toDouble()
    }, PASSIVE)
    addEventListener("touchend", { event ->
        val from = start ?: return@addEventListener
        start = null
        val to = event.asDynamic().changedTouches[0]
        val x = (to.clientX - from.clientX).unsafeCast<Double>()
        val y = (to.clientY - from.clientY).unsafeCast<Double>()
        // A slow one selects text.
        val isQuick = event.timeStamp.toDouble() - startTime < 600
        if (isQuick && abs(x) > MIN_DISTANCE && abs(x) > 2 * abs(y)) action(x < 0)
    }, PASSIVE)
    addEventListener("touchcancel", { start = null }, PASSIVE)
}

private val PASSIVE: dynamic = js("({ passive: true })")
