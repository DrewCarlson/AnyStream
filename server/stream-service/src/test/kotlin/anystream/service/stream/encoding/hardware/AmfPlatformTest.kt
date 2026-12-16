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
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

private val JELLYFIN = FFmpegBuild(
    version = "8.1.3-Jellyfin",
    filters = setOf("bwdif_opencl", "scale_opencl", "tonemap_opencl", "overlay_opencl", "vpp_amf"),
    filterHelp = JELLYFIN_FILTER_HELP,
)
private val STOCK = FFmpegBuild("8.0", filters = setOf("tonemap_opencl", "overlay_opencl", "vpp_amf"))
private val OLD = FFmpegBuild("7.1", filters = setOf("tonemap_opencl", "overlay_opencl"))

private val DIRECT3D = listOf("-init_hw_device", "d3d11va=dx11:,vendor_id=0x1002")
private val WITH_OPENCL = listOf("-init_hw_device", "opencl=ocl@dx11", "-filter_hw_device", "ocl")
private val AMF = listOf("-init_hw_device", "amf=amf@dx11", "-filter_hw_device", "amf")
private val COPIED = listOf("-hwaccel", "d3d11va", "-hwaccel_device", "dx11")
private val SURFACES = COPIED + listOf("-hwaccel_output_format", "d3d11", "-extra_hw_frames", "16")
private const val TO_OPENCL = "hwmap=derive_device=opencl:mode=read"
private val TO_DIRECT3D = listOf("hwmap=derive_device=d3d11va:mode=write:reverse=1", "format=d3d11")

private fun onOpenCl(filter: String) = listOf(TO_OPENCL, filter) + TO_DIRECT3D

class AmfPlatformTest :
    FunSpec({
        val dir = tempdir().toPath()
        val hd = VideoLimit(1280, 720, 60)
        val platform = AmfPlatform(isWindows = true)

        fun plan(
            job: VideoJob,
            build: FFmpegBuild = JELLYFIN,
            steps: Set<HardwareStep> = ALL_STEPS,
        ): VideoPipeline {
            val detected = createDetected(VideoEncoder.AMF).copy(
                decoders = setOf(
                    DecoderFormat("h264"),
                    DecoderFormat("h264", isInterlaced = true),
                    DecoderFormat("hevc"),
                    DecoderFormat("hevc", bitDepth = 10),
                ),
                toneMappedRanges = DynamicRange.entries.toSet() - DynamicRange.SDR,
            )
            return planPipeline(job, UsableDevice(detected, platform, HardwareContext(detected.device, build), steps))
        }

        fun VideoPipeline.filters() = videoFilters + encoderFilters

        test("Windows is the only system with this device") {
            val runner = FFmpegRunner { FFmpegResult("") }
            platform.findDevices(runner).map { it.id } shouldBe listOf("amf")
            AmfPlatform(isWindows = false).findDevices(runner).shouldBeEmpty()
        }

        test("SDR stays on the card with the ffmpeg of Jellyfin") {
            plan(createJob()).run {
                inputArguments shouldBe DIRECT3D + SURFACES
                filters().shouldBeEmpty()
                encoderArguments shouldBe VideoEncoder.AMF.arguments(4_000_000)
            }
            plan(createJob("hevc", bitDepth = 10, limit = hd)).run {
                inputArguments shouldBe DIRECT3D + WITH_OPENCL + SURFACES
                filters() shouldBe onOpenCl("scale_opencl=w=1280:h=720:format=nv12")
            }
            plan(createJob(isInterlaced = true)).run {
                steps shouldBe setOf(DECODE, DEINTERLACE, ENCODE)
                filters() shouldBe onOpenCl("bwdif_opencl=mode=send_frame:deint=interlaced")
            }
            plan(createJob("vc1", limit = hd)).run {
                inputArguments shouldBe DIRECT3D + WITH_OPENCL
                filters() shouldBe listOf("format=nv12", "hwupload=derive_device=d3d11va:extra_hw_frames=24", "format=d3d11") +
                    onOpenCl("scale_opencl=w=1280:h=720:format=nv12")
            }
        }

        test("HDR is converted with OpenCL") {
            mapOf(
                DynamicRange.HDR10 to OPENCL_HDR10,
                DynamicRange.HLG to OPENCL_HLG,
                DynamicRange.DOLBY_VISION to OPENCL_DOLBY_VISION,
            ).forEach { (range, toneMap) ->
                withClue(range) {
                    plan(createJob("hevc", 3840, 2160, bitDepth = 10, range = range, limit = hd)).run {
                        inputArguments shouldBe DIRECT3D + WITH_OPENCL + SURFACES
                        filters() shouldBe listOfNotNull(ToneMapper.createHardwareFilter(range)) +
                            onOpenCl("scale_opencl=w=1280:h=720:format=p010le") +
                            onOpenCl(toneMap) +
                            ToneMapper.REMOVE_HDR_METADATA
                        steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
                    }
                }
            }
        }

        test("HDR10 is kept for HEVC") {
            val job = createJob("hevc", bitDepth = 10, range = DynamicRange.HDR10, target = VideoTarget.HEVC_HDR10)
            plan(job).run {
                filters() shouldBe listOf(ToneMapper.KEEP_HDR10)
                encoderArguments shouldBe VideoEncoder.AMF.arguments(4_000_000, VideoTarget.HEVC_HDR10)
            }
        }

        test("subtitles are drawn with OpenCL") {
            plan(createJob(subtitle = ImageSubtitle(2, FrameSize(1920, 1080)))).run {
                steps shouldBe setOf(DECODE, OVERLAY, ENCODE)
                inputArguments shouldBe DIRECT3D + WITH_OPENCL + SURFACES
                filters() shouldBe listOf(TO_OPENCL)
                overlay?.subtitleFilters shouldBe listOf("format=yuva420p", "hwupload=derive_device=opencl")
                overlay?.filter shouldBe (listOf("overlay_opencl=eof_action=pass:repeatlast=0") + TO_DIRECT3D).joinToString(",")
            }
        }

        test("other builds only scale, and don't decode H.264") {
            plan(createJob("hevc", bitDepth = 10, limit = hd), STOCK).run {
                inputArguments shouldBe DIRECT3D + AMF + SURFACES
                filters() shouldBe listOf("vpp_amf=w=1280:h=720:format=nv12")
            }
            plan(createJob(limit = hd), STOCK).run {
                inputArguments shouldBe DIRECT3D + AMF
                filters() shouldBe listOf("format=nv12", "hwupload", "vpp_amf=w=1280:h=720:format=nv12")
            }
            val hdr = createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.HDR10, limit = hd, directory = dir)
            plan(hdr, STOCK).run {
                steps shouldBe setOf(DECODE, SCALE, ENCODE)
                filters() shouldBe listOf("setparams=colorspace=bt2020nc", "vpp_amf=w=1280:h=720:format=p010le", "hwdownload") +
                    "format=p010le" + ToneMapper.createFilters(DynamicRange.HDR10, dir) + "format=nv12"
            }
            plan(createJob("hevc", isInterlaced = true, subtitle = ImageSubtitle(2, FrameSize(1920, 1080))), STOCK).steps shouldBe
                setOf(ENCODE)
        }

        test("old builds decode large video and encode") {
            plan(createJob("hevc", 3840, 2160, limit = hd), OLD).run {
                inputArguments shouldBe DIRECT3D + COPIED
                filters() shouldBe listOf("scale=1280:720", "format=nv12")
            }
            plan(createJob("h264", 3840, 2160, limit = hd), OLD).inputArguments shouldBe DIRECT3D
        }
    })
