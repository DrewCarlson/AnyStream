/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.components

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val MAX_ZOOM = 8f

/** More than this shakes too much in a hand. */
private const val MAX_AUTOMATIC_ZOOM = 5f

/** What is tried while no code is found. */
private val SEARCH_ZOOMS = listOf(1f, 2f, 3f, 2f)
private val SEARCH_INTERVAL = 2.seconds

/** How long a code can be in sight before it counts as unreadable. */
private val READING_TIME = 600.milliseconds

/** A code that is hard to read isn't found in every image. */
private val LONGEST_GAP = 300.milliseconds

/** How much of the image a code should fill. */
private const val CODE_SIZE = 0.5f

/** How far from the middle the edge of a code may get, the image ends at 0.5. */
private const val FARTHEST_EDGE = 0.45f
private const val MAX_STEP = 2f

/** Smaller steps don't help. */
private const val MIN_STEP = 1.15f

/** The zoom of the scanner. It changes by itself while no code can be read, until the user sets it. */
@Stable
internal class QrScannerZoom(
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    var ratio by mutableFloatStateOf(1f)
        private set

    /** Without it the zoom follows the fingers. */
    var isAnimated by mutableStateOf(false)
        private set

    private var range by mutableStateOf(1f..1f)
    val isSupported: Boolean get() = range.endInclusive > range.start

    val label: String
        get() {
            val tenths = (ratio * 10).roundToInt()
            return if (tenths % 10 == 0) "${tenths / 10}x" else "${tenths / 10}.${tenths % 10}x"
        }
    val isZoomedIn: Boolean get() = (ratio * 10).roundToInt() > 10

    private var isAutomatic = true
    private var searchStep = 0
    private var changedAt = timeSource.markNow()
    private var unreadCode: UnreadCode? = null

    private class UnreadCode(
        val bounds: Rect,
        val since: TimeMark,
        val seenAt: TimeMark,
    )

    /** @param cameraRange what the camera can do. */
    fun start(cameraRange: ClosedFloatingPointRange<Float>) {
        range = 1f..cameraRange.endInclusive.coerceIn(1f, MAX_ZOOM)
        reset()
    }

    /** Back to the start, but what the user has set isn't changed automatically afterwards. */
    fun reset() {
        searchStep = 0
        change(1f, isAnimated = false)
    }

    fun pinch(factor: Float) {
        if (factor == 1f || !isSupported) return
        isAutomatic = false
        change(ratio * factor, isAnimated = false)
    }

    fun toggle() {
        isAutomatic = false
        change(if (isZoomedIn) 1f else 2f, isAnimated = true)
    }

    /** @param bounds the part of the image with the code, from 0 to 1. */
    fun onUnreadCode(bounds: Rect) {
        val now = timeSource.markNow()
        val previous = unreadCode?.takeIf { it.seenAt.elapsedNow() <= LONGEST_GAP }
        unreadCode = UnreadCode(bounds, since = previous?.since ?: now, seenAt = now)
    }

    fun onCodeRead() {
        unreadCode = null
        changedAt = timeSource.markNow()
    }

    /** Has to be called regularly, cameras don't tell that nothing is in sight. */
    fun update() {
        if (!isAutomatic || !isSupported) return
        val code = unreadCode?.takeIf { it.seenAt.elapsedNow() <= LONGEST_GAP }
        val closer = code?.let { zoomFor(it.bounds) }
        if (closer != null) {
            if (code.since.elapsedNow() < READING_TIME) return
            // Without a readable code there, the search starts again without zoom.
            searchStep = -1
            change(closer, isAnimated = true)
        } else if (code != null) {
            // It could leave the image, only the user can hold the phone in another way.
            changedAt = timeSource.markNow()
        } else if (changedAt.elapsedNow() >= SEARCH_INTERVAL) {
            searchStep = (searchStep + 1) % SEARCH_ZOOMS.size
            change(SEARCH_ZOOMS[searchStep], isAnimated = true)
        }
    }

    /** Null when the code is large enough, or would leave the image. */
    private fun zoomFor(bounds: Rect): Float? {
        val size = max(bounds.width, bounds.height)
        val farthestEdge = maxOf(abs(bounds.left - 0.5f), abs(bounds.right - 0.5f), abs(bounds.top - 0.5f), abs(bounds.bottom - 0.5f))
        val step = minOf(CODE_SIZE / size, FARTHEST_EDGE / farthestEdge, MAX_STEP)
        return min(ratio * step, min(range.endInclusive, MAX_AUTOMATIC_ZOOM)).takeIf { it >= ratio * MIN_STEP }
    }

    private fun change(
        value: Float,
        isAnimated: Boolean,
    ) {
        this.isAnimated = isAnimated
        ratio = value.coerceIn(range)
        changedAt = timeSource.markNow()
        unreadCode = null
    }
}
