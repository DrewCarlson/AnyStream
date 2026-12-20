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

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val DEFAULT_INTERVAL_MS = 1_000

/**
 * The first image that is shown at [position] or later, otherwise the last one. An earlier one could show the scene before it.
 * Only this image is read. Null when [file] is incomplete or has no images.
 */
fun readBifFrame(
    file: Path,
    position: Duration,
): ByteArray? {
    Files.newByteChannel(file).use { channel ->
        val header = channel.readAt(0, BIF_HEADER_WIDTH) ?: return null
        val count = header.getInt(12)
        if (count < 1) return null
        val interval = header.getInt(16).takeIf { it > 0 } ?: DEFAULT_INTERVAL_MS
        val index = ceil(position / interval.milliseconds).toInt().coerceIn(0, count - 1)
        // The image ends where the next one starts.
        val entries = channel.readAt(BIF_HEADER_WIDTH + BIF_INDEX_WIDTH * index.toLong(), 2 * BIF_INDEX_WIDTH) ?: return null
        val start = entries.getInt(4)
        val end = entries.getInt(BIF_INDEX_WIDTH + 4)
        if (start < 0 || end <= start) return null
        return channel.readAt(start.toLong(), end - start)?.array()
    }
}

private fun SeekableByteChannel.readAt(
    offset: Long,
    length: Int,
): ByteBuffer? {
    if (offset + length > size()) return null
    val buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
    position(offset)
    while (buffer.hasRemaining()) if (read(buffer) < 0) return null
    return buffer
}
