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
package anystream.service.stream.preview

import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.encoding.hardware.FramePipeline
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.util.BifFileReader
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeStrictlyIncreasing
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

@EnabledIf(FFmpegInstalled::class)
class PreviewGeneratorTest :
    FunSpec({
        val dir = tempdir().toPath()
        val hardware = HardwareConversions(EncoderDetector(FFMPEG_DIR!!.resolve("ffmpeg"), isHardwareEnabled = false))
        val generator = PreviewGenerator(FFMPEG_DIR.resolve("ffmpeg"), MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }, hardware)
        val fast = "-c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 48"

        fun createVideo(
            name: String,
            source: String,
            options: String = fast,
        ): Path {
            val file = dir.resolve(name)
            val command = listOf("$FFMPEG_DIR/ffmpeg", "-y", "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i", source)
            val process = ProcessBuilder(command + options.split(" ") + "$file").redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            return file
        }

        suspend fun generate(file: Path): List<BufferedImage> {
            val target = dir.resolve("it's [100%], a: test/${file.name}").createDirectories().resolve("index.bif")
            generator.generate(file, target)
            target.parent.listDirectoryEntries() shouldBe listOf(target)
            return BifFileReader.open("$target").use { bif ->
                bif.header.frameIntervalMs shouldBe 10_000
                bif.readFrames().map { ImageIO.read(it.inputStream()) }
            }
        }

        fun BufferedImage.center() = Color(getRGB(width / 2, height / 2))

        test("there is a picture for every 10 seconds, in their order") {
            val images = generate(createVideo("steps.mkv", "color=gray:s=1280x720:r=24:d=125,geq=lum='16+floor(T/10)*16':cb=128:cr=128"))
            images shouldHaveSize 12
            images.forEach { it.width to it.height shouldBe (320 to 180) }
            images.map { it.center().green }.shouldBeStrictlyIncreasing()
        }

        test("colors are kept, also those of HDR video") {
            val sdr = "-color_primaries bt709 -color_trc bt709 -colorspace bt709 $fast"
            val hdr = "-c:v libx265 -preset ultrafast -x265-params log-level=none:keyint=48 -pix_fmt yuv420p10le"
            val source = "color=0x00c000:s=1280x720:r=24:d=25,scale=out_color_matrix=bt709"
            generate(createVideo("sdr.mkv", source, sdr)).first().center().run {
                withClue(this) { listOf(abs(red), abs(green - 0xc0), abs(blue)).max() shouldBeInRange 0..4 }
            }
            // 58% of the PQ signal are 203 nits, which are white. Without a conversion it would be grey.
            val white = "color=0x949494:s=1280x720:r=24:d=25,scale=out_color_matrix=bt2020," +
                "setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc"
            generate(createVideo("hdr.mkv", white, hdr)).first().center().run {
                withClue(this) { green shouldBeInRange 200..235 }
            }
        }

        test("pictures fit into a square and have the shape of the video") {
            mapOf(
                "720x576,setsar=64/45" to (320 to 180),
                "360x640" to (180 to 320),
                "1920x800" to (320 to 132),
            ).forEach { (size, expected) ->
                val file = createVideo("size-${size.take(7)}.mkv", "testsrc2=r=24:d=12:s=$size")
                generate(file).first().run { width to height } shouldBe expected
            }
        }

        test("files without usable pictures are reported as such") {
            shouldThrow<PreviewException> { generate(dir.resolve("broken.mkv").apply { writeText("nothing") }) }
            shouldThrow<PreviewException> { generate(createVideo("sound.mka", "sine=d=20", "-c:a aac")) }
            // The same picture for all of it.
            shouldThrow<PreviewException> {
                generate(createVideo("keyframe.mkv", "testsrc2=s=320x180:r=10:d=120", "-c:v libx264 -g 9999 -sc_threshold 0"))
            }
            dir.resolve("it's [100%], a: test/keyframe.mkv").listDirectoryEntries() shouldHaveSize 0
        }

        test("software takes over when the hardware hangs") {
            // Reads so slowly that it doesn't get to the end.
            val hanging = mockk<HardwareConversions> {
                coEvery { planFrames(any(), any()) } returns FramePipeline(listOf("-readrate", "0.01"))
            }
            val fallback = PreviewGenerator(FFMPEG_DIR.resolve("ffmpeg"), MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }, hanging)
            fallback.hardwareTimeout = 1.seconds
            val target = dir.resolve("hanging").createDirectories().resolve("index.bif")
            fallback.generate(createVideo("hanging.mkv", "testsrc2=s=320x180:r=24:d=65"), target)
            BifFileReader.open("$target").use { it.readFrames().size } shouldBe 6
        }

        test("a missing ffmpeg is no problem of the file") {
            val missing = PreviewGenerator(dir.resolve("ffmpeg"), MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }, hardware)
            missing.isAvailable() shouldBe false
            generator.isAvailable() shouldBe true
        }

        test("a missing ffprobe is no problem of the file") {
            val alone = dir
                .resolve("alone")
                .createDirectories()
                .resolve("ffmpeg")
                .createSymbolicLinkPointingTo(FFMPEG_DIR.resolve("ffmpeg"))
            val incomplete = PreviewGenerator(alone, MediaFileProbe { FFprobe.atPath(alone.parent) }, hardware)
            incomplete.isAvailable() shouldBe false
            shouldThrow<IOException> {
                incomplete.generate(
                    createVideo("unprobed.mkv", "testsrc2=d=12"),
                    alone.resolveSibling("index.bif"),
                )
            }
        }

        test("an ffmpeg that is ended from outside is no problem of the file") {
            val file = createVideo("ended.mkv", "testsrc2=s=1920x1080:r=24:d=60", "-c:v mpeg4 -g 1 -q:v 2")
            listOf("INT", "TERM", "KILL").forEach { signal ->
                val target = dir.resolve("ended-$signal").createDirectories().resolve("index.bif")
                val result = async(Dispatchers.IO) { runCatching { generator.generate(file, target) } }
                eventually(20.seconds) { target.resolveSibling("index.bif.frames/000001.jpg").exists() shouldBe true }
                val pid = ProcessHandle
                    .current()
                    .children()
                    .toList()
                    .single { "$target" in it.info().commandLine().orElse("") }
                    .pid()
                ProcessBuilder("kill", "-$signal", "$pid").start().waitFor() shouldBe 0
                withClue(signal) { result.await().exceptionOrNull().shouldBeInstanceOf<PreviewInterruptedException>() }
            }
        }

        test("ffmpeg ends with the caller") {
            // Too much for the time of this test.
            val file = createVideo("long.mkv", "testsrc2=s=1920x1080:r=24:d=60", "-c:v mpeg4 -g 1 -q:v 2")
            val target = dir.resolve("cancelled").createDirectories().resolve("index.bif")

            fun processes() = ProcessHandle.current().descendants().toList()
            val job = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { generator.generate(file, target) }
            eventually(20.seconds) { target.resolveSibling("index.bif.frames/000001.jpg").exists() shouldBe true }
            processes().size shouldBeGreaterThan 0
            job.cancelAndJoin()
            eventually(5.seconds) { processes() shouldHaveSize 0 }
            target.parent.listDirectoryEntries() shouldHaveSize 0
        }
    })
