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

private const val VPP_HELP = "   rate              <int>        ..FV.......\n   tonemap           <int>        ..FV.......\n"

internal val JELLYFIN_FILTER_HELP = mapOf(
    OPENCL_TONE_MAP to "     bt2390          7            ..FV.......\n   apply_dovi        <boolean>    ..FV.......\n",
)

/** What the ffmpeg of Jellyfin has, of which the original one lacks the options. */
internal val JELLYFIN_BUILD = FFmpegBuild(
    version = "8.1.3-Jellyfin",
    filters = setOf("scale_vaapi", "deinterlace_vaapi", "procamp_vaapi", "tonemap_vaapi", "overlay_vaapi") +
        setOf("vpp_qsv", "overlay_qsv", "tonemap_opencl"),
    filterHelp = JELLYFIN_FILTER_HELP + ("vpp_qsv" to VPP_HELP + "   passthrough       <boolean>    ..FV.......\n"),
)
internal val ORIGINAL_BUILD = JELLYFIN_BUILD.copy(filterHelp = mapOf("vpp_qsv" to VPP_HELP))

private const val OPENCL_COLORS = "tonemap_opencl=format=nv12:p=bt709:t=bt709:m=bt709:r=tv"
internal const val OPENCL_DOLBY_VISION = "$OPENCL_COLORS:tonemap=bt2390:peak=100"
internal const val OPENCL_HDR10 = "$OPENCL_DOLBY_VISION:apply_dovi=0"

/** Another curve, as the filter makes HLG too dark. */
internal const val OPENCL_HLG = "$OPENCL_COLORS:tonemap=reinhard:param=0.714:peak=29.1:tonemap_mode=max:apply_dovi=0"

internal fun HardwarePlatform.plan(
    job: VideoJob,
    device: HardwareDevice,
    build: FFmpegBuild = JELLYFIN_BUILD,
    steps: Set<HardwareStep> = ALL_STEPS,
    isLowPower: Boolean = false,
): VideoPipeline {
    val detected = DetectedDevice(
        device = device,
        encoder = encoder,
        steps = ALL_STEPS,
        decoders = decodedCodecs
            .flatMap { listOf(DecoderFormat(it), DecoderFormat(it, bitDepth = 10), DecoderFormat(it, isInterlaced = true)) }
            .toSet(),
        toneMappedRanges = DynamicRange.entries.toSet(),
    )
    return planPipeline(job, UsableDevice(detected, this, HardwareContext(device, build, isLowPower), steps))
}

/** Answers like an ffmpeg on a computer with these [outputs], by a part of the command. Everything else fails. */
internal class DeviceRunner(
    private val outputs: Map<String, String>,
) : FFmpegRunner {
    override suspend fun run(arguments: List<String>): FFmpegResult {
        val command = arguments.joinToString(" ")
        val output = outputs.entries.find { it.key in command }?.value ?: return FFmpegResult("", "Failed")
        return FFmpegResult(output)
    }
}

