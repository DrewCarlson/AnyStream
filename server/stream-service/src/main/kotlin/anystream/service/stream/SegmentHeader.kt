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
package anystream.service.stream

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import kotlin.io.path.moveTo

private val HEADER_BOXES = setOf("ftyp", "moov")

/** Move the header at the start of this mp4 segment to [header], if there is one. */
internal fun Path.splitHeader(header: Path) {
    val content = resolveSibling("content")
    FileChannel.open(this, READ).use { input ->
        val headerSize = input.findHeaderSize()
        if (headerSize == 0L) return
        input.copyTo(header, 0, headerSize)
        input.copyTo(content, headerSize, input.size())
    }
    content.moveTo(this, overwrite = true)
}

private fun FileChannel.findHeaderSize(): Long {
    var end = 0L
    while (true) {
        val box = ByteBuffer.allocate(8)
        if (read(box, end) < box.capacity()) return end
        val type = String(box.array(), 4, 4, Charsets.ISO_8859_1)
        if (type !in HEADER_BOXES) return end
        val size = box.getInt(0).toUInt().toLong()
        // The muxer leaves an empty box behind when it can't describe a track.
        if (size < box.capacity() || end + size > size()) throw IOException("Incomplete mp4 header")
        end += size
    }
}

private fun FileChannel.copyTo(
    file: Path,
    start: Long,
    end: Long,
) = FileChannel.open(file, CREATE, WRITE, TRUNCATE_EXISTING).use { output ->
    var position = start
    while (position < end) position += transferTo(position, end - position, output)
}
