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
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.io.path.createFile

class RockchipPlatformTest :
    FunSpec({
        val dir = tempdir().toPath()
        val hd = VideoLimit(1280, 720, 60)
        val service = dir.resolve("mpp_service").createFile()
        val device = HardwareDevice(id = "rkmpp", name = "Rockchip", card = "rkmpp", address = "$service")
        val jellyfin = FFmpegBuild(
            version = "8.1-Jellyfin",
            filters = setOf("scale_rkrga", "overlay_rkrga", "tonemap_opencl", "bwdif_opencl"),
            filterHelp = JELLYFIN_FILTER_HELP,
        )
        val deviceArguments = listOf("-init_hw_device", "rkmpp=rk", "-filter_hw_device", "rk")
        val surfaces = deviceArguments + listOf("-hwaccel", "rkmpp", "-hwaccel_output_format", "drm_prime")
        val fromOpenCl = listOf("hwmap=derive_device=rkmpp:reverse=1", "format=drm_prime")

        fun toneMap(filter: String) = listOf("hwmap=derive_device=opencl", filter) + fromOpenCl + ToneMapper.REMOVE_HDR_METADATA

        fun scale(
            width: Int,
            height: Int,
            format: String,
        ) = "scale_rkrga=w=$width:h=$height:format=$format:force_original_aspect_ratio=disable"

        fun plan(
            job: VideoJob,
            build: FFmpegBuild = jellyfin,
        ): VideoPipeline {
            val detected = createDetected(VideoEncoder.ROCKCHIP).copy(
                device = device,
                toneMappedRanges = DynamicRange.entries.toSet() - DynamicRange.SDR,
            )
            return planPipeline(job, UsableDevice(detected, RockchipPlatform(), HardwareContext(device, build), ALL_STEPS))
        }

        fun VideoPipeline.filters() = videoFilters + encoderFilters

        test("a device is only there with the driver of MPP") {
            val runner = FFmpegRunner { error("Nothing has to be started") }
            RockchipPlatform(dir.resolve("missing")).findDevices(runner).shouldBeEmpty()
            RockchipPlatform(service).findDevices(runner) shouldBe listOf(device)
        }

        test("video is decoded, scaled and encoded without leaving the hardware") {
            plan(createJob(limit = hd)).run {
                inputArguments shouldBe surfaces
                filters() shouldBe listOf(scale(1280, 720, "nv12"))
                steps shouldBe setOf(DECODE, SCALE, ENCODE)
                encoderArguments shouldContainInOrder
                    listOf("-c:v", "h264_rkmpp", "-profile:v", "main", "-g", "9999", "-rc_mode", "VBR", "-b:v", "3000000")
            }
            plan(createJob()).filters().shouldBeEmpty()
        }

        test("10 bits are reduced for the encoder, which only has 8") {
            val pipeline = plan(createJob("hevc", bitDepth = 10, target = VideoTarget.HEVC))
            pipeline.filters() shouldBe listOf(scale(1920, 1080, "nv12"))
            pipeline.encoderArguments shouldContainInOrder listOf("-c:v", "hevc_rkmpp", "-profile:v", "main", "-tier", "main")
        }

        test("pictures are made smaller in two steps when one can't do it") {
            plan(createJob("hevc", 7680, 4320, limit = VideoLimit(640, 360, 60))).filters() shouldBe
                listOf(scale(1280, 720, "nv12"), scale(640, 360, "nv12"))
            val hdr = createJob("hevc", 7680, 4320, 10, DynamicRange.HDR10, limit = VideoLimit(640, 360, 60))
            plan(hdr).filters() shouldBe
                listOf(ToneMapper.KEEP_HDR10, scale(1280, 720, "nv15"), scale(640, 360, "p010")) + toneMap(OPENCL_HDR10)
        }

        test("OpenCL converts all kinds of HDR") {
            mapOf(
                DynamicRange.HDR10 to OPENCL_HDR10,
                DynamicRange.HLG to OPENCL_HLG,
                DynamicRange.DOLBY_VISION to OPENCL_DOLBY_VISION,
            ).forEach { (range, filter) ->
                plan(createJob("hevc", 3840, 2160, 10, range, limit = hd)).run {
                    inputArguments shouldBe surfaces
                    filters() shouldBe listOfNotNull(ToneMapper.createHardwareFilter(range), scale(1280, 720, "p010")) + toneMap(filter)
                    steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
                }
            }
        }

        test("the processor converts HDR without the patched filter") {
            val build = FFmpegBuild("8.1", filters = setOf("scale_rkrga", "tonemap_opencl"))
            val job = createJob("hevc", 3840, 2160, 10, DynamicRange.HDR10, limit = hd, directory = dir)
            plan(job, build).filters() shouldBe listOf("setparams=colorspace=bt2020nc", scale(1280, 720, "p010")) +
                listOf("scale_rkrga=format=p010", "hwdownload", "format=p010le") +
                ToneMapper.createFilters(DynamicRange.HDR10, dir) + "format=nv12"
            // Its colors can't be converted without the metadata.
            val unusual = createJob("hevc", 3840, 2160, 10, DynamicRange.DOLBY_VISION, limit = hd, directory = dir)
            plan(unusual, build).steps shouldBe setOf(ENCODE)
        }

        test("interlaced video is decoded by the processor, which knows the order of the fields") {
            plan(createJob(isInterlaced = true, limit = hd)).run {
                inputArguments shouldBe deviceArguments
                filters() shouldBe
                    listOf("format=nv12", "hwupload", "hwmap=derive_device=opencl", "bwdif_opencl=mode=send_frame:deint=interlaced") +
                    fromOpenCl + scale(1280, 720, "nv12")
                steps shouldBe setOf(DEINTERLACE, SCALE, ENCODE)
            }
        }

        test("subtitles are drawn by the scaler") {
            val subtitle = ImageSubtitle(2, FrameSize(1920, 1080))
            plan(createJob(subtitle = subtitle, limit = hd)).run {
                steps shouldBe setOf(DECODE, SCALE, OVERLAY, ENCODE)
                filters() shouldBe listOf(scale(1280, 720, "nv12"))
                overlay shouldBe
                    HardwareOverlay(listOf("format=bgra", "hwupload"), "overlay_rkrga=eof_action=pass:repeatlast=0:format=nv12")
            }
        }

        test("the tests read 10 bits in a format of the memory and leave interlaced video out") {
            val commands = mutableListOf<String>()
            val runner = FFmpegRunner {
                commands += it.joinToString(" ")
                FFmpegResult("lavfi.signalstats.YAVG=150\nlavfi.signalstats.UAVG=128\nlavfi.signalstats.VAVG=128\n")
            }
            val formats = listOf(DecoderFormat("h264"), DecoderFormat("h264", isInterlaced = true), DecoderFormat("hevc", bitDepth = 10))
            val detected = DetectedDevice(device, VideoEncoder.ROCKCHIP, steps = setOf(ENCODE))
            val result = DeviceTests(runner, jellyfin, RockchipPlatform())
                .testSteps(detected, formats.associateWith { Path.of("$it.mkv") })
            result.steps shouldBe ALL_STEPS
            result.decoders.filter { it.isInterlaced }.shouldBeEmpty()
            commands.single { "drm_prime -i hevc 10 bit.mkv" in it }.substringAfter("-vf ").substringBefore(",format=yuv420p") shouldBe
                "scale_rkrga=format=p010,hwdownload,format=p010le"
        }
    })
