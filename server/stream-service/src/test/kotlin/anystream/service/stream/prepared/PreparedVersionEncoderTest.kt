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
package anystream.service.stream.prepared

import anystream.models.VideoQuality
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.ProcessRegistry
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.service.stream.encoding.hardware.createDetected
import anystream.service.stream.encoding.hardware.fakeDetector
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeMonotonicallyIncreasing
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@EnabledIf(FFmpegInstalled::class)
class PreparedVersionEncoderTest :
    FunSpec({
        val dir = tempdir().toPath()
        val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
        val ffmpeg = FFMPEG_DIR!!.resolve("ffmpeg")
        val registry = dir.resolve("processes")
        val hardware = HardwareConversions(EncoderDetector(ffmpeg, isHardwareEnabled = false))
        val encoder = PreparedVersionEncoder(ffmpeg, probe, hardware, ProcessRegistry(registry))
        val hd = VideoQuality(720, 3_000_000)

        fun run(vararg arguments: String) {
            val process = ProcessBuilder("$ffmpeg", "-y", "-nostdin", "-loglevel", "error", *arguments).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
        }

        fun createVideo(
            name: String,
            options: String,
            size: String = "1920x800",
        ): Path {
            val file = dir.resolve(name)
            val inputs = arrayOf("-f", "lavfi", "-i", "testsrc2=s=$size:r=24:d=12", "-f", "lavfi", "-i", "sine=d=12", "-map", "0:v")
            run(*inputs, *options.split(" ").toTypedArray(), "$file")
            return file
        }

        val x265 = "-c:v libx265 -preset ultrafast -x265-params log-level=none -pix_fmt yuv420p10le"
        val x264 = "-c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 48"

        fun target(name: String) = dir.resolve("it's [100%], a: $name").createDirectories().resolve("1.mp4")

        test("the video fits the quality and all audio tracks are kept in stereo") {
            val file = createVideo("film.mkv", "$x265 -map 1:a -map 1:a -c:a ac3 -ac:a:1 6 -metadata:s:a:1 language=eng")
            val conversion = encoder.plan(file, hd).shouldNotBeNull()
            val progress = CopyOnWriteArrayList<Float>()
            val target = target("film")
            encoder.convert(conversion, target, MutableStateFlow(false)) { progress += it }

            val info = probe.probeFile(target).shouldNotBeNull()
            info.container shouldBe "mp4"
            info.runtime.inWholeSeconds shouldBeInRange 11L..13L
            info.video.shouldNotBeNull().run { listOf(codec, width, height, bitDepth) } shouldBe listOf("h264", 1280, 532, 8)
            info.audioTracks.map { it.codec to it.channels } shouldBe listOf("aac" to 2, "aac" to 2)
            info.audioTracks.last().language shouldBe "eng"
            probe.findKeyframes(target, info, 5.seconds).shouldNotBeNull() shouldHaveSize 3
            (target.fileSize() <= conversion.maxBytes) shouldBe true
            progress.shouldBeMonotonicallyIncreasing()
            progress.last() shouldBeGreaterThan 0.9f
            // Forgotten when the process ends.
            eventually(5.seconds) { registry.listDirectoryEntries() shouldHaveSize 0 }
        }

        test("what every player can play in this quality isn't converted") {
            val file = createVideo("simple.mkv", "$x264 -map 1:a -c:a ac3", size = "640x360")
            encoder.plan(file, VideoQuality(1080, 8_000_000)) shouldBe null
            encoder.plan(file, VideoQuality(360, 100_000)).shouldNotBeNull()
        }

        test("files without usable video are reported as such") {
            shouldThrow<PreparedVersionException> { encoder.plan(dir.resolve("broken.mkv").apply { writeText("nothing") }, hd) }
        }

        test("software takes over even if the failures of the hardware are forgotten") {
            val clock = object : Clock {
                var time = Instant.fromEpochSeconds(0)

                override fun now(): Instant = time.also { time += 2.hours }
            }
            // ffmpeg rejects the arguments of this device.
            val broken = HardwareConversions(fakeDetector(createDetected(VideoEncoder.VAAPI)), clock)
            val fallback = PreparedVersionEncoder(ffmpeg, probe, broken, ProcessRegistry(registry))
            val conversion = fallback.plan(createVideo("fallback.mkv", "$x264 -an"), hd).shouldNotBeNull()
            val target = target("fallback")
            fallback.convert(conversion, target, MutableStateFlow(false)) {}
            probe.probeFile(target)?.video?.height shouldBe 532
        }

        test("a paused conversion makes no progress, and a cancelled one leaves no process behind") {
            val file = dir.resolve("long.mkv")
            run("-stream_loop", "200", "-i", "${createVideo("short.mkv", "$x264 -an")}", "-c", "copy", "$file")
            val conversion = encoder.plan(file, hd).shouldNotBeNull()
            val isPaused = MutableStateFlow(false)
            val progress = CopyOnWriteArrayList<Float>()
            coroutineScope {
                val job = launch(Dispatchers.IO) { encoder.convert(conversion, target("long"), isPaused) { progress += it } }
                eventually(20.seconds) { progress.size shouldBeGreaterThan 0 }
                isPaused.value = true
                delay(2.seconds)
                val count = progress.size
                delay(2.seconds)
                progress.size shouldBe count
                isPaused.value = false
                eventually(20.seconds) { progress.size shouldBeGreaterThan count }
                isPaused.value = true
                delay(1.seconds)
                job.cancelAndJoin()
            }
            eventually(5.seconds) { registry.listDirectoryEntries() shouldHaveSize 0 }
        }
    })
