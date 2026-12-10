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
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackRequest
import anystream.models.StreamFormat
import anystream.models.VideoFormat
import anystream.models.VideoQuality
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class StreamFormatsTest :
    FunSpec({
        /** Like a browser: HLS only with what its playlists describe. */
        val client = ClientCapabilities(
            hls = listOf(PlayableFormat(setOf("ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac")))),
            dash = listOf(
                PlayableFormat(
                    containers = setOf("fmp4"),
                    video = listOf("h264", "hevc", "vp9", "av1").map(::VideoFormat),
                    audio = listOf("aac", "ac3", "opus", "flac").map(::AudioFormat),
                ),
            ),
        )

        fun infoOf(
            video: String?,
            audio: String,
        ) = MediaInfo(
            formats = setOf("matroska"),
            runtime = 10.minutes,
            video = video?.let { MediaInfo.VideoTrack(0, it, 1920, 1080, hasBFrames = false, frameRate = 24.0, bitrate = 20_000_000) },
            audio = MediaInfo.AudioTrack(1, audio, channels = 2, profile = "LC", bitrate = 128_000),
            container = "mkv",
            bitrate = 20_128_000,
        )

        fun choose(
            info: MediaInfo,
            format: StreamFormat,
        ) = choosePlayback(info, client, format = format)

        test("DASH keeps tracks that HLS can't deliver to the player") {
            fun keepsMore(
                video: String,
                audio: String,
            ) = infoOf(video, audio).let { choose(it, StreamFormat.DASH).keepsMoreThan(choose(it, StreamFormat.HLS)) }
            listOf("hevc", "vp9", "av1").forEach { video -> keepsMore(video, "dts") shouldBe true }
            keepsMore("h264", "opus") shouldBe true
            // It brings nothing when both keep the same, or when the video is encoded anyway.
            keepsMore("h264", "aac") shouldBe false
            keepsMore("h264", "dts") shouldBe false
            keepsMore("mpeg4", "opus") shouldBe false
        }

        test("audio that not every player can read from mp4 segments is encoded") {
            choose(infoOf("vp9", "flac"), StreamFormat.DASH).run {
                copyVideo shouldBe true
                copyAudio shouldBe false
                reasons shouldBe setOf(PlaybackReason.AUDIO_CODEC)
            }
        }

        test("the player can ask for a format that it supports") {
            val film = infoOf("h264", "aac")
            PlaybackRequest(capabilities = client).findStreamFormat(film) shouldBe null
            StreamFormat.entries.forEach { format ->
                PlaybackRequest(capabilities = client, streamFormat = format).findStreamFormat(film) shouldBe format
            }
            val onlyHls = client.copy(dash = emptyList())
            PlaybackRequest(capabilities = onlyHls, streamFormat = StreamFormat.DASH).findStreamFormat(film) shouldBe StreamFormat.HLS
            PlaybackRequest(streamFormat = StreamFormat.DASH).findStreamFormat(film) shouldBe StreamFormat.HLS
            PlaybackRequest(capabilities = client, streamFormat = StreamFormat.DASH).findStreamFormat(infoOf(null, "aac")) shouldBe
                StreamFormat.HLS
        }

        test("all DASH segments are mp4") {
            suspend fun planOf(
                info: MediaInfo,
                format: StreamFormat,
            ) = createStreamPlan(info, client, 6.seconds, format = format) { List(100) { (it * 6).seconds } }

            planOf(infoOf("h264", "aac"), StreamFormat.HLS).run { isFmp4 to method } shouldBe (false to PlaybackMethod.HLS_COPY)
            planOf(infoOf("h264", "aac"), StreamFormat.DASH).run { isFmp4 to method } shouldBe (true to PlaybackMethod.HLS_COPY)
            planOf(infoOf("mpeg4", "mp3"), StreamFormat.DASH).run { isFmp4 to method } shouldBe (true to PlaybackMethod.HLS_FULL)
            // It isn't known where this audio starts and ends.
            planOf(infoOf("h264", "ac3"), StreamFormat.DASH).copyAudio shouldBe false
        }

        test("better codecs are encoded in both formats") {
            val hardware = listOf(EfficientEncoder(VideoTarget.HEVC, VideoEncoder.NVENC, pixelRate = 1e9))
            choosePlayback(infoOf("mpeg4", "aac"), client, encoders = hardware, format = StreamFormat.DASH).videoTarget shouldBe
                VideoTarget.HEVC
            choosePlayback(infoOf("mpeg4", "aac"), client, encoders = hardware).videoTarget shouldBe VideoTarget.H264
        }

        test("automatic quality has the same sizes in both formats") {
            fun plansOf(
                info: MediaInfo,
                format: StreamFormat,
            ): List<StreamPlan> {
                val sizes = chooseSizes(info, client, ceiling = null, format = format)
                return createSizePlans(info, client, sizes, 6.seconds, null, null, null, format = format)
            }
            val film = infoOf("h264", "aac")
            val dash = plansOf(film, StreamFormat.DASH)
            dash.map { VideoQuality(it.encodeLimit?.height ?: 0, it.maxBitrate ?: 0) } shouldBe
                plansOf(film, StreamFormat.HLS).map { VideoQuality(it.encodeLimit?.height ?: 0, it.maxBitrate ?: 0) }
            dash.map { it.segmentStarts }.toSet().size shouldBe 1
            dash.filterNot { it.isFmp4 && it.copyAudio }.shouldBeEmpty()
            plansOf(infoOf("h264", "ac3"), StreamFormat.DASH).none { it.copyAudio } shouldBe true
        }
    })
