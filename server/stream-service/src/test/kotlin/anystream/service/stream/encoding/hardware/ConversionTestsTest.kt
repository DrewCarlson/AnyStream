/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.stream.encoding.hardware

import anystream.models.DynamicRange
import anystream.models.HardwareStep
import anystream.models.HardwareStep.OVERLAY
import anystream.models.HardwareStep.TONE_MAP
import anystream.models.VideoLimit
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.VideoEncoder
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlin.time.Duration.Companion.minutes

/** Answers for files with 48 pictures. Commands that contain [broken] fail. */
internal fun fakeRunner(
    broken: String? = null,
    luma: Double = 120.0,
) = FFmpegRunner { arguments ->
    val command = arguments.joinToString(" ")
    when {
        broken != null && broken in command -> {
            FFmpegResult("", "$broken failed")
        }

        "signalstats" in command -> {
            FFmpegResult("lavfi.signalstats.YAVG=$luma\nlavfi.signalstats.UAVG=128\nlavfi.signalstats.VAVG=127\n".repeat(48))
        }

        "framecrc" in command -> {
            FFmpegResult("#tb 0: 1/24\n" + "0, 0, 0, 1, 100, 0x1\n".repeat(2))
        }

        else -> {
            FFmpegResult("")
        }
    }
}

class ConversionTestsTest :
    FunSpec({
        val dir = tempdir().toPath()
        val expected = ConvertedVideo(pictures = 48, keyframes = 2, colors = listOf(130.0, 128.0, 128.0))
        val hd = VideoLimit(1280, 720, 60)
        val hdr = createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.HDR10, limit = hd, directory = dir)

        fun usable(steps: Set<HardwareStep> = ALL_STEPS): UsableDevice {
            val detected = createDetected(VideoEncoder.VAAPI)
            return UsableDevice(detected, FakePlatform(VideoEncoder.VAAPI), HardwareContext(detected.device, FFmpegBuild("8.0")), steps)
        }

        test("a conversion that works is done once") {
            val attempt = ConversionTests(fakeRunner(), dir, "subtitle").convert(hdr, usable(), expected).single()
            attempt.problem shouldBe null
            attempt.video shouldBe ConvertedVideo(48, 2, listOf(120.0, 128.0, 127.0))
            attempt.arguments shouldContainInOrder listOf("-device", "-decoder", "-i", "-vf", "-c:v", "-force_key_frames")
        }

        test("what fails is left out until it works") {
            val attempts = ConversionTests(fakeRunner(broken = "tonemap_hw"), dir, "subtitle").convert(hdr, usable(), expected)
            attempts.map { it.problem } shouldBe listOf("tonemap_hw failed", null)
            attempts.map { TONE_MAP in it.pipeline.steps } shouldBe listOf(true, false)
        }

        test("wrong pictures are a failure") {
            val tests = ConversionTests(fakeRunner(luma = 20.0), dir, "subtitle")
            tests.convert(hdr, usable(), expected).first().problem shouldStartWith "The colors are wrong"
            tests.convert(hdr, null, null).single().problem shouldBe null
            val longer = expected.copy(pictures = 96)
            ConversionTests(fakeRunner(), dir, "subtitle").convert(hdr, usable(), longer).first().problem shouldBe
                "48 frames instead of 96"
        }

        test("subtitles come from the second input") {
            val job = createJob(subtitle = ImageSubtitle(0, FrameSize(1920, 1080)))
            val attempt = ConversionTests(fakeRunner(), dir, "subtitle").convert(job, usable(), expected).single()
            attempt.pipeline.steps.contains(OVERLAY) shouldBe true
            attempt.arguments.joinToString(" ") shouldContain "-f lavfi -i subtitle -filter_complex [1:0]"
        }

        test("the sample for HDR is recognised as HDR10").config(enabled = FFMPEG_DIR != null) {
            val ffmpeg = FFMPEG_DIR!!.resolve("ffmpeg")
            val build = FFmpegBuild("8.0", encoders = setOf("libx265"))
            val samples = FFmpegProcessRunner(ffmpeg, 1.minutes).createSamples(build, dir)
            val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
            samples.mapValues { (_, file) -> probe.probeFile(file)?.video?.dynamicRange } shouldBe mapOf(
                DecoderFormat("hevc") to DynamicRange.SDR,
                DecoderFormat("hevc", bitDepth = 10) to DynamicRange.HDR10,
            )
        }

        test("administrators are told how to repair a device") {
            fun hint(problem: String) =
                DetectedDevice(createDevice(VideoEncoder.NVENC), VideoEncoder.NVENC, problems = mapOf("h264_nvenc" to problem)).findHint()
            hint("[h264_nvenc @ 0x1] Cannot load libnvidia-encode.so.1") shouldStartWith "The NVIDIA driver isn't available"
            hint("Something else") shouldBe null
            createDetected(VideoEncoder.NVENC).findHint() shouldBe null
        }
    })
