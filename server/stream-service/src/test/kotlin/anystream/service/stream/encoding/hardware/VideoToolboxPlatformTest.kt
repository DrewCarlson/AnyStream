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
import io.kotest.matchers.shouldBe

class VideoToolboxPlatformTest :
    FunSpec({
        val dir = tempdir().toPath()
        val hd = VideoLimit(1280, 720, 60)
        val platform = VideoToolboxPlatform()
        val stock = FFmpegBuild(
            version = "8.1",
            filters = setOf("scale_vt", "yadif_videotoolbox"),
            filterHelp = mapOf("scale_vt" to "scale_vt AVOptions:\n   w                 <string>     ..FV....... Output video width"),
        )
        val jellyfin = FFmpegBuild(
            version = "8.1.3-Jellyfin",
            filters = setOf("scale_vt", "bwdif_videotoolbox", "tonemap_videotoolbox", "overlay_videotoolbox"),
            filterHelp = mapOf("scale_vt" to "scale_vt AVOptions:\n   format            <pix_fmt>    ..FV....... Output pixel format"),
        )
        val device = listOf("-init_hw_device", "videotoolbox=vt", "-filter_hw_device", "vt")
        val copies = listOf("-hwaccel", "videotoolbox")
        val surfaces = copies + listOf("-hwaccel_output_format", "videotoolbox_vld")
        val toneMap = "tonemap_videotoolbox=format=nv12:p=bt709:t=bt709:m=bt709:r=tv:" +
            "tonemap=mobius:tonemap_mode=max:peak=400:desat=0"

        fun plan(
            ffmpeg: FFmpegBuild,
            job: VideoJob,
        ): VideoPipeline {
            val ranges = DynamicRange.entries.toSet() - DynamicRange.SDR
            val detected = createDetected(VideoEncoder.VIDEO_TOOLBOX).copy(toneMappedRanges = ranges)
            return planPipeline(job, UsableDevice(detected, platform, HardwareContext(detected.device, ffmpeg), ALL_STEPS))
        }

        fun VideoPipeline.filters() = videoFilters + encoderFilters

        fun hdr(
            range: DynamicRange,
            target: VideoTarget = VideoTarget.H264,
        ) = createJob("hevc", 3840, 2160, bitDepth = 10, range = range, target = target, limit = hd, directory = dir)

        test("SDR video stays on the hardware") {
            plan(stock, createJob(limit = hd)).run {
                inputArguments shouldBe device + surfaces
                filters() shouldBe listOf("scale_vt=w=1280:h=720")
                encoderArguments shouldBe
                    "-c:v h264_videotoolbox -profile:v main -g 9999 -b:v 3000000 -maxrate 4000000 -bufsize 8000000".split(" ")
                steps shouldBe setOf(DECODE, SCALE, ENCODE)
            }
            plan(jellyfin, createJob(limit = hd)).filters() shouldBe listOf("scale_vt=w=1280:h=720:format=nv12")
            plan(stock, createJob()).run {
                inputArguments shouldBe surfaces
                filters().shouldBeEmpty()
            }
        }

        test("the encoder reduces the bits when the filter can't") {
            val job = createJob("hevc", bitDepth = 10)
            plan(stock, job).filters().shouldBeEmpty()
            plan(jellyfin, job).filters() shouldBe listOf("scale_vt=w=1920:h=1080:format=nv12")
            val subtitle = ImageSubtitle(2, FrameSize(1920, 1080))
            // Pictures can only be copied in the format that they really have.
            plan(stock, job.copy(limit = hd, subtitle = subtitle)).filters() shouldBe
                listOf("scale_vt=w=1280:h=720", "hwdownload", "format=p010le", "format=yuv420p")
        }

        test("only the filter of Jellyfin converts HDR to SDR") {
            plan(stock, hdr(DynamicRange.HDR10)).run {
                steps shouldBe setOf(DECODE, SCALE, ENCODE)
                filters() shouldBe listOf("setparams=colorspace=bt2020nc", "scale_vt=w=1280:h=720", "hwdownload", "format=p010le") +
                    ToneMapper.createFilters(DynamicRange.HDR10, dir) + "format=yuv420p"
            }
            plan(jellyfin, hdr(DynamicRange.HDR10)).run {
                inputArguments shouldBe device + surfaces
                steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
                filters() shouldBe
                    listOf(ToneMapper.KEEP_HDR10, "scale_vt=w=1280:h=720:format=p010le", "$toneMap:apply_dovi=0") +
                    ToneMapper.REMOVE_HDR_METADATA
            }
        }

        test("HLG becomes PQ first") {
            plan(jellyfin, hdr(DynamicRange.HLG)).filters() shouldBe listOf(
                "setparams=color_primaries=bt2020:color_trc=arib-std-b67:colorspace=bt2020nc",
                "scale_vt=w=1280:h=720:format=p010le",
                "scale_vt=format=p010le:color_matrix=bt2020nc:color_primaries=bt2020:color_transfer=smpte2084",
                "$toneMap:apply_dovi=0",
            ) + ToneMapper.REMOVE_HDR_METADATA
        }

        test("Dolby Vision without a base layer is converted with its metadata") {
            plan(jellyfin, hdr(DynamicRange.DOLBY_VISION)).filters() shouldBe
                listOf(ToneMapper.KEEP_HDR10, "scale_vt=w=1280:h=720:format=p010le", "$toneMap:apply_dovi=1") +
                ToneMapper.REMOVE_HDR_METADATA
            plan(stock, hdr(DynamicRange.DOLBY_VISION)).steps shouldBe setOf(ENCODE)
        }

        test("HDR10 is kept in HEVC") {
            plan(stock, hdr(DynamicRange.HDR10, VideoTarget.HEVC_HDR10)).run {
                filters() shouldBe listOf(ToneMapper.KEEP_HDR10, "scale_vt=w=1280:h=720")
                encoderArguments.take(8) shouldBe "-c:v hevc_videotoolbox -profile:v main10 -tag:v hvc1 -bf 0".split(" ")
            }
        }

        test("interlaced video is decoded by the processor and never uses the filter that crashes") {
            val job = createJob("mpeg2video", isInterlaced = true, limit = hd)
            plan(stock, job).run {
                inputArguments shouldBe device
                filters() shouldBe
                    listOf("bwdif=mode=send_frame:deint=interlaced", "format=nv12", "hwupload", "scale_vt=w=1280:h=720")
            }
            plan(jellyfin, job).run {
                steps shouldBe setOf(DEINTERLACE, SCALE, ENCODE)
                filters() shouldBe listOf("format=nv12", "hwupload", "bwdif_videotoolbox=mode=send_frame:deint=interlaced") +
                    "scale_vt=w=1280:h=720:format=nv12"
            }
        }

        test("subtitles are drawn on the hardware with the ffmpeg of Jellyfin") {
            val job = createJob(subtitle = ImageSubtitle(2, FrameSize(1920, 1080)), limit = hd)
            plan(stock, job).run {
                overlay shouldBe null
                filters() shouldBe listOf("scale_vt=w=1280:h=720", "hwdownload", "format=nv12", "format=yuv420p")
            }
            plan(jellyfin, job).run {
                overlay shouldBe HardwareOverlay(listOf("format=bgra", "hwupload"), "overlay_videotoolbox=repeatlast=0")
                filters() shouldBe listOf("scale_vt=w=1280:h=720:format=nv12")
                steps shouldBe setOf(DECODE, SCALE, OVERLAY, ENCODE)
            }
        }

        test("large rotated video is copied after decoding") {
            plan(stock, createJob("hevc", 3840, 2160, rotation = 90, limit = hd)).run {
                inputArguments shouldBe device + copies
                filters() shouldBe listOf("format=nv12", "hwupload", "scale_vt=w=720:h=1280")
            }
        }

        test("nothing but decoding and encoding is done without the filters") {
            plan(FFmpegBuild("7.0"), createJob("hevc", 3840, 2160, limit = hd)).run {
                inputArguments shouldBe copies
                filters() shouldBe listOf("scale=1280:720", "format=yuv420p")
            }
        }

        test("there is one device for all encoders of a Mac") {
            platform.findDevices { FFmpegResult("") }.map { it.id } shouldBe listOf("videotoolbox")
        }
    })
