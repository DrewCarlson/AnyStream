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

import anystream.models.ClientCapabilities
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackRequest
import anystream.models.TranscodeDecision
import anystream.models.VideoLimit
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

class StreamPlanTest :
    FunSpec({
        val client = PlaybackRequest(
            supportedVideoCodecs = listOf("h264", "h265", "vp8", "vp9", "av1"),
            supportedAudioCodecs = listOf("aac", "mp3", "opus", "flac"),
        )

        fun info(
            video: String? = "h264",
            audio: String? = "aac",
            profile: String? = "High",
            bitDepth: Int? = 8,
            rotation: Int = 0,
            runtime: Duration = 20.seconds,
            videoDuration: Duration? = null,
        ) = MediaInfo(
            formats = setOf("matroska", "webm"),
            runtime = runtime,
            video = video?.let {
                MediaInfo.VideoTrack(
                    index = 0,
                    codec = it,
                    width = 1920,
                    height = 1080,
                    hasBFrames = true,
                    duration = videoDuration,
                    profile = profile,
                    bitDepth = bitDepth,
                    rotation = rotation,
                )
            },
            audio = audio?.let { MediaInfo.AudioTrack(1, it) },
        )

        suspend fun plan(
            info: MediaInfo,
            request: PlaybackRequest = client,
            keyframes: List<Duration>? = listOf(ZERO, 5.seconds, 11.seconds),
        ) = createStreamPlan(info, request.toCapabilities(), 6.seconds) { keyframes }

        test("supported streams are copied and cut on keyframes") {
            val plan = plan(info())
            plan.decision shouldBe TranscodeDecision.DIRECT
            plan.segmentStarts shouldBe listOf(ZERO, 5.seconds, 11.seconds)
            plan.isFmp4 shouldBe false
        }

        test("hevc is copied into fmp4, but not when it is converted") {
            plan(info(video = "hevc", profile = "Main 10", bitDepth = 10)).isFmp4 shouldBe true
            val converted = plan(info(video = "hevc"), PlaybackRequest(supportedAudioCodecs = listOf("aac")))
            converted.isFmp4 shouldBe false
            converted.decision shouldBe TranscodeDecision.VIDEO_ONLY
        }

        test("video that hls segments or decoders can't handle is converted") {
            listOf(info("vp8"), info("vp9"), info("av1"), info(profile = "High 10", bitDepth = 10)).forEach {
                plan(it).decision shouldBe TranscodeDecision.VIDEO_ONLY
            }
        }

        test("audio that hls segments can't hold is converted") {
            listOf("mp3", "opus", "flac", "dts").forEach {
                plan(info(audio = it)).decision shouldBe TranscodeDecision.AUDIO_ONLY
            }
        }

        test("video without usable keyframes is converted") {
            plan(info(), keyframes = null).copyVideo shouldBe false
            plan(info(), keyframes = emptyList()).copyVideo shouldBe false
            plan(info(runtime = 90.seconds), keyframes = listOf(ZERO, 5.seconds)).copyVideo shouldBe false
        }

        test("the method only depends on tracks that exist") {
            plan(info()).method shouldBe PlaybackMethod.HLS_COPY
            plan(info(audio = null)).method shouldBe PlaybackMethod.HLS_COPY
            plan(info(audio = "dts")).method shouldBe PlaybackMethod.HLS_PARTIAL
            plan(info("vp9")).method shouldBe PlaybackMethod.HLS_PARTIAL
            plan(info("vp9", audio = "dts")).method shouldBe PlaybackMethod.HLS_FULL
            plan(info("vp9", audio = null)).method shouldBe PlaybackMethod.HLS_FULL
            plan(info(video = null, audio = "dts")).method shouldBe PlaybackMethod.HLS_FULL
        }

        test("the reasons for converting are known") {
            plan(info()).reasons shouldBe emptySet()
            plan(info("vp9", audio = "dts")).reasons shouldBe setOf(PlaybackReason.VIDEO_CODEC, PlaybackReason.AUDIO_CODEC)
            plan(info("hevc"), PlaybackRequest(listOf("h264"), listOf("aac"))).reasons shouldBe setOf(PlaybackReason.VIDEO_CODEC)
            plan(info(profile = "High 4:4:4 Predictive")).reasons shouldBe setOf(PlaybackReason.VIDEO_PROFILE)
            plan(info(profile = "High 10", bitDepth = 10)).reasons shouldBe
                setOf(PlaybackReason.VIDEO_PROFILE, PlaybackReason.VIDEO_BIT_DEPTH)
            plan(info(), keyframes = null).reasons shouldBe setOf(PlaybackReason.KEYFRAMES)
        }

        test("the codec names of older clients are understood") {
            val old = PlaybackRequest(listOf("AVC1", "hevc"), listOf("ec-3", "ac-3", "aac-lc"))
            listOf("aac", "ac3", "eac3", "eac3_joc").forEach {
                plan(info(audio = it), old).method shouldBe PlaybackMethod.HLS_COPY
            }
            plan(info("hevc"), old).method shouldBe PlaybackMethod.HLS_COPY
        }

        test("capabilities replace the codec names") {
            val request = client.copy(capabilities = ClientCapabilities())
            request.toCapabilities() shouldBe ClientCapabilities()
            plan(info(), request).method shouldBe PlaybackMethod.HLS_FULL
        }

        test("rotated video is only copied into fmp4") {
            val rotated = plan(info(rotation = -90))
            rotated.copyVideo shouldBe false
            rotated.reasons shouldBe setOf(PlaybackReason.VIDEO_ROTATION)
            plan(info("hevc", rotation = -90)).copyVideo shouldBe true
        }

        test("encoded video is only filtered when needed") {
            val limit = VideoLimit(1280, 720, 60)

            fun filters(
                limit: VideoLimit? = null,
                change: MediaInfo.VideoTrack.() -> MediaInfo.VideoTrack,
            ) = createVideoFilters(info().video!!.change(), limit)

            filters { this } shouldBe emptyList()
            filters(limit) { copy(width = 1280, height = 720, frameRate = 59.94) } shouldBe emptyList()
            filters(limit) { copy(width = null, height = null) } shouldBe emptyList()
            filters { copy(width = 161) } shouldBe listOf("crop=trunc(iw/2)*2:trunc(ih/2)*2")
            filters(limit) { this } shouldBe listOf("scale=1280:720")
            filters(limit) { copy(rotation = 90) } shouldBe listOf("scale=720:1280")
            filters(limit) { copy(width = 1080, height = 1920) } shouldBe listOf("scale=720:1280")
            filters(limit) { copy(frameRate = 120.0, isInterlaced = true) } shouldBe
                listOf("bwdif=mode=send_frame:deint=interlaced", "fps=60", "scale=1280:720")
        }

        test("files without audio or video can be planned") {
            plan(info(audio = null)).decision shouldBe TranscodeDecision.DIRECT
            plan(info(video = null)).segmentStarts shouldBe listOf(ZERO, 6.seconds, 12.seconds, 18.seconds)
        }

        test("converted segments are equal, without a tiny one at the end") {
            planSegments(info(runtime = 18.seconds), 6.seconds) shouldBe listOf(ZERO, 6.seconds, 12.seconds)
            planSegments(info(runtime = 19.seconds), 6.seconds) shouldBe listOf(ZERO, 6.seconds, 12.seconds)
            planSegments(info(runtime = 3.seconds), 6.seconds) shouldBe listOf(ZERO)
            planSegments(info(videoDuration = 7.seconds), 6.seconds) shouldBe listOf(ZERO)
        }

        test("keyframes that are close together share a segment") {
            planCopiedSegments(listOf(ZERO, 1.seconds, 4.seconds, 5.seconds, 9.seconds), 12.seconds) shouldBe
                listOf(ZERO, 4.seconds, 9.seconds)
        }

        test("the first segment contains the first frame") {
            planCopiedSegments(listOf(3.seconds, 7.seconds), 12.seconds, firstFrame = 3.seconds) shouldBe
                listOf(ZERO, 7.seconds)
        }

        test("a position belongs to the segment that contains it") {
            val plan = plan(info())
            plan.segmentAt(ZERO) shouldBe 0
            plan.segmentAt(4.9.seconds) shouldBe 0
            plan.segmentAt(5.seconds) shouldBe 1
            plan.segmentAt(500.seconds) shouldBe 2
        }

        test("the playlist lists the real segment lengths in any locale") {
            val default = Locale.getDefault()
            try {
                Locale.setDefault(Locale.GERMANY)
                val playlist = createHlsPlaylist("link", "token", plan(info()))
                playlist shouldContain "#EXT-X-TARGETDURATION:9\n"
                playlist shouldContain
                    "#EXTINF:5.000,\ntoken-link-0.ts\n#EXTINF:6.000,\ntoken-link-1.ts\n#EXTINF:9.000,\ntoken-link-2.ts\n"
                playlist shouldNotContain "EXT-X-MAP"
                createHlsPlaylist("link", "token", plan(info("hevc"))) shouldContain
                    "#EXT-X-MAP:URI=\"token-link-init.mp4\""
            } finally {
                Locale.setDefault(default)
            }
        }
    })
