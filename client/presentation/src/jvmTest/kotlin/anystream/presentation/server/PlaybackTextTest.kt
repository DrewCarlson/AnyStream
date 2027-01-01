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

private fun transcode(
    encoder: String?,
    isHardware: Boolean = true,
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
    transcodeDecision = TranscodeDecision.VIDEO_ONLY,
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
                spokenTitle shouldBe "Show, season 1 episode 3"
                device shouldBe "Living room"
                app shouldBe "Android TV"
                isPaused shouldBe true
                isCover shouldBe false
                position shouldBe 10.minutes
                method shouldBe "Transcoding"
                quality shouldBe "Video"
                reasonHeading shouldBe "Transcoding: Video not supported"
                reason shouldBe "The player doesn't support this video codec or HDR format."
                transcoder shouldBe "Hardware (NVENC)"
                transcoderSteps shouldBe "Decoding, scaling, encoding"
                details shouldBe listOf(
                    PlayingDetail("Video", "HEVC 4K HDR10", "H.264 1080p"),
                    PlayingDetail("Audio", "Dolby TrueHD 7.1", "Dolby TrueHD 7.1"),
                    PlayingDetail("Format", "MKV", "HLS"),
                    PlayingDetail("Bitrate", "24 Mbps", "Up to 8.5 Mbps"),
                )
                artworkUrls.single() shouldContain "/api/image/Show/poster.jpg"
            }
        }

        test("a card names the quality of what isn't transcoded") {
            val direct = session.copy(method = PlaybackMethod.DIRECT, reasons = emptySet(), output = null, transcode = null)
            direct.toCard().run {
                methodLine shouldBe "Direct play · 4K HDR10"
                reasonHeading.shouldBeNull()
                details.forEach { it.sent shouldBe it.original }
            }
            direct.copy(isOptimized = true).toCard().methodLine shouldBe "Direct play · Optimized version"
            direct.copy(method = PlaybackMethod.HLS_COPY, reasons = setOf(PlaybackReason.CONTAINER)).toCard().run {
                methodLine shouldBe "Direct stream · 4K HDR10"
                reasonHeading shouldBe "Direct stream: File format"
            }
            direct
                .copy(method = null)
                .toCard()
                .methodLine
                .shouldBeNull()
        }

        test("a bandwidth limit comes before other reasons and tells both numbers") {
            val limited = session.copy(reasons = setOf(PlaybackReason.VIDEO_CODEC, PlaybackReason.BANDWIDTH_LIMIT)).toCard()
            limited.quality shouldBe "Bandwidth limit"
            limited.isOverLimit shouldBe true
            limited.reason.shouldNotBeNull() shouldEndWith "The original needs 24 Mbps, up to 8.5 Mbps is sent."
        }

        test("upright videos are named like the same ones on their side") {
            listOf(3840 to 2160, 1920 to 1080, 1920 to 800, 1280 to 720, 640 to 480).forEach { (width, height) ->
                resolutionLabel(height, width) shouldBe resolutionLabel(width, height)
            }
            resolutionLabel(1080, 1920) shouldBe "1080p"
            // The width isn't always known.
            resolutionLabel(0, 1080) shouldBe "1080p"
        }

        test("numbers are always in the same unit") {
            mbpsLabel(0) shouldBe "0 Mbps"
            mbpsLabel(12_000) shouldBe "Less than 0.1 Mbps"
            mbpsLabel(900_000) shouldBe "0.9 Mbps"
            mbpsLabel(6_000_000) shouldBe "6 Mbps"
            mbpsLabel(24_400_000) shouldBe "24 Mbps"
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

        test("the encoder is named like its hardware") {
            encoderLabel(transcode(null)).shouldBeNull()
            encoderLabel(transcode("libx264", isHardware = false)) shouldBe "CPU"
            encoderLabel(transcode("h264_qsv")) shouldBe "Hardware (Quick Sync)"
            encoderLabel(transcode("hevc_videotoolbox")) shouldBe "Hardware (VideoToolbox)"
            encoderLabel(transcode("av1_vaapi")) shouldBe "Hardware (VAAPI)"
        }

        test("every reason has a text") {
            reasonLabel(emptySet()).shouldBeNull()
            PlaybackReason.entries.forEach { reason ->
                reasonLabel(setOf(reason)).shouldNotBeNull()
                session
                    .copy(reasons = setOf(reason))
                    .toCard()
                    .reasonHeading
                    .shouldNotBeNull()
            }
            reasonLabel(setOf(PlaybackReason.AUDIO_CODEC, PlaybackReason.QUALITY)) shouldBe
                "The player doesn't support this audio codec. The quality isn't set to Original."
            hardwareStepsLabel(emptySet()).shouldBeNull()
        }
    })
