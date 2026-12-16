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
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import java.nio.file.Path

private const val NODE = "/dev/dri/renderD128"

class VulkanPlatformTest :
    FunSpec({
        val dir = tempdir().toPath()
        val hd = VideoLimit(1280, 720, 60)
        val platform = VulkanPlatform { listOf(RenderNode(Path.of(NODE), maker = AMD)) }
        val runner = FFmpegRunner { error("Nothing has to be started") }
        val allFilters = setOf("libplacebo", "scale_vulkan", "bwdif_vulkan", "overlay_vulkan")
        val jellyfin = FFmpegBuild(
            version = "8.1-Jellyfin",
            filters = allFilters,
            filterHelp = mapOf("overlay_vulkan" to "   repeatlast        <boolean>    ..FV.......\n"),
        )
        val deviceArguments = listOf("-init_hw_device", "drm=dr:$NODE", "-init_hw_device", "vulkan=vk@dr", "-filter_hw_device", "vk")
        val copied = deviceArguments + listOf("-hwaccel", "vulkan", "-hwaccel_device", "vk")
        val surfaces = copied + listOf("-hwaccel_output_format", "vulkan")
        val scaleToHd = listOf("libplacebo=w=1280:h=720:format=nv12", "format=vulkan")
        val toneMap = listOf(
            "libplacebo=format=nv12:colorspace=bt709:color_primaries=bt709:color_trc=bt709:range=tv:tonemapping=bt.2390:peak_detect=0",
            "format=vulkan",
        ) + ToneMapper.REMOVE_HDR_METADATA

        suspend fun plan(
            job: VideoJob,
            build: FFmpegBuild = jellyfin,
        ): VideoPipeline {
            val device = platform.findDevices(runner).single()
            val detected = createDetected(VideoEncoder.VULKAN)
            val usable = detected.copy(
                device = device,
                decoders = detected.decoders + DecoderFormat("h264", isInterlaced = true),
                toneMappedRanges = DynamicRange.entries.toSet() - DynamicRange.SDR,
            )
            return planPipeline(job, UsableDevice(usable, platform, HardwareContext(device, build), ALL_STEPS))
        }

        fun VideoPipeline.filters() = videoFilters + encoderFilters

        test("every graphics card is a device, others are tried by their number") {
            platform.findDevices(runner) shouldBe
                listOf(HardwareDevice("vulkan-renderD128", "AMD (Vulkan, renderD128)", card = NODE, address = NODE, maker = AMD))
            val tried = VulkanPlatform { emptyList() }
            val devices = tried.findDevices(runner)
            devices.map { it.id } shouldBe listOf("vulkan-0", "vulkan-1")
            devices.none { it.isFound } shouldBe true
            tried.deviceArguments(HardwareContext(devices[1], jellyfin), setOf(ENCODE)) shouldBe
                listOf("-init_hw_device", "vulkan=vk:1", "-filter_hw_device", "vk")
        }

        test("it is the last one before the processor") {
            HARDWARE_PLATFORMS.last().encoder shouldBe VideoEncoder.VULKAN
            HARDWARE_PLATFORMS.filter { it.isGeneric }.map { it.encoder } shouldBe listOf(VideoEncoder.VULKAN)
        }

        test("video is decoded, scaled and encoded without leaving the hardware") {
            plan(createJob(limit = hd)).run {
                inputArguments shouldBe surfaces
                filters() shouldBe scaleToHd
                steps shouldBe setOf(DECODE, SCALE, ENCODE)
                encoderArguments shouldContainInOrder listOf("-c:v", "h264_vulkan", "-profile:v", "main", "-bf", "0", "-b:v", "3000000")
                // Not every driver has the same modes.
                encoderArguments shouldNotContain "-rc_mode"
            }
            plan(createJob("hevc", bitDepth = 10)).filters() shouldBe listOf("libplacebo=w=1920:h=1080:format=nv12", "format=vulkan")
        }

        test("HDR10 stays as it is for HEVC") {
            val job = createJob("hevc", 3840, 2160, 10, DynamicRange.HDR10, target = VideoTarget.HEVC_HDR10)
            plan(job).run {
                filters() shouldBe listOf(ToneMapper.KEEP_HDR10)
                encoderArguments shouldContainInOrder listOf("-c:v", "hevc_vulkan", "-profile:v", "main10", "-tag:v", "hvc1", "-bf", "0")
            }
            plan(job.copy(limit = hd)).filters() shouldBe
                listOf(ToneMapper.KEEP_HDR10, "scale_vulkan=w=2560:h=1440", "scale_vulkan=w=1280:h=720")
        }

        test("all kinds of HDR are converted") {
            mapOf(
                DynamicRange.HDR10 to listOf(ToneMapper.KEEP_HDR10),
                DynamicRange.HLG to listOf("setparams=color_primaries=bt2020:color_trc=arib-std-b67:colorspace=bt2020nc"),
                DynamicRange.DOLBY_VISION to listOf(ToneMapper.KEEP_HDR10),
            ).forEach { (range, colors) ->
                plan(createJob("hevc", 3840, 2160, 10, range, limit = VideoLimit(1920, 1080, 60))).run {
                    inputArguments shouldBe surfaces
                    filters() shouldBe colors + "scale_vulkan=w=1920:h=1080" + toneMap
                    steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
                }
            }
        }

        test("interlaced video is deinterlaced first") {
            plan(createJob(isInterlaced = true, limit = hd)).run {
                inputArguments shouldBe surfaces
                filters() shouldBe listOf("bwdif_vulkan=mode=send_frame:deint=interlaced") + scaleToHd
                steps shouldBe setOf(DECODE, DEINTERLACE, SCALE, ENCODE)
            }
        }

        test("subtitles are drawn as RGB, only by the filter of Jellyfin") {
            val job = createJob(subtitle = ImageSubtitle(2, FrameSize(1920, 1080)), limit = hd)
            plan(job).run {
                steps shouldBe setOf(DECODE, SCALE, OVERLAY, ENCODE)
                videoFilters shouldBe scaleToHd + listOf("libplacebo=format=bgra:range=pc:apply_dolbyvision=0", "format=vulkan")
                encoderFilters.shouldBeEmpty()
                overlay?.subtitleFilters shouldBe listOf("format=bgra", "hwupload")
                overlay?.filter shouldBe
                    "overlay_vulkan=eof_action=pass:repeatlast=0,setparams=colorspace=bt709,scale_vulkan=format=nv12:out_range=tv"
            }
            plan(job, FFmpegBuild("8.1", filters = allFilters)).run {
                steps shouldBe setOf(DECODE, SCALE, ENCODE)
                videoFilters shouldBe scaleToHd + listOf("hwdownload", "format=nv12")
                encoderFilters shouldBe listOf("format=nv12,hwupload")
                overlay shouldBe null
            }
        }

        test("without libplacebo the processor changes colors and sizes") {
            val build = FFmpegBuild("8.1", filters = setOf("scale_vulkan"))
            plan(createJob("hevc", 3840, 2160, limit = hd), build).run {
                inputArguments shouldBe copied
                filters() shouldBe listOf("scale=1280:720", "format=nv12,hwupload")
            }
            val hdr = createJob("hevc", 3840, 2160, 10, DynamicRange.HDR10, limit = VideoLimit(1920, 1080, 60), directory = dir)
            plan(hdr, build).filters() shouldBe
                listOf("setparams=colorspace=bt2020nc", "scale_vulkan=w=1920:h=1080", "hwdownload", "format=p010le") +
                ToneMapper.createFilters(DynamicRange.HDR10, dir) + "format=nv12,hwupload"
        }
    })
