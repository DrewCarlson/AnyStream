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
package anystream.models

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** A 16:9 box the video has to fit in, and the most bandwidth it may use in bits per second. */
@Serializable
data class VideoQuality(
    val height: Int,
    val bitrate: Int,
) {
    val width: Int get() = (height * 16 + 8) / 9

    /** Like "1080p". */
    val size: String get() = if (height >= 2160) "4K" else "${height}p"

    /** Like "1080p · 8 Mbps". */
    val label: String
        get() {
            return "$size · ${bitrateLabel(bitrate)}"
        }
}

/** Like "8 Mbps", for bits per second. */
fun bitrateLabel(bitrate: Int): String {
    val tenths = (bitrate / 100_000.0).roundToInt()
    return when {
        bitrate < 1_000_000 -> "${bitrate / 1000} kbps"
        tenths % 10 == 0 || tenths >= 100 -> "${(tenths / 10.0).roundToInt()} Mbps"
        else -> "${tenths / 10}.${tenths % 10} Mbps"
    }
}
