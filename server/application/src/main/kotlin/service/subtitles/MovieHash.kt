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
package anystream.service.subtitles

import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.runInterruptible
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path

private const val PART_SIZE = 64 * 1024

/** Identifies a video at OpenSubtitles by its size, its start and its end. Null when it is too small or can't be read. */
internal suspend fun findMovieHash(file: Path): String? =
    runInterruptible(IO) {
        try {
            Files.newByteChannel(file).use { channel ->
                val size = channel.size()
                if (size < PART_SIZE) return@use null

                fun sumAt(position: Long): Long {
                    val buffer = ByteBuffer.allocate(PART_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                    channel.position(position)
                    while (buffer.hasRemaining()) if (channel.read(buffer) < 0) throw EOFException()
                    buffer.flip()
                    var sum = 0L
                    while (buffer.hasRemaining()) sum += buffer.getLong()
                    return sum
                }
                (size + sumAt(0) + sumAt(size - PART_SIZE)).toULong().toString(16).padStart(16, '0')
            }
        } catch (_: IOException) {
            null
        }
    }