class VaapiPlatformTest :
    FunSpec({
        val dir = tempdir().toPath()
        val hd = VideoLimit(1280, 720, 60)
        val platform = VaapiPlatform { emptyList() }
        val open = listOf("-init_hw_device", "vaapi=va:/dev/dri/renderD128", "-filter_hw_device", "va")
        val decoder = listOf("-hwaccel", "vaapi", "-hwaccel_device", "va", "-hwaccel_output_format", "vaapi")
        val intel = RenderNode(Path.of("/dev/dri/renderD128"), INTEL).toDevice("vaapi", "VAAPI")
        val amd = RenderNode(Path.of("/dev/dri/renderD128"), AMD).toDevice("vaapi", "VAAPI")
        val film = createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.HDR10, limit = hd, directory = dir)

        fun VideoPipeline.filters() = videoFilters + encoderFilters

        test("cards are found with their driver") {
            val nodes = listOf(
                RenderNode(Path.of("/dev/dri/renderD128"), INTEL),
                RenderNode(Path.of("/dev/dri/renderD129"), AMD),
                RenderNode(Path.of("/dev/dri/renderD130"), null),
            )
            val runner = DeviceRunner(
                mapOf(
                    "renderD128 -init_hw_device opencl=ocl@va" to "",
                    "renderD128 -f" to "[AVHWDeviceContext @ 0x1] VAAPI driver: Intel iHD driver - 24.1.0 (a1b2).\nOther\n",
                    "renderD129 -f" to "[AVHWDeviceContext @ 0x1] VAAPI driver: Mesa Gallium driver 25.0.1 for AMD Radeon.\n",
                ),
            )
            val devices = VaapiPlatform { nodes }.findDevices(runner)
            devices.map { it.id } shouldBe listOf("vaapi-renderD128", "vaapi-renderD129", "vaapi-renderD130")
            devices.map { it.driver } shouldBe
                listOf("Intel iHD driver - 24.1.0 (a1b2)", "Mesa Gallium driver 25.0.1 for AMD Radeon", null)
            devices.map { it.interfaces } shouldBe listOf(setOf(OPENCL), emptySet(), emptySet())
            devices.map { it.maker } shouldBe listOf(INTEL, AMD, null)
        }

        test("video is decoded, scaled and encoded without leaving the card") {
            platform.plan(createJob(limit = hd), amd).run {
                inputArguments shouldBe open + decoder
                filters() shouldBe listOf("scale_vaapi=w=1280:h=720:format=nv12")
                encoderArguments shouldBe VideoEncoder.VAAPI.arguments(4_000_000)
                encoderArguments shouldContainInOrder listOf("-bf", "0")
            }
            platform.plan(createJob("vp9", bitDepth = 10), intel).filters() shouldBe
                listOf("scale_vaapi=w=1920:h=1080:format=nv12")
            platform.plan(createJob("mpeg2video", 720, 576, isInterlaced = true), intel).filters() shouldBe
                listOf("deinterlace_vaapi=rate=frame:auto=1")
        }

        test("HDR is converted with OpenCL where that shares pictures with the card") {
            val device = intel.copy(interfaces = setOf(OPENCL))

            mapOf(
                DynamicRange.HDR10 to OPENCL_HDR10,
                DynamicRange.HLG to OPENCL_HLG,
                DynamicRange.DOLBY_VISION to OPENCL_DOLBY_VISION,
            ).forEach { (range, toneMap) ->
                platform.plan(createJob("hevc", bitDepth = 10, range = range), device).run {
                    inputArguments shouldBe open + decoder
                    filters() shouldBe listOfNotNull(
                        ToneMapper.createHardwareFilter(range),
                        "hwmap=derive_device=opencl:mode=read",
                        toneMap,
                        "hwmap=derive_device=vaapi:mode=write:reverse=1",
                        "format=vaapi",
                    ) + ToneMapper.REMOVE_HDR_METADATA
                }
            }
        }

        test("the video processor of Intel only converts HDR10") {
            val pipeline = platform.plan(film, intel)
            pipeline.filters() shouldBe listOf(
                ToneMapper.KEEP_HDR10,
                "scale_vaapi=w=1280:h=720:format=p010le",
                "procamp_vaapi=b=16",
                "tonemap_vaapi=format=nv12:p=bt709:t=bt709:m=bt709",
            ) + ToneMapper.REMOVE_HDR_METADATA
            pipeline.steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
            pipeline.findSuspects("[Parsed_tonemap_vaapi_3 @ 0x1] No mastering display data from input") shouldBe setOf(TONE_MAP)

            val hlg = createJob("hevc", bitDepth = 10, range = DynamicRange.HLG, directory = dir)
            platform.plan(hlg.copy(limit = hd), intel).run {
                steps shouldBe setOf(DECODE, SCALE, ENCODE)
                filters() shouldContainInOrder ToneMapper.createFilters(DynamicRange.HLG, dir) + "format=nv12,hwupload"
            }
            val dolbyVision = createJob("hevc", bitDepth = 10, range = DynamicRange.DOLBY_VISION, directory = dir)
            platform.plan(dolbyVision, intel).run {
                steps shouldBe setOf(ENCODE)
                filters() shouldContainInOrder ToneMapper.createFilters(DynamicRange.DOLBY_VISION, dir) + "format=nv12,hwupload"
            }
            platform.plan(film, amd).filters() shouldBe
                listOf("setparams=colorspace=bt2020nc", "scale_vaapi=w=1280:h=720:format=p010le", "hwdownload", "format=p010le") +
                ToneMapper.createFilters(DynamicRange.HDR10, dir) + "format=nv12,hwupload"
        }

        test("the original ffmpeg doesn't convert HDR with OpenCL") {
            val device = amd.copy(interfaces = setOf(OPENCL))
            platform.plan(film, device, ORIGINAL_BUILD).steps shouldBe setOf(DECODE, SCALE, ENCODE)
        }

        test("HDR10 is kept") {
            val job = createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.HDR10, target = VideoTarget.HEVC_HDR10, limit = hd)
            platform.plan(job, intel).run {
                filters() shouldBe listOf(ToneMapper.KEEP_HDR10, "scale_vaapi=w=1280:h=720:format=p010le")
                encoderArguments shouldContainInOrder listOf("-c:v", "hevc_vaapi", "-profile:v", "main10")
            }
        }

        test("subtitles get their colors multiplied with the opacity") {
            platform.plan(createJob(subtitle = ImageSubtitle(2, FrameSize(1920, 1080))), intel).run {
                steps shouldBe setOf(DECODE, OVERLAY, ENCODE)
                filters().shouldBeEmpty()
                overlay shouldBe HardwareOverlay(
                    listOf("format=gbrap", "premultiply=inplace=1", "format=bgra", "hwupload"),
                    "overlay_vaapi=repeatlast=0",
                )
            }
        }

        test("hardware decodes both H.264 and HEVC when scaling runs on the CPU") {
            val build = FFmpegBuild("8.0")
            platform.plan(createJob("hevc", 3840, 2160, limit = hd), amd, build).run {
                inputArguments shouldBe open + listOf("-hwaccel", "vaapi", "-hwaccel_device", "va")
                filters() shouldBe listOf("scale=1280:720", "format=nv12,hwupload")
            }
            platform.plan(createJob(limit = hd), amd, build).run {
                inputArguments shouldBe open + listOf("-hwaccel", "vaapi", "-hwaccel_device", "va")
                filters() shouldBe listOf("scale=1280:720", "format=nv12,hwupload")
            }
        }

        test("only Intel has a low power mode") {
            platform.plan(createJob(), intel, isLowPower = true).encoderArguments shouldContainInOrder listOf("-low_power", "1")
            platform.plan(createJob(), amd, isLowPower = true).encoderArguments shouldNotContain "-low_power"
            platform.plan(createJob(), intel).encoderArguments shouldNotContain "-low_power"
        }
    })
