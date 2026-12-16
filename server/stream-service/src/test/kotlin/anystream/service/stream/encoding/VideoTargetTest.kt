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
package anystream.service.stream.encoding

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe

class VideoTargetTest :
    FunSpec({
        val fullHd = FrameSize(1920, 1080)
        val ultraHd = FrameSize(3840, 2160)

        test("codec strings have the profile and the lowest level") {
            VideoTarget.H264.codecString(fullHd, 24.0) shouldBe null
            VideoTarget.HEVC.codecString(fullHd, 23.976) shouldBe "hvc1.1.6.L120.B0"
            VideoTarget.HEVC.codecString(fullHd, 60.0) shouldBe "hvc1.1.6.L123.B0"
            VideoTarget.HEVC.codecString(FrameSize(1280, 720), null) shouldBe "hvc1.1.6.L93.B0"
            VideoTarget.HEVC_HDR10.codecString(ultraHd, 24.0) shouldBe "hvc1.2.4.L150.B0"
            VideoTarget.HEVC.codecString(FrameSize(7680, 4320), 60.0) shouldBe "hvc1.1.6.L156.B0"
            VideoTarget.AV1.codecString(fullHd, 24.0) shouldBe "av01.0.08M.08"
            VideoTarget.AV1.codecString(ultraHd, 60.0) shouldBe "av01.0.13M.08"
        }

        test("better codecs need less for the same picture") {
            VideoTarget.H264.bitrateFor(7_000_000) shouldBe 7_000_000
            VideoTarget.HEVC.bitrateFor(7_000_000) shouldBe 5_000_000
            VideoTarget.AV1.bitrateFor(8_000_000) shouldBe 5_000_000
        }

        test("every kind of hardware has the same options for all codecs") {
            VideoEncoder.entries.map { it.codecFor(VideoTarget.H264) } shouldBe VideoEncoder.entries.map { it.codec }
            VideoEncoder.VIDEO_TOOLBOX.codecFor(VideoTarget.HEVC_HDR10) shouldBe "hevc_videotoolbox"
            VideoEncoder.QUICK_SYNC.codecFor(VideoTarget.AV1) shouldBe "av1_qsv"

            val h264 = VideoEncoder.NVENC.arguments(4_000_000)
            h264 shouldContainInOrder listOf("-c:v", "h264_nvenc", "-profile:v", "main", "-cq", "21", "-maxrate", "4000000")
            h264 shouldNotContain "-tag:v"
            val hevc = VideoEncoder.NVENC.arguments(4_000_000, VideoTarget.HEVC_HDR10)
            hevc shouldContainInOrder listOf("-c:v", "hevc_nvenc", "-profile:v", "main10", "-tag:v", "hvc1", "-cq", "24")
            VideoEncoder.NVENC.arguments(4_000_000, VideoTarget.AV1) shouldNotContain "-profile:v"
        }

        test("HDR reaches the encoder with 10 bits") {
            VideoEncoder.VAAPI.inputFilter(VideoTarget.HEVC) shouldBe "format=nv12,hwupload"
            VideoEncoder.VAAPI.inputFilter(VideoTarget.HEVC_HDR10) shouldBe "format=p010le,hwupload"
            VideoEncoder.VULKAN.inputFilter(VideoTarget.HEVC_HDR10) shouldBe "format=p010le,hwupload"
            VideoEncoder.NVENC.inputFilter(VideoTarget.HEVC_HDR10) shouldBe "format=p010le"
        }

        test("encoders need to be faster than the player") {
            val encoder = EfficientEncoder(VideoTarget.HEVC, VideoEncoder.NVENC, pixelRate = 1920.0 * 1080 * 60)
            encoder.isFastEnough(fullHd, 24.0) shouldBe true
            encoder.isFastEnough(fullHd, 60.0) shouldBe false
            encoder.isFastEnough(ultraHd, 24.0) shouldBe false
        }
    })
