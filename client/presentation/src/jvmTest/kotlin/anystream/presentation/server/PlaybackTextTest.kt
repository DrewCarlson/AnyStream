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
package anystream.presentation.server

import anystream.models.AudioTitle
import anystream.models.DynamicRange
import anystream.models.HardwareStep
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackSession
import anystream.models.PlaybackSessionId
import anystream.models.StreamDetails
import anystream.models.TranscodeDecision
import anystream.models.TranscodeSession
import anystream.models.api.EpisodeResponse
import anystream.models.api.PlaybackSessions
import anystream.presentation.FakeServer
import anystream.presentation.episode
import anystream.presentation.show
import anystream.presentation.watched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private fun transcode(
    encoder: String?,
    isHardware: Boolean = true,
    decision: TranscodeDecision = TranscodeDecision.VIDEO_ONLY,
) = TranscodeSession(
    sessionId = PlaybackSessionId("session"),
    mediaLinkId = MediaLinkId("link"),
    mediaPath = "",
    outputPath = "",
    ffmpegCommand = "",
    runtime = 0.0,
    segmentCount = 0,
    segmentLength = 0,
    startSegment = 0,
    endSegment = 0,
    startTime = 0.0,
    endTime = 0.0,
    lastTranscodedSegment = 0,
    state = TranscodeSession.State.RUNNING,
    transcodedSegments = emptyList(),
    transcodeDecision = decision,
    videoEncoder = encoder,
    isHardwareEncoded = isHardware,
    hardwareSteps = if (isHardware) setOf(HardwareStep.ENCODE, HardwareStep.DECODE, HardwareStep.SCALE) else emptySet(),
)

class PlaybackTextTest :
    FunSpec({
        val played = episode(1, 3)
        val session = PlaybackSession(
            id = PlaybackSessionId("session"),
            state = watched(played, 10.minutes),
            method = PlaybackMethod.HLS_PARTIAL,
            reasons = setOf(PlaybackReason.VIDEO_CODEC, PlaybackReason.VIDEO_DYNAMIC_RANGE),
            transcode = transcode("h264_nvenc"),
            isPaused = true,
            device = "Living room",
            client = "Android TV",
            source = StreamDetails("mkv", "hevc", 3840, 1600, DynamicRange.HDR10, "truehd", 8, 24_000_000),
            output = StreamDetails("hls", "h264", 1920, 800, DynamicRange.SDR, "truehd", 8, 8_500_000),
            previewsUrl = "/api/image/previews/link",
        )
        val client = FakeServer().client()

        fun PlaybackSession.toCard(): PlayingSession =
            PlaybackSessions(listOf(this), mediaLookups = mapOf(played.id to EpisodeResponse(played, show("Show"))))
                .toPlaying(client)
                .single()

        test("a card tells what is played, where and how") {
            session.toCard().run {
                title shouldBe "Show"
                subtitle shouldBe "S1 E3 · Episode 3"
                device shouldBe "Living room · Android TV"
                isPaused shouldBe true
                isCover shouldBe false
                time.shouldNotBeNull() shouldContain "10:00 of "
                method shouldBe "Transcoding video · Hardware (NVENC)"
                reason shouldBe "The player doesn't support this video codec or HDR format."
                details shouldBe listOf(
                    PlayingDetail("Video", "HEVC 4K HDR10 → H.264 1080p"),
                    PlayingDetail("Audio", "Dolby TrueHD 7.1"),
                    PlayingDetail("Bitrate", "24 Mbps → up to 8.5 Mbps"),
                    PlayingDetail("Format", "MKV → HLS"),
                    PlayingDetail("Hardware", "Decoding, scaling, encoding"),
                )
                artworkUrls.size shouldBe 3
            }
        }

        test("the picture only changes every few seconds") {
            fun frame(seconds: Int) = session.copy(state = session.state.copy(position = seconds.seconds)).toCard().frameUrl
            frame(61).shouldNotBeNull() shouldEndWith "/api/image/previews/link/60000.jpg"
            frame(69) shouldBe frame(60)
            frame(70).shouldNotBeNull() shouldEndWith "/70000.jpg"
            session
                .copy(previewsUrl = null)
                .toCard()
                .frameUrl
                .shouldBeNull()
        }

        test("music has an artist and a cover") {
            val song = session.copy(audioTitle = AudioTitle("Song", "Artist", MetadataId("album")), previewsUrl = null)
            PlaybackSessions(listOf(song)).toPlaying(client).single().run {
                title shouldBe "Song"
                subtitle shouldBe "Artist"
                isCover shouldBe true
                artworkUrls.single() shouldContain "/api/image/album/poster.jpg"
            }
        }

        test("the method names what is transcoded and by what") {
            fun label(
                method: PlaybackMethod?,
                transcode: TranscodeSession? = null,
                isOptimized: Boolean = false,
            ) = PlaybackSession(session.id, session.state, method, transcode = transcode, isOptimized = isOptimized).methodLabel
            label(PlaybackMethod.DIRECT) shouldBe "Direct play"
            label(PlaybackMethod.DIRECT, isOptimized = true) shouldBe "Direct play · Optimized version"
            label(PlaybackMethod.HLS_COPY) shouldBe "Direct stream"
            label(PlaybackMethod.HLS_PARTIAL, transcode(null, decision = TranscodeDecision.AUDIO_ONLY)) shouldBe "Transcoding audio"
            label(PlaybackMethod.HLS_FULL, transcode("libx264", isHardware = false)) shouldBe "Transcoding · CPU"
            label(PlaybackMethod.HLS_FULL, transcode("h264_qsv")) shouldBe "Transcoding · Hardware (Quick Sync)"
            label(PlaybackMethod.HLS_FULL, transcode("hevc_videotoolbox")) shouldBe "Transcoding · Hardware (VideoToolbox)"
            label(PlaybackMethod.HLS_FULL, transcode("av1_vaapi")) shouldBe "Transcoding · Hardware (VAAPI)"
            label(null).shouldBeNull()
        }

        test("every reason has a text") {
            reasonLabel(emptySet()).shouldBeNull()
            PlaybackReason.entries.forEach { reasonLabel(setOf(it)).shouldNotBeNull() }
            reasonLabel(setOf(PlaybackReason.AUDIO_CODEC, PlaybackReason.QUALITY)) shouldBe
                "The player doesn't support this audio codec. The user chose a lower quality."
            hardwareStepsLabel(emptySet()).shouldBeNull()
        }
    })
