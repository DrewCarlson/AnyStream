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
package anystream.service.stream.downloads

import anystream.models.VideoQuality
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.ProcessRegistry
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.prepared.PreparedVersionEncoder
import anystream.service.stream.prepared.PreparedVersionException
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.io.path.writeText

@EnabledIf(FFmpegInstalled::class)
class DownloadRemuxerTest :
    FunSpec({
        val dir = tempdir().toPath()
        val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
        val ffmpeg = FFMPEG_DIR!!.resolve("ffmpeg")
        val registry = ProcessRegistry(dir.resolve("processes"))
        val remuxer = DownloadRemuxer(ffmpeg, probe, registry)

        fun run(vararg arguments: String) {
            val process = ProcessBuilder("$ffmpeg", "-y", "-nostdin", "-loglevel", "error", *arguments).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
        }

        test("the video is copied, and only sound that not every device plays is converted") {
            val file = dir.resolve("film.mkv")
            val inputs = arrayOf("-f", "lavfi", "-i", "testsrc2=s=640x360:r=24:d=6", "-f", "lavfi", "-i", "sine=d=6")
            val video = arrayOf("-map", "0:v", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p")
            val audio = "-map 1:a -map 1:a -c:a:0 ac3 -ac:a:0 6 -c:a:1 aac -metadata:s:a:1 language=eng".split(" ").toTypedArray()
            run(*inputs, *video, *audio, "$file")
            // Otherwise the encoder would be used instead.
            PreparedVersionEncoder(ffmpeg, probe, EncoderDetector(ffmpeg, isHardwareEnabled = false), registry)
                .plan(file, VideoQuality(1080, 8_000_000)) shouldBe null

            val target = dir.resolve("1.mp4")
            var progress = 0f
            remuxer.remux(file, target) { progress = it }

            val info = probe.probeFile(target).shouldNotBeNull()
            info.container shouldBe "mp4"
            info.runtime.inWholeSeconds shouldBeInRange 5L..6L
            info.video.shouldNotBeNull().run { listOf(codec, width, height) } shouldBe listOf("h264", 640, 360)
            info.audioTracks.map { it.codec to it.channels } shouldBe listOf("aac" to 2, "aac" to 1)
            info.audioTracks.last().language shouldBe "eng"
            (progress > 0.9f) shouldBe true
        }

        test("files without usable video are reported as such") {
            val file = dir.resolve("broken.mkv").apply { writeText("nothing") }
            shouldThrow<PreparedVersionException> { remuxer.remux(file, dir.resolve("2.mp4")) {} }
        }
    })
