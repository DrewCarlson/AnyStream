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
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Answers like an ffmpeg with working hardware, except for commands that contain one of the [broken] words. */
private class FakeRunner(
    var version: String = "8.0",
    var broken: Set<String> = emptySet(),
    private val problem: String = "It is broken",
) : FFmpegRunner {
    val commands = CopyOnWriteArrayList<String>()
    var onRun: () -> Unit = {}

    /** How often something was tried with a video. */
    val testCount: Int get() = commands.count { "lavfi" in it }

    override suspend fun run(arguments: List<String>): FFmpegResult {
        val command = arguments.joinToString(" ")
        commands += command
        onRun()
        val graph = arguments.indexOf("-filter_complex")
        return when {
            graph != -1 && !arguments[graph + 2].startsWith("-") -> {
                FFmpegResult("", "Unable to choose an output format for '${arguments[graph + 2]}'")
            }

            command == "-version" -> {
                FFmpegResult("ffmpeg version $version Copyright (c) 2000-2025 the FFmpeg developers\n")
            }

            command == "-encoders" -> {
                val names = listOf("libx264", "libx265", "h264_vaapi", "hevc_vaapi", "h264_vulkan")
                FFmpegResult(names.joinToString("\n") { " V....D $it   an encoder (codec x)" })
            }

            command == "-filters" -> {
                FFmpegResult("Filters:\n .. scale_vaapi       V->V       Scale\n T.. old_filter  N->V  From an older version\n")
            }

            broken.any { it in command } -> {
                FFmpegResult("", problem)
            }

            "framecrc" in command -> {
                FFmpegResult("#tb 0: 1/24\n" + "0, 0, 0, 1, 100, 0x1\n".repeat(10))
            }

            else -> {
                // A brightness that is right in all tests.
                FFmpegResult("lavfi.signalstats.YAVG=150\nlavfi.signalstats.UAVG=128\nlavfi.signalstats.VAVG=128\n")
            }
        }
    }
}

