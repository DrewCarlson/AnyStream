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
package anystream.service.stream

import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.TranscodeDecision
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.seconds

class EncodingChoiceTest :
    FunSpec({
        val fast = 1920.0 * 1080 * 1000
        val encoders = VideoTarget.entries.minus(VideoTarget.H264).map { EfficientEncoder(it, VideoEncoder.NVENC, fast) }
        val h264 = VideoFormat("h264", limits = listOf(VideoLimit(1920, 1080, 60)))
        val hevc = VideoFormat("hevc", setOf("Main"), maxLevel = 153, maxBitDepth = 8)
        val hevcHdr = VideoFormat(
            codec = "hevc",
            profiles = setOf("Main 10"),
            maxLevel = 153,
            maxBitDepth = 10,
            dynamicRanges = setOf(DynamicRange.SDR, DynamicRange.HDR10),
        )
        val av1 = VideoFormat("av1", setOf("Main"), maxLevel = 13, maxBitDepth = 8)

        fun clientFor(
            vararg formats: VideoFormat,
            audio: List<String> = listOf("aac"),
        ) = ClientCapabilities(
            hls = listOf(
                PlayableFormat(setOf("ts"), listOf(h264), audio.map { AudioFormat(it) }),
                PlayableFormat(setOf("fmp4"), formats.toList(), audio.map { AudioFormat(it) }),
            ),
        )
        val client = clientFor(hevc, hevcHdr, av1)
        val vp9 = MediaInfo.VideoTrack(0, "vp9", 1920, 1080, hasBFrames = false, frameRate = 24.0, bitDepth = 8)
        val hdr = vp9.copy(width = 3840, height = 2160, bitDepth = 10, dynamicRange = DynamicRange.HDR10)

        suspend fun plan(
            video: MediaInfo.VideoTrack = vp9,
            capabilities: ClientCapabilities = client,
            used: List<EfficientEncoder> = encoders,
            audioCodec: String = "dts",
            failedMethod: PlaybackMethod? = null,
            quality: VideoQuality? = null,
            limit: VideoQuality? = null,
            subtitle: ImageSubtitle? = null,
        ) = createStreamPlan(
            info = MediaInfo(setOf("matroska"), 20.seconds, video, MediaInfo.AudioTrack(1, audioCodec)),
            capabilities = capabilities,
            segmentDuration = 6.seconds,
            failedMethod = failedMethod,
            quality = quality,
            limit = limit,
            subtitle = subtitle,
            encoders = used,
        ) { null }

        test("the best codec that the player and the hardware support is used") {
            plan().videoTarget shouldBe VideoTarget.HEVC
            plan(capabilities = clientFor(av1)).videoTarget shouldBe VideoTarget.AV1
            plan(used = encoders.filter { it.target == VideoTarget.AV1 }).videoTarget shouldBe VideoTarget.AV1
            plan(capabilities = clientFor()).videoTarget shouldBe VideoTarget.H264
            plan(used = emptyList()).videoTarget shouldBe VideoTarget.H264
        }

        test("efficient codecs are in fmp4 and leave H.264 for when they fail") {
            val plan = plan()
            plan.isFmp4 shouldBe true
            plan.decision shouldBe TranscodeDecision.FULL
            plan.method shouldBe PlaybackMethod.HLS_PARTIAL
            val next = plan(failedMethod = plan.method)
            next.videoTarget shouldBe VideoTarget.H264
            next.isFmp4 shouldBe false
            next.method shouldBe PlaybackMethod.HLS_FULL
        }

        test("nothing gets smaller or slower for a better codec") {
            val small = hevc.copy(limits = listOf(VideoLimit(1280, 720, 60)))
            plan(capabilities = clientFor(small)).videoTarget shouldBe VideoTarget.H264
            plan(capabilities = clientFor(hevc.copy(maxLevel = 93))).videoTarget shouldBe VideoTarget.H264
            plan(used = encoders.map { it.copy(pixelRate = 1920.0 * 1080 * 30) }).videoTarget shouldBe VideoTarget.H264
            // The other one is used.
            plan(used = encoders.map { it.copy(pixelRate = 1920.0 * 1080 * 30) } + encoders).videoTarget shouldBe VideoTarget.HEVC
            plan(vp9.copy(width = null, height = null)).videoTarget shouldBe VideoTarget.H264
        }

        test("the bitrate is lower for the same quality") {
            val quality = VideoQuality(1080, 7_000_000)
            plan(used = emptyList(), quality = quality).maxBitrate shouldBe 7_000_000
            plan(quality = quality).maxBitrate shouldBe 5_000_000
        }

        test("HDR is kept in the original size when everything supports it") {
            val plan = plan(hdr)
            plan.videoTarget shouldBe VideoTarget.HEVC_HDR10
            plan.encodeLimit.shouldNotBeNull().scaleFor(hdr) shouldBe 1.0
        }

        test("HDR is converted for everything else") {
            plan(hdr, clientFor(hevc)).run {
                videoTarget shouldBe VideoTarget.HEVC
                encodeLimit.shouldNotBeNull().scaleFor(hdr) shouldBe 0.5
            }
            plan(hdr.copy(dynamicRange = DynamicRange.HLG)).videoTarget shouldBe VideoTarget.HEVC
            val subtitle = ImageSubtitle(streamIndex = 2, canvas = FrameSize(3840, 2160))
            plan(hdr, subtitle = subtitle).videoTarget shouldBe VideoTarget.HEVC
        }

        test("audio that could be lost next to a better codec is kept with H.264") {
            val surround = clientFor(hevc, audio = listOf("aac", "ac3"))
            val plan = plan(capabilities = surround, audioCodec = "ac3")
            plan.copyAudio shouldBe true
            plan.videoTarget shouldBe VideoTarget.H264
            plan(capabilities = surround, audioCodec = "aac").run {
                copyAudio shouldBe true
                videoTarget shouldBe VideoTarget.HEVC
            }
        }

        test("a playlist tells the codecs before the segments") {
            val playlist = createCodecPlaylist("token", plan(quality = VideoQuality(1080, 7_000_000))).shouldNotBeNull()
            playlist shouldContain "CODECS=\"hvc1.1.6.L120.B0,mp4a.40.2\""
            playlist shouldContain "RESOLUTION=1920x1080"
            playlist shouldContain "\nplaylist.m3u8?token=token&size=0\n"
            playlist shouldNotContain "#EXTINF"
            createCodecPlaylist("token", plan(capabilities = clientFor(av1))).shouldNotBeNull() shouldContain "av01.0.08M.08"

            createCodecPlaylist("token", plan(used = emptyList())).shouldBeNull()
            createCodecPlaylist("token", plan(hdr)).shouldBeNull()
        }
    })
