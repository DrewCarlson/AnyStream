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
package anystream.service.stream.music

import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.ProcessRegistry
import anystream.service.stream.markers.createMusic
import anystream.service.stream.markers.encodeAudio
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

@EnabledIf(FFmpegInstalled::class)
class AudioConverterTest :
    FunSpec({
        val dir = tempdir().toPath()
        val ffmpeg = FFMPEG_DIR!!.resolve("ffmpeg")
        val converter = AudioConverter(ffmpeg, ProcessRegistry(dir.resolve("processes")))
        val track = encodeAudio(ffmpeg, dir.resolve("track.flac"), listOf(createMusic(seed = 1, length = 10.0)), "-c:a flac")

        test("a track is converted to each format, also from a later position") {
            suspend fun convert(
                format: ConvertedAudio,
                startAt: Int = 0,
            ): ByteArray = ByteArrayOutputStream().also { converter.convert(track, format, 64_000, it, startAt.seconds) }.toByteArray()

            fun ByteArray.startsWith(text: String) = decodeToString(0, text.length) == text
            convert(ConvertedAudio.OPUS).startsWith("OggS") shouldBe true
            // Every frame of ADTS begins with this.
            convert(ConvertedAudio.AAC).take(2).map { it.toInt() and 0xF0 } shouldBe listOf(0xF0, 0xF0)
            val whole = convert(ConvertedAudio.MP3).size
            // 10 seconds with 8 KB each.
            abs(whole - 80_000) shouldBeLessThan 8_000
            abs(convert(ConvertedAudio.MP3, startAt = 5).size - whole / 2) shouldBeLessThan 4_000
        }

        test("it ends when nobody reads the output anymore") {
            val closed = object : OutputStream() {
                override fun write(byte: Int) = throw IOException("closed")
            }
            shouldThrow<IOException> { converter.convert(track, ConvertedAudio.MP3, 64_000, closed) }
        }
    })
