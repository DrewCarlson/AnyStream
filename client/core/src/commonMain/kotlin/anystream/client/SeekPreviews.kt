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

import anystream.util.BifFileReader
import kotlinx.io.Buffer
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Used by files that don't contain one. */
private val DEFAULT_INTERVAL = 1.seconds

/** The pictures of a video for seeking, see [anystream.client.api.StreamApiClient.getPreviews]. */
class SeekPreviews internal constructor(
    private val frames: List<ByteArray>,
    private val interval: Duration,
) {
    /** The encoded picture that is shown at [position], the nearest one outside of the video. */
    fun frameAt(position: Duration): ByteArray? {
        val index = (position / interval).toInt().coerceIn(0, frames.lastIndex.coerceAtLeast(0))
        return frames.getOrNull(index)
    }

    /** The first picture from [start] on, because the one before it could show another scene. */
    fun sceneAt(start: Duration): ByteArray? = frameAt(interval * ceil(start / interval))

    companion object {
        /** Read a BIF file, throws an exception when [bytes] are something else. */
        internal fun parse(bytes: ByteArray): SeekPreviews =
            BifFileReader.open(Buffer().apply { write(bytes) }).use { file ->
                val interval = file.header.frameIntervalMs.takeIf { it > 0 }
                SeekPreviews(file.readFrames(), interval?.milliseconds ?: DEFAULT_INTERVAL)
            }
    }
}