class DetectionTest :
    FunSpec({
        val dir = tempdir().toPath()
        val card = Path.of("/dev/dri/renderD128")
        val platforms = listOf(
            FakePlatform(VideoEncoder.NVENC),
            FakePlatform(VideoEncoder.VAAPI),
            VulkanPlatform { listOf(RenderNode(card, maker = null)) },
        )

        fun detector(
            runner: FFmpegRunner,
            cache: String? = null,
            used: List<HardwarePlatform> = platforms,
        ) = EncoderDetector(runner, used, isHardwareEnabled = true, cacheFile = cache?.let(dir::resolve))

        test("everything that works is found") {
            val detector = detector(FakeRunner())
            // The others aren't part of this ffmpeg, or only another way to the same card.
            detector.findEncoders() shouldBe listOf(VideoEncoder.VAAPI, VideoEncoder.SOFTWARE)
            detector.findDevices().single().steps shouldBe setOf(HardwareStep.ENCODE)
            detector.detectCapabilities()
            detector.build?.hasFilter("scale_vaapi") shouldBe true
            detector.build?.hasFilter("old_filter") shouldBe true
            detector.findDevices().single().run {
                steps shouldBe ALL_STEPS
                decoders shouldContainExactlyInAnyOrder listOf(
                    DecoderFormat("h264"),
                    DecoderFormat("h264", bitDepth = 10),
                    DecoderFormat("h264", isInterlaced = true),
                    DecoderFormat("hevc"),
                    DecoderFormat("hevc", bitDepth = 10),
                )
                toneMappedRanges shouldBe DynamicRange.entries.toSet() - DynamicRange.SDR
                pixelRates.keys shouldBe setOf(VideoTarget.HEVC, VideoTarget.HEVC_HDR10)
                problems.keys.shouldBeEmpty()
            }
        }

        test("what doesn't work is left out with its reason") {
            val detector = detector(FakeRunner(broken = setOf("tonemap_hw", "hevc-10-bit", "hevc_vaapi")))
            detector.detectCapabilities()
            detector.findDevices().single().run {
                steps shouldBe ALL_STEPS - HardwareStep.TONE_MAP
                decoders shouldContainExactlyInAnyOrder listOf(
                    DecoderFormat("h264"),
                    DecoderFormat("h264", bitDepth = 10),
                    DecoderFormat("h264", isInterlaced = true),
                    DecoderFormat("hevc"),
                    // Without a file to test it with.
                    DecoderFormat("hevc", bitDepth = 10),
                )
                pixelRates.keys.shouldBeEmpty()
                problems shouldContainKey "HEVC"
                problems["Tone map HDR10 to SDR"] shouldBe "It is broken"
            }
        }

        test("a generic interface is used when nothing else works") {
            detector(FakeRunner(broken = setOf("h264_vaapi"))).findEncoders() shouldBe listOf(VideoEncoder.VULKAN, VideoEncoder.SOFTWARE)
        }

        test("results are kept until ffmpeg changes, and can be repeated") {
            val first = detector(FakeRunner(), "cache.json").apply { detectCapabilities() }.findDevices()

            val runner = FakeRunner()
            val second = detector(runner, "cache.json").apply { detectCapabilities() }
            second.findDevices() shouldBe first
            runner.testCount shouldBe 0
            second.detectAgain()
            (runner.testCount > 0) shouldBe true

            val updated = FakeRunner(version = "9.0")
            detector(updated, "cache.json").findDevices()
            (updated.testCount > 0) shouldBe true
        }

        test("old results without efficient encoder tests are refreshed") {
            val name = "h264-only.json"
            detector(FakeRunner(), name).detectCapabilities()
            val cache = dir.resolve(name)
            cache.writeText(cache.readText().replace("\"hasEfficientCodecs\":true", "\"hasEfficientCodecs\":false"))
            val runner = FakeRunner()
            detector(runner, name).detectCapabilities()
            runner.testCount shouldBeGreaterThan 0
        }

        test("other hardware is tested again, and always what doesn't tell when it changed") {
            suspend fun countTests(device: HardwareDevice): Int {
                val runner = FakeRunner()
                detector(runner, "devices.json", listOf(FakePlatform(VideoEncoder.VAAPI, device))).detectCapabilities()
                return runner.testCount
            }

            fun intel(model: String) = RenderNode(card, INTEL, model).toDevice("vaapi", "VAAPI").copy(driver = "iHD 25.1")
            countTests(intel("0xa780")) shouldBeGreaterThan 0
            countTests(intel("0xa780")) shouldBe 0
            countTests(intel("0x56a0")) shouldBeGreaterThan 0
            // Another Docker image can have or lack its driver.
            countTests(intel("0x56a0").copy(interfaces = setOf(OPENCL))) shouldBeGreaterThan 0
            countTests(intel("0x56a0").copy(interfaces = setOf(OPENCL))) shouldBe 0
            countTests(intel("0x56a0")) shouldBeGreaterThan 0
            repeat(2) { countTests(intel("0x56a0").copy(driver = null)) shouldBeGreaterThan 0 }
        }

        test("what took too long is tested again after the next start, as the computer can have been busy") {
            detector(FakeRunner(broken = setOf("tonemap_hw"), problem = "$TIMED_OUT_PROBLEM 15s"), "slow.json").detectCapabilities()
            val detector = detector(FakeRunner(), "slow.json").apply { detectCapabilities() }
            detector.findDevices().single().steps shouldBe ALL_STEPS
        }

        test("hardware that broke isn't used after the next start") {
            detector(FakeRunner(), "broken.json").detectCapabilities()
            val runner = FakeRunner(broken = setOf("h264_"))
            detector(runner, "broken.json").detectAgain()
            detector(runner, "broken.json").findEncoders() shouldBe listOf(VideoEncoder.SOFTWARE)
        }

        test("the old results are used while everything is tested again") {
            val runner = FakeRunner()
            val detector = detector(runner).apply { detectCapabilities() }
            val old = detector.findDevices()
            val used = CopyOnWriteArrayList<List<DetectedDevice>>()
            runner.onRun = { used.add(detector.detectedDevices) }
            detector.detectAgain()
            used.distinct() shouldBe listOf(old)
        }

        test("problems are reported in few lines") {
            "[av1 @ 0x8e6c64700] Failed\n[av1 @ 0x8e6c64711] Failed\n\nStopped".shorten() shouldBe listOf("[av1] Failed", "Stopped")
        }
    })
