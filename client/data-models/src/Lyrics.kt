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
import kotlin.time.Duration

@Serializable
data class LyricsLine(
    /** Empty while nothing is sung. */
    val text: String,
    /** Null when it isn't known. */
    val start: Duration? = null,
)

/** The words of a track, without any line when there are none. */
@Serializable
data class Lyrics(
    /** Either all or none of them have a start, which they are sorted by. */
    val lines: List<LyricsLine> = emptyList(),
) {
    val isSynchronized: Boolean get() = lines.firstOrNull()?.start != null

    /** The index of the line at this [position], null before the first one and when the lines have no start. */
    fun findLine(position: Duration): Int? {
        if (!isSynchronized) return null
        // Upper bound keeps the last line when several share a timestamp.
        var low = 0
        var high = lines.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (lines[middle].start!! <= position) low = middle + 1 else high = middle
        }
        return (low - 1).takeIf { it >= 0 }
    }
}
