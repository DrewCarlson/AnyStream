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
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.Path

private const val NODE = "/dev/dri/renderD128"
private const val DRIVER = "Mesa Gallium driver 25.2.1 for AMD Radeon RX 7600 (radeonsi, navi33, ACO, DRM 3.61)"
private const val MODIFIERS = "VK_EXT_image_drm_format_modifier"
private val FILTERS = setOf("scale_vaapi", "deinterlace_vaapi", "libplacebo", "overlay_vulkan", "scale_vulkan")
private val JELLYFIN = FFmpegBuild(
    version = "8.1.3-Jellyfin",
    filters = FILTERS,
    filterHelp = mapOf("overlay_vulkan" to "  repeatlast        <boolean>    ..FV....... repeat overlay of the last overlay frame"),
)
private val STOCK = FFmpegBuild(
    version = "8.0",
    filters = FILTERS,
    filterHelp = mapOf("overlay_vulkan" to "  x                 <int>        ..FV....... Set horizontal offset"),
)

private val VAAPI_ONLY = listOf("-init_hw_device", "vaapi=va:$NODE", "-filter_hw_device", "va")
private val WITH_VULKAN = listOf("-init_hw_device", "drm=dr:$NODE", "-init_hw_device", "vaapi=va@dr", "-init_hw_device", "vulkan=vk@dr")
private val SURFACES = listOf("-hwaccel", "vaapi", "-hwaccel_device", "va", "-hwaccel_output_format", "vaapi")
private val SHARED = listOf("hwmap=derive_device=drm", "format=drm_prime")
private val TONE_MAPPED = listOf(
    "libplacebo=upscaler=none:downscaler=none:format=bgra:tonemapping=bt.2390:peak_detect=0:" +
        "color_primaries=bt709:color_trc=bt709:colorspace=bt709:range=pc",
    "format=vulkan",
    "hwmap=derive_device=vaapi",
    "format=vaapi",
    "scale_vaapi=format=nv12:out_color_matrix=bt709:out_range=tv",
)

