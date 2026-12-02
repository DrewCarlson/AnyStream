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
package anystream.client

import anystream.models.PlaybackSource
import anystream.models.VideoQuality
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val AUTOMATIC_QUALITY = "Automatic"
const val AUTOMATIC_QUALITY_DESCRIPTION = "Lowers the quality while your connection is slow. The server converts every video for it."

private val HEIGHTS = listOf(2160, 1440, 1080, 720, 480, 360)

/** The choice to let the player change the quality by itself. */
data class AutomaticQuality(
    val isOn: Boolean,
    /** The most the user allows on this device, null for no limit. */
    val ceiling: VideoQuality? = null,
    /** Of the picture that is shown, null until it is known. */
    val height: Int? = null,
) {
    /** What to show next to [AUTOMATIC_QUALITY]. */
    val detail: String
        get() = listOfNotNull(
            if (isOn && height != null) "Now ${VideoQuality(height, 0).size}" else "Follows your connection",
            ceiling?.let { "up to ${it.label}" },
        ).joinToString(", ")

    /** @param width of the picture, zero when there is none. */
    fun showing(
        width: Int,
        height: Int,
    ): AutomaticQuality = if (width > 0 && height > 0) copy(height = boxHeight(width, height)) else this
}

/** Null when the player can't choose. */
val PlaybackSource.automaticQuality: AutomaticQuality?
    get() = if (canAdaptQuality) AutomaticQuality(adaptsQuality, ceiling = quality) else null

/** The height of the 16:9 box around a picture, 720 for a film with 1280x536. */
private fun boxHeight(
    width: Int,
    height: Int,
): Int {
    val exact = max(min(width, height), (max(width, height) * 9 / 16.0).roundToInt())
    return HEIGHTS.minBy { abs(it - exact) }.takeIf { abs(it - exact) <= it * 0.05 } ?: exact
}
