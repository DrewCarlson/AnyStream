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
package anystream.service.stream.encoding

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Path
import kotlin.io.path.writeBytes
import kotlin.math.roundToInt

/** A white box that is shown from [start] to [end], in seconds. */
internal data class PictureCue(
    val start: Double,
    val end: Double,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    /** Changes the x position in between, without sending the picture again. */
    val move: Pair<Double, Int>? = null,
)

/** Writes the subtitles of a Blu-ray, which ffmpeg can only read. */
internal fun writePgs(
    file: Path,
    canvas: FrameSize,
    cues: List<PictureCue>,
) {
    val bytes = ByteArrayOutputStream()
    val output = DataOutputStream(bytes)
    var number = 0

    fun segment(
        time: Double,
        type: Int,
        write: DataOutputStream.() -> Unit = {},
    ) {
        val content = ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()
        output.writeBytes("PG")
        output.writeInt((time * 90_000).roundToInt())
        output.writeInt(0)
        output.writeByte(type)
        output.writeShort(content.size)
        output.write(content)
    }

    fun composition(
        time: Double,
        isEpochStart: Boolean,
        position: Pair<Int, Int>?,
    ) = segment(time, 0x16) {
        writeShort(canvas.width)
        writeShort(canvas.height)
        writeByte(0x10)
        writeShort(number++)
        writeByte(if (isEpochStart) 0x80 else 0)
        writeShort(0)
        writeByte(if (position == null) 0 else 1)
        position?.let { (x, y) ->
            writeInt(0)
            writeShort(x)
            writeShort(y)
        }
    }

    cues.forEach { cue ->
        fun window(time: Double) =
            segment(time, 0x17) {
                writeShort(0x0100)
                writeShort(0)
                writeShort(cue.y)
                writeShort(canvas.width)
                writeShort(cue.height)
            }
        composition(cue.start, isEpochStart = true, cue.x to cue.y)
        window(cue.start)
        segment(cue.start, 0x14) { write(byteArrayOf(0, 0, 1, 235.toByte(), 128.toByte(), 128.toByte(), 255.toByte())) }
        segment(cue.start, 0x15) {
            // Every line is a single run of the first color.
            val line = byteArrayOf(0, (0xC0 or (cue.width shr 8)).toByte(), cue.width.toByte(), 1, 0, 0)
            writeShort(0)
            writeShort(0x00C0)
            writeByte(0)
            writeShort(line.size * cue.height + 4)
            writeShort(cue.width)
            writeShort(cue.height)
            repeat(cue.height) { write(line) }
        }
        segment(cue.start, 0x80)
        cue.move?.let { (time, x) ->
            composition(time, isEpochStart = false, x to cue.y)
            window(time)
            segment(time, 0x80)
        }
        composition(cue.end, isEpochStart = false, null)
        window(cue.end)
        segment(cue.end, 0x80)
    }
    file.writeBytes(bytes.toByteArray())
}