class AmdVaapiPlatformTest :
    FunSpec({
        val hd = VideoLimit(1280, 720, 60)
        val card = RenderNode(Path.of(NODE), AMD)
        val platform = AmdVaapiPlatform(VaapiPlatform { emptyList() }, findNodes = { listOf(card) })
        val device = card.toDevice("vaapi", "VAAPI").copy(driver = "$DRIVER, $MODIFIERS")

        fun plan(
            job: VideoJob,
            build: FFmpegBuild = JELLYFIN,
            steps: Set<HardwareStep> = ALL_STEPS,
            driver: String? = device.driver,
        ): VideoPipeline {
            val used = device.copy(driver = driver)
            val detected = createDetected(VideoEncoder.VAAPI).copy(
                device = used,
                decoders = setOf(
                    DecoderFormat("h264"),
                    DecoderFormat("h264", isInterlaced = true),
                    DecoderFormat("hevc"),
                    DecoderFormat("hevc", bitDepth = 10),
                ),
                toneMappedRanges = DynamicRange.entries.toSet() - DynamicRange.SDR,
            )
            return planPipeline(job, UsableDevice(detected, platform, HardwareContext(used, build), steps))
        }

        fun VideoPipeline.filters() = videoFilters + encoderFilters

        test("SDR only needs VAAPI") {
            plan(createJob("hevc", bitDepth = 10, limit = hd)).run {
                inputArguments shouldBe VAAPI_ONLY + SURFACES
                filters() shouldBe listOf("scale_vaapi=w=1280:h=720:format=nv12")
            }
            plan(createJob()).filters().shouldBeEmpty()
            plan(createJob(isInterlaced = true)).run {
                steps shouldBe setOf(DECODE, DEINTERLACE, ENCODE)
                filters() shouldBe listOf("deinterlace_vaapi=mode=motion_adaptive:rate=frame:auto=1")
            }
            plan(createJob("vc1", limit = hd)).run {
                inputArguments shouldBe VAAPI_ONLY
                filters() shouldBe listOf("format=nv12", "hwupload=derive_device=vaapi", "scale_vaapi=w=1280:h=720:format=nv12")
            }
        }

        test("HDR is converted on Vulkan without a copy") {
            mapOf(
                DynamicRange.HDR10 to listOf(ToneMapper.KEEP_HDR10),
                DynamicRange.HLG to listOf("setparams=color_primaries=bt2020:color_trc=arib-std-b67:colorspace=bt2020nc"),
                DynamicRange.DOLBY_VISION to listOf(ToneMapper.KEEP_HDR10),
            ).forEach { (range, colors) ->
                withClue(range) {
                    plan(createJob("hevc", 3840, 2160, bitDepth = 10, range = range, limit = hd)).run {
                        inputArguments shouldBe WITH_VULKAN + listOf("-filter_hw_device", "vk") + SURFACES
                        filters() shouldBe colors + "scale_vaapi=w=1280:h=720:format=p010le" + SHARED + TONE_MAPPED +
                            ToneMapper.REMOVE_HDR_METADATA
                        steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
                    }
                }
            }
        }

        test("cards that can't share pictures with libplacebo copy them") {
            val job = createJob("hevc", bitDepth = 10, range = DynamicRange.HDR10)
            val copied = SHARED + listOf("hwmap=derive_device=vulkan", "format=vulkan", "scale_vulkan")
            plan(job, driver = DRIVER).filters() shouldBe
                listOf(ToneMapper.KEEP_HDR10) + copied + TONE_MAPPED + ToneMapper.REMOVE_HDR_METADATA
        }

        test("HDR10 is kept for HEVC") {
            val job = createJob("hevc", 3840, 2160, 10, DynamicRange.HDR10, target = VideoTarget.HEVC_HDR10, limit = hd)
            plan(job).run {
                inputArguments shouldBe VAAPI_ONLY + SURFACES
                filters() shouldBe listOf(ToneMapper.KEEP_HDR10, "scale_vaapi=w=1280:h=720:format=p010le")
            }
        }

        test("subtitles are drawn on Vulkan") {
            val subtitle = ImageSubtitle(2, FrameSize(1920, 1080))
            plan(createJob(subtitle = subtitle, limit = hd)).run {
                steps shouldBe setOf(DECODE, SCALE, OVERLAY, ENCODE)
                inputArguments shouldBe WITH_VULKAN + listOf("-filter_hw_device", "vk") + SURFACES
                filters() shouldBe listOf("scale_vaapi=w=1280:h=720:format=nv12") + SHARED +
                    listOf("libplacebo=upscaler=none:downscaler=none:format=bgra:colorspace=bt709:range=pc", "format=vulkan")
                overlay?.subtitleFilters shouldBe listOf("format=bgra", "hwupload=derive_device=vulkan", "format=vulkan")
                overlay?.filter shouldBe "overlay_vulkan=eof_action=pass:repeatlast=0,hwmap=derive_device=vaapi,format=vaapi," +
                    "scale_vaapi=format=nv12:out_color_matrix=bt709:out_range=tv"
                findSuspects("[Parsed_overlay_vulkan_6 @ 0x1] Failed") shouldBe setOf(OVERLAY)
            }
        }

        test("the processor draws subtitles with other builds, also after Vulkan converted the video") {
            val subtitle = ImageSubtitle(2, FrameSize(1920, 1080))
            plan(createJob("hevc", bitDepth = 10, range = DynamicRange.HDR10, subtitle = subtitle), STOCK).run {
                overlay shouldBe null
                steps shouldBe setOf(DECODE, TONE_MAP, ENCODE)
                videoFilters.takeLast(2) shouldBe listOf("hwdownload", "format=nv12")
                encoderFilters shouldBe listOf("format=nv12", "hwupload=derive_device=vaapi")
            }
        }

        test("the processor does what ffmpeg has no filter for") {
            val build = FFmpegBuild("8.0", filters = setOf("scale_vaapi"))
            plan(createJob("hevc", 3840, 2160, isInterlaced = true, limit = hd), build).steps shouldBe setOf(SCALE, ENCODE)
            platform.toneMapFilters(HardwareContext(device, build), DynamicRange.HDR10) shouldBe null
            platform.overlay(HardwareContext(device, build)) shouldBe null
        }

        test("HEVC gets the headers of the driver") {
            fun more(
                target: VideoTarget,
                build: FFmpegBuild,
            ) = platform.encoderArguments(HardwareContext(device, build), 4_000_000, target) -
                VideoEncoder.VAAPI.arguments(4_000_000, target).toSet()
            more(VideoTarget.H264, STOCK).shouldBeEmpty()
            val headers = listOf("-flags:v", "-global_header", "-bsf:v", "extract_extradata=remove=0")
            more(VideoTarget.HEVC, STOCK) shouldBe headers
            more(VideoTarget.HEVC_HDR10, STOCK) shouldBe headers
            more(VideoTarget.HEVC, JELLYFIN).shouldBeEmpty()
            more(VideoTarget.AV1, STOCK).shouldBeEmpty()
        }

        test("cards are found with their driver, those of other makers by the other platform") {
            val commands = mutableListOf<List<String>>()
            val runner = FFmpegRunner { arguments ->
                commands += arguments
                val log = "[AVHWDeviceContext @ 0x1] VAAPI driver: $DRIVER.\n[Vulkan @ 0x2] Using device extension $MODIFIERS\n"
                FFmpegResult(log, "ffmpeg failed")
            }
            val nodes = listOf(card, RenderNode(Path.of("/dev/dri/renderD129"), INTEL))
            val all = AmdVaapiPlatform(FakePlatform(VideoEncoder.VAAPI)) { nodes }
            all.findDevices(runner) shouldBe listOf(device, createDevice(VideoEncoder.VAAPI))
            commands shouldBe listOf(
                listOf("-loglevel", "verbose") + WITH_VULKAN +
                    listOf("-f", "lavfi", "-i", "nullsrc=s=64x64", "-frames:v", "1", "-f", "null", "-"),
            )
            all.findDevices { FFmpegResult("", "Broken") }.first().driver shouldBe null
        }

        test("other cards use the other platform for everything") {
            val other = createDetected(VideoEncoder.VAAPI)
            val all = AmdVaapiPlatform(FakePlatform(VideoEncoder.VAAPI)) { emptyList() }
            val context = HardwareContext(other.device, JELLYFIN)
            val job = createJob("hevc", 3840, 2160, 10, DynamicRange.HDR10, limit = hd, subtitle = ImageSubtitle(2, FrameSize(1920, 1080)))
            val expected = planPipeline(job, UsableDevice(other, FakePlatform(VideoEncoder.VAAPI), context, ALL_STEPS))
            planPipeline(job, UsableDevice(other, all, context, ALL_STEPS)).run {
                inputArguments shouldBe expected.inputArguments
                filters() shouldBe expected.filters()
                overlay shouldBe expected.overlay
                encoderArguments shouldBe expected.encoderArguments
            }
        }
    })
