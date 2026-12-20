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

import java.io.DataOutputStream
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.deleteIfExists
import kotlin.io.path.fileSize
import kotlin.io.path.inputStream
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.time.Duration

private const val BIF_VERSION = 0
private val BIF_SIGNATURE = byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A)
internal const val BIF_HEADER_WIDTH = 64
internal const val BIF_INDEX_WIDTH = 8
private const val BIF_INDEX_END = -1

/**
 * Write the images in [frames] to [target], replacing it only once everything is written.
 *
 * BIF Spec: https://developer.roku.com/docs/developer-program/media-playback/trick-mode/bif-file-creation.md
 *
 * @param interval between two frames, the first one is shown at zero.
 */
fun writeBifFile(
    target: Path,
    frames: List<Path>,
    interval: Duration,
) {
    val partial = target.resolveSibling("${target.name}.partial")
    try {
        DataOutputStream(partial.outputStream().buffered()).use { output ->
            output.write(BIF_SIGNATURE)
            output.writeIntLe(BIF_VERSION)
            output.writeIntLe(frames.size)
            output.writeIntLe(interval.inWholeMilliseconds.toInt())
            // The rest is reserved.
            output.write(ByteArray(BIF_HEADER_WIDTH - output.size()))

            var offset = BIF_HEADER_WIDTH + BIF_INDEX_WIDTH * (frames.size + 1)
            frames.forEachIndexed { index, frame ->
                output.writeIntLe(index)
                output.writeIntLe(offset)
                offset += frame.fileSize().toInt()
            }
            output.writeIntLe(BIF_INDEX_END)
            output.writeIntLe(offset)
            frames.forEach { frame -> frame.inputStream().use { it.copyTo(output) } }
        }
        partial.moveTo(target, REPLACE_EXISTING)
    } finally {
        partial.deleteIfExists()
    }
}

private fun DataOutputStream.writeIntLe(value: Int) = writeInt(Integer.reverseBytes(value))
