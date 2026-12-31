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
import anystream.models.HardwareStep.DECODE
import anystream.models.HardwareStep.DEINTERLACE
import anystream.models.HardwareStep.ENCODE
import anystream.models.HardwareStep.OVERLAY
import anystream.models.HardwareStep.SCALE
import anystream.models.HardwareStep.TONE_MAP
import anystream.models.VideoLimit
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.ToneMapper
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

class VideoPipelineTest :
    FunSpec({
        val dir = tempdir().toPath()
        val hd = VideoLimit(1280, 720, 60)

        fun plan(
            job: VideoJob,
            steps: Set<HardwareStep> = ALL_STEPS,
            detected: DetectedDevice = createDetected(VideoEncoder.VAAPI),
        ): VideoPipeline {
            val context = HardwareContext(detected.device, FFmpegBuild("8.0"))
            return planPipeline(job, UsableDevice(detected, FakePlatform(detected.encoder), context, steps))
        }

        fun VideoPipeline.filters() = videoFilters + encoderFilters

        test("pictures never leave the hardware when it can do everything") {
            val pipeline = plan(createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.HDR10, limit = hd))
            pipeline.inputArguments shouldBe listOf("-device", "VAAPI-id", "-decoder", "surfaces")
            pipeline.filters() shouldBe
                listOf(ToneMapper.KEEP_HDR10, "scale_hw=3840x2160:1280x720:10", "tonemap_hw") + ToneMapper.REMOVE_HDR_METADATA
            pipeline.steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)

            plan(createJob()).filters().shouldBeEmpty()
            plan(createJob(isInterlaced = true)).run {
                // Interlaced video wasn't detected.
                steps shouldBe setOf(DEINTERLACE, ENCODE)
                filters() shouldBe listOf("format=nv12", "hwupload", "deinterlace_hw")
            }
        }

        test("the bits are reduced for encoders with 8 bits and kept for HDR") {
            plan(createJob("hevc", bitDepth = 10)).filters() shouldBe listOf("scale_hw=1920x1080:1920x1080:8")
            val hdr = createJob("hevc", bitDepth = 10, range = DynamicRange.HDR10, target = VideoTarget.HEVC_HDR10, limit = hd)
            plan(hdr).filters() shouldBe
                listOf(ToneMapper.KEEP_HDR10, "scale_hw=1920x1080:1280x720:10")
        }

        test("software does what the hardware can't, after pictures were made smaller") {
            val hdr = createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.HDR10, limit = hd, directory = dir)
            val pipeline = plan(hdr, ALL_STEPS - TONE_MAP)
            pipeline.filters() shouldBe listOf("setparams=colorspace=bt2020nc", "scale_hw=3840x2160:1280x720:10", "hwdownload") +
                "format=p010le" + ToneMapper.createFilters(DynamicRange.HDR10, dir) + "format=nv12,hwupload"
            pipeline.steps shouldBe setOf(DECODE, SCALE, ENCODE)
        }

        test("pictures are moved to the hardware once when it can't decode") {
            plan(createJob("vc1", limit = hd)).run {
                inputArguments shouldBe listOf("-device", "VAAPI-id")
                filters() shouldBe listOf("format=nv12", "hwupload", "scale_hw=1920x1080:1280x720:8")
            }
            // Not when they would have to come back at once.
            plan(createJob("vc1", isInterlaced = true, limit = hd), setOf(DEINTERLACE, ENCODE)).filters() shouldBe
                listOf("bwdif=mode=send_frame:deint=interlaced", "scale=1280:720", "format=nv12,hwupload")
        }

        test("software filters can follow hardware decoding at any resolution") {
            plan(createJob("hevc", 3840, 2160, limit = hd), setOf(DECODE, ENCODE)).run {
                inputArguments shouldBe listOf("-device", "VAAPI-id", "-decoder", "copied")
                filters() shouldBe listOf("scale=1280:720", "format=nv12,hwupload")
            }
            plan(createJob("hevc", limit = hd), setOf(DECODE, ENCODE)).steps shouldBe setOf(DECODE, ENCODE)
            plan(createJob("h264", limit = hd), setOf(DECODE, ENCODE)).steps shouldBe setOf(DECODE, ENCODE)
        }

        test("rotated video is turned in the memory first") {
            plan(createJob(rotation = 90, limit = hd)).run {
                steps shouldBe setOf(DECODE, SCALE, ENCODE)
                videoFilters.last() shouldBe "scale_hw=1080x1920:720x1280:8"
            }
        }

        test("subtitles are drawn by the hardware unless bars have to be added") {
            val subtitle = ImageSubtitle(2, FrameSize(1920, 1080))
            plan(createJob(subtitle = subtitle, limit = hd)).run {
                overlay?.filter shouldBe "overlay_hw"
                steps shouldBe setOf(DECODE, SCALE, OVERLAY, ENCODE)
                encoderFilters.shouldBeEmpty()
            }
            plan(createJob(height = 800, subtitle = subtitle)).run {
                overlay shouldBe null
                encoderFilters shouldBe listOf("format=nv12,hwupload")
            }
        }

        test("Dolby Vision without a base layer is left to software") {
            val job = createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.DOLBY_VISION, limit = hd, directory = dir)
            plan(job).steps shouldBe setOf(ENCODE)
        }

        test("colors are read in the way of the software when it converts them, even if the hardware could") {
            val job = createJob(
                codec = "hevc",
                height = 800,
                bitDepth = 10,
                range = DynamicRange.DOLBY_VISION,
                limit = hd,
                subtitle = ImageSubtitle(2, FrameSize(1920, 1080)),
                directory = dir,
            )
            val detected = createDetected(VideoEncoder.VAAPI).copy(
                decoders = emptySet(),
                toneMappedRanges = setOf(DynamicRange.DOLBY_VISION),
            )
            plan(job, detected = detected).run {
                steps shouldBe setOf(ENCODE)
                videoFilters shouldBe planPipeline(job).videoFilters
            }
            plan(job.copy(subtitle = null), detected = detected).videoFilters.first() shouldBe ToneMapper.KEEP_HDR10
        }

        test("software does the same as ever") {
            val hdr = createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.HLG, limit = hd, directory = dir)
            planPipeline(hdr).run {
                encoder shouldBe VideoEncoder.SOFTWARE
                steps.shouldBeEmpty()
                inputArguments.shouldBeEmpty()
                filters() shouldBe listOf("setparams=colorspace=bt2020nc", "scale=1280:720") +
                    ToneMapper.createFilters(DynamicRange.HLG, dir) + "format=yuv420p"
                encoderArguments shouldBe VideoEncoder.SOFTWARE.arguments(4_000_000)
            }
            planPipeline(createJob("hevc", 1921, 1081, bitDepth = 10)).filters() shouldBe
                listOf("crop=trunc(iw/2)*2:trunc(ih/2)*2", "format=yuv420p")
        }

        test("the step that failed is recognized by what ffmpeg reports") {
            val pipeline = plan(createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.HDR10, limit = hd))
            mapOf(
                "[Parsed_tonemap_hw_2 @ 0x1] Failed" to setOf(TONE_MAP),
                "[Parsed_scale_hw_1 @ 0x1] Failed" to setOf(SCALE),
                "Failed setup for format cuda: hwaccel initialisation returned error.\nParsed_scale_hw_1" to setOf(DECODE),
                "$STALLED_PROBLEM 30s" to setOf(DECODE, SCALE, TONE_MAP, ENCODE),
                "$STALLED_START_PROBLEM 8s" to setOf(DECODE),
                "Nothing was written into output file" to setOf(TONE_MAP),
            ).forEach { (message, expected) -> withClue(message) { pipeline.findSuspects(message) shouldBe expected } }
            plan(createJob(limit = hd)).findSuspects("Unknown") shouldBe setOf(DECODE, SCALE)
            plan(createJob("vc1")).findSuspects("Unknown") shouldBe setOf(ENCODE)
            plan(createJob("vc1", limit = hd)).findSuspects("$STALLED_START_PROBLEM 8s") shouldBe setOf(SCALE, ENCODE)
        }
    })
