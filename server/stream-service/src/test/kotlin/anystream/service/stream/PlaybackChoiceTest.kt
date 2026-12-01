/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackReason.*
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

class PlaybackChoiceTest :
    FunSpec({
        val h264 = VideoFormat(
            codec = "h264",
            profiles = setOf("Main", "High"),
            maxLevel = 51,
            maxBitDepth = 8,
            limits = listOf(VideoLimit(1920, 1080, 60), VideoLimit(3840, 2160, 30)),
            codecTags = setOf("avc1"),
            interlaced = false,
        )
        val hevc = VideoFormat(
            codec = "hevc",
            profiles = setOf("Main", "Main 10"),
            maxLevel = 153,
            maxBitDepth = 10,
            dynamicRanges = setOf(DynamicRange.SDR, DynamicRange.HDR10),
            codecTags = setOf("hvc1"),
        )
        val aac = AudioFormat("aac", maxChannels = 6, profiles = setOf("LC"))
        val ac3 = AudioFormat("ac3")
        val client = ClientCapabilities(
            direct = listOf(
                PlayableFormat(setOf("mp4", "mkv"), listOf(h264, hevc), listOf(aac, ac3)),
                PlayableFormat(setOf("webm"), listOf(VideoFormat("vp9", setOf("Profile 0"), maxLevel = 51)), listOf(AudioFormat("opus"))),
            ),
            hls = listOf(
                PlayableFormat(setOf("ts"), listOf(h264), listOf(aac, ac3)),
                PlayableFormat(setOf("fmp4"), listOf(hevc), listOf(aac)),
            ),
        )

        val video = MediaInfo.VideoTrack(
            index = 0,
            codec = "h264",
            width = 1920,
            height = 1080,
            hasBFrames = true,
            profile = "High",
            level = 41,
            bitDepth = 8,
            frameRate = 23.976,
            codecTag = "avc1",
        )
        val hevcVideo = video.copy(codec = "hevc", profile = "Main 10", level = 150, bitDepth = 10, codecTag = "hvc1")
        val audio = MediaInfo.AudioTrack(1, "aac", channels = 2, profile = "LC")

        fun info(
            video: MediaInfo.VideoTrack? = null,
            audio: MediaInfo.AudioTrack? = null,
            container: String? = "mp4",
        ) = MediaInfo(setOf("mp4"), 10.minutes, video, audio, container = container)

        fun PlaybackChoice.method() =
            when {
                isDirect -> PlaybackMethod.DIRECT
                copyVideo && copyAudio -> PlaybackMethod.HLS_COPY
                copyVideo || copyAudio -> PlaybackMethod.HLS_PARTIAL
                else -> PlaybackMethod.HLS_FULL
            }

        fun check(
            info: MediaInfo,
            method: PlaybackMethod,
            vararg reasons: PlaybackReason,
            capabilities: ClientCapabilities = client,
        ) = withClue(info) {
            val choice = choosePlayback(info, capabilities)
            choice.method() shouldBe method
            choice.reasons shouldBe reasons.toSet()
        }

        test("files are played directly when everything matches") {
            check(info(video, audio), PlaybackMethod.DIRECT)
            check(info(video, null), PlaybackMethod.DIRECT)
            check(info(null, audio), PlaybackMethod.DIRECT)
            check(info(hevcVideo, audio, "mkv"), PlaybackMethod.DIRECT)
        }

        test("the container") {
            check(info(video, audio, "avi"), PlaybackMethod.HLS_COPY, CONTAINER)
            check(info(video, audio, null), PlaybackMethod.HLS_COPY, CONTAINER)
            // Codecs of one entry don't work in the container of another.
            check(info(video, audio, "webm"), PlaybackMethod.HLS_COPY, CONTAINER)
        }

        test("files with only sound") {
            val music = client.copy(direct = client.direct + PlayableFormat(setOf("mp3", "flac"), audio = listOf(AudioFormat("mp3"), aac)))
            val mp3 = audio.copy(codec = "mp3", profile = null)
            check(info(null, mp3, "mp3"), PlaybackMethod.DIRECT, capabilities = music)
            check(info(null, mp3, "mp3"), PlaybackMethod.HLS_PARTIAL, AUDIO_CODEC, CONTAINER)
            check(info(null, audio, "aac"), PlaybackMethod.HLS_COPY, CONTAINER, capabilities = music)
        }

        test("each mismatch of the video alone") {
            mapOf(
                video.copy(codec = "mpeg4") to VIDEO_CODEC,
                video.copy(profile = "High 10") to VIDEO_PROFILE,
                video.copy(profile = null) to VIDEO_PROFILE,
                video.copy(level = 52) to VIDEO_LEVEL,
                video.copy(level = null) to VIDEO_LEVEL,
                video.copy(bitDepth = 10) to VIDEO_BIT_DEPTH,
                video.copy(bitDepth = null) to VIDEO_BIT_DEPTH,
                video.copy(width = 4096) to VIDEO_SIZE,
                video.copy(width = null) to VIDEO_SIZE,
                video.copy(dynamicRange = DynamicRange.HLG) to VIDEO_DYNAMIC_RANGE,
                video.copy(isInterlaced = true) to VIDEO_INTERLACED,
            ).forEach { (track, reason) -> check(info(track, audio), PlaybackMethod.HLS_PARTIAL, reason) }
        }

        test("each mismatch of the audio alone") {
            mapOf(
                audio.copy(codec = "dts") to AUDIO_CODEC,
                audio.copy(profile = "HE-AAC") to AUDIO_PROFILE,
                audio.copy(channels = 8) to AUDIO_CHANNELS,
                audio.copy(channels = null) to AUDIO_CHANNELS,
            ).forEach { (track, reason) -> check(info(video, track), PlaybackMethod.HLS_PARTIAL, reason) }
        }

        test("size and frame rate have to fit the same limit") {
            check(info(video.copy(frameRate = 60.0), audio), PlaybackMethod.DIRECT)
            check(info(video.copy(frameRate = 60.4), audio), PlaybackMethod.DIRECT)
            check(info(video.copy(width = 3840, height = 2160), audio), PlaybackMethod.DIRECT)
            check(info(video.copy(width = 3840, height = 2160, frameRate = null), audio), PlaybackMethod.DIRECT)
            check(info(video.copy(width = 3840, height = 2160, frameRate = 59.94), audio), PlaybackMethod.HLS_PARTIAL, VIDEO_SIZE)
            check(info(video.copy(frameRate = 120.0), audio), PlaybackMethod.HLS_PARTIAL, VIDEO_SIZE)
        }

        test("portrait video fits like landscape video") {
            check(info(video.copy(width = 1080, height = 1920, frameRate = 60.0), audio), PlaybackMethod.DIRECT)
            check(info(video.copy(width = 1200, height = 1920, frameRate = 60.0), audio), PlaybackMethod.HLS_PARTIAL, VIDEO_SIZE)
        }

        test("a client can state more than 60 frames per second") {
            val fast = h264.copy(limits = listOf(VideoLimit(1920, 1080, 120)))
            check(
                info(video.copy(frameRate = 119.88)),
                PlaybackMethod.DIRECT,
                capabilities = ClientCapabilities(direct = listOf(PlayableFormat(setOf("mp4"), listOf(fast)))),
            )
        }

        test("codec tags matter in mp4 and mov files only") {
            val untagged = hevcVideo.copy(codecTag = "hev1")
            check(info(untagged, audio), PlaybackMethod.HLS_COPY, VIDEO_TAG)
            check(info(video.copy(codecTag = "avc3"), audio), PlaybackMethod.HLS_COPY, VIDEO_TAG)
            check(info(untagged, audio, "mkv"), PlaybackMethod.DIRECT)
        }

        test("a missing level is fine for codecs that ffprobe knows none for") {
            val opus = MediaInfo.AudioTrack(1, "opus")
            val vp9 = video.copy(codec = "vp9", profile = "Profile 0", level = null)
            check(info(vp9, opus, "webm"), PlaybackMethod.DIRECT)
        }

        test("another default audio track needs a player that can select it") {
            val second = info(video, audio.copy(position = 1))
            check(second, PlaybackMethod.HLS_COPY, AUDIO_TRACK)
            check(second, PlaybackMethod.DIRECT, capabilities = client.copy(selectsAudioTrack = true))
        }

        test("the closest format explains the mismatch") {
            val formats = listOf(
                h264.copy(profiles = setOf("Main"), maxLevel = 30),
                h264.copy(maxLevel = 40),
                hevc,
            )
            val capabilities = ClientCapabilities(
                direct = listOf(PlayableFormat(setOf("mp4"), listOf(hevc)), PlayableFormat(setOf("mp4"), formats)),
            )
            choosePlayback(info(video), capabilities).reasons shouldBe setOf(VIDEO_LEVEL, VIDEO_CODEC)
        }

        test("copied audio has to match the format of the copied video") {
            val dolby = MediaInfo.AudioTrack(1, "ac3", channels = 6)
            check(info(video, dolby, "avi"), PlaybackMethod.HLS_COPY, CONTAINER)
            check(info(hevcVideo, dolby, "avi"), PlaybackMethod.HLS_PARTIAL, CONTAINER, AUDIO_CODEC)
            // The video becomes h264 here, which supports it.
            val choice = choosePlayback(info(hevcVideo.copy(level = 180), dolby), client)
            choice.copyVideo shouldBe false
            choice.copyAudio shouldBe true
        }

        test("atmos is only copied for clients that report it") {
            val atmos = MediaInfo.AudioTrack(1, "eac3_joc", channels = 6)

            fun clientWith(vararg codecs: String) =
                ClientCapabilities(hls = listOf(PlayableFormat(setOf("ts"), listOf(h264), codecs.map { AudioFormat(it) })))
            check(info(video, atmos), PlaybackMethod.HLS_PARTIAL, AUDIO_CODEC, capabilities = clientWith("eac3"))
            check(info(video, atmos), PlaybackMethod.HLS_COPY, capabilities = clientWith("eac3", "eac3_joc"))
        }

        test("night mode changes only the audio") {
            fun choose(
                info: MediaInfo,
                failed: PlaybackMethod? = null,
            ) = choosePlayback(info, client, failed, audioMode = AudioMode.NIGHT)

            choose(info(video, audio)).run {
                method() shouldBe PlaybackMethod.HLS_PARTIAL
                copyVideo shouldBe true
                reasons shouldBe setOf(AUDIO_MODE)
            }
            choose(info(video, audio.copy(codec = "dts"))).reasons shouldBe setOf(AUDIO_MODE, AUDIO_CODEC)
            choose(info(video, null)).run {
                method() shouldBe PlaybackMethod.DIRECT
                reasons shouldBe emptySet()
            }
            choose(info(null, audio)).method() shouldBe PlaybackMethod.HLS_PARTIAL
            choose(info(video, audio), PlaybackMethod.HLS_PARTIAL).method() shouldBe PlaybackMethod.HLS_FULL
        }

        test("a failed method is not chosen again") {
            fun choose(
                info: MediaInfo,
                failed: PlaybackMethod,
            ) = choosePlayback(info, client, failed).also { (PLAYER_FAILED in it.reasons) shouldBe true }.method()

            choose(info(video, audio), PlaybackMethod.DIRECT) shouldBe PlaybackMethod.HLS_COPY
            choose(info(video, audio.copy(codec = "dts")), PlaybackMethod.DIRECT) shouldBe PlaybackMethod.HLS_PARTIAL
            listOf(PlaybackMethod.HLS_COPY, PlaybackMethod.HLS_PARTIAL, PlaybackMethod.HLS_FULL).forEach {
                choose(info(video, audio), it) shouldBe PlaybackMethod.HLS_FULL
            }
        }

        test("video that can't be cut is encoded") {
            val choice = choosePlayback(info(video, audio, "avi"), client, allowVideoCopy = false)
            choice.method() shouldBe PlaybackMethod.HLS_PARTIAL
            choice.reasons shouldBe setOf(CONTAINER, KEYFRAMES)
        }

        test("clients without capabilities get encoded streams") {
            check(info(video, audio), PlaybackMethod.HLS_FULL, VIDEO_CODEC, AUDIO_CODEC, capabilities = ClientCapabilities())
        }

        test("the encode limit keeps the frame rate, then the size") {
            fun limitFor(
                width: Int?,
                height: Int?,
                frameRate: Double?,
                vararg limits: VideoLimit,
            ): VideoLimit? {
                val format = h264.copy(limits = limits.toList().ifEmpty { null })
                return choosePlayback(
                    info(video.copy(codec = "mpeg4", width = width, height = height, frameRate = frameRate)),
                    ClientCapabilities(hls = listOf(PlayableFormat(setOf("ts"), listOf(format)))),
                ).encodeLimit
            }
            val hd = VideoLimit(1920, 1080, 60)
            val uhd = VideoLimit(3840, 2160, 30)
            limitFor(3840, 2160, 24.0, hd, uhd) shouldBe uhd
            limitFor(3840, 2160, 60.0, hd, uhd) shouldBe hd
            limitFor(3840, 2160, 240.0, hd, uhd) shouldBe hd
            limitFor(3840, 2160, 120.0, hd, VideoLimit(1280, 720, 120)) shouldBe hd
            limitFor(null, null, null, hd, uhd) shouldBe uhd
            // Slightly more than the limit is not a reason for a smaller one.
            limitFor(3840, 2160, 30.2, uhd, VideoLimit(1280, 720, 120)) shouldBe uhd
            limitFor(7680, 4320, 120.0) shouldBe VideoLimit(3840, 2160, 60)
            choosePlayback(info(video, audio, "avi"), client).encodeLimit shouldBe null
        }

        test("a subtitle that is drawn into the video") {
            fun choose(
                info: MediaInfo,
                failed: PlaybackMethod? = null,
            ) = choosePlayback(info, client, failed, burnsSubtitle = true)

            choose(info(video, audio)).run {
                method() shouldBe PlaybackMethod.HLS_PARTIAL
                copyVideo shouldBe false
                encodeLimit shouldBe VideoLimit(3840, 2160, 30)
                reasons shouldBe setOf(SUBTITLES)
            }
            // The audio is copied next to H.264, no matter what the original video allows.
            choose(info(hevcVideo, audio.copy(codec = "ac3", profile = null))).copyAudio shouldBe true
            choose(info(video, audio.copy(codec = "dts"))).run {
                method() shouldBe PlaybackMethod.HLS_FULL
                reasons shouldBe setOf(SUBTITLES, AUDIO_CODEC)
            }
            choose(info(video, audio), PlaybackMethod.HLS_PARTIAL).method() shouldBe PlaybackMethod.HLS_FULL
        }

        context("a limited bandwidth") {
            val limit = VideoQuality(1080, 5_000_000)
            val small = video.copy(bitrate = 4_500_000)
            val quietAudio = audio.copy(bitrate = 192_000)

            fun choose(
                video: MediaInfo.VideoTrack,
                audio: MediaInfo.AudioTrack,
                bitrate: Long?,
                quality: VideoQuality? = null,
            ) = choosePlayback(info(video, audio).copy(bitrate = bitrate), client, quality = quality, limit = limit)

            test("plays the original up to the limit") {
                choose(small, quietAudio, 5_000_000).isDirect shouldBe true
                choose(small, quietAudio, 5_000_000).reasons shouldBe emptySet()
            }

            test("copies what fits without the other tracks") {
                choose(small, quietAudio, 9_000_000).run {
                    method() shouldBe PlaybackMethod.HLS_COPY
                    reasons shouldBe setOf(BANDWIDTH_LIMIT)
                }
                choose(small, audio.copy(bitrate = 1_500_000), 6_100_000).run {
                    copyVideo shouldBe true
                    copyAudio shouldBe false
                }
                // The size doesn't matter.
                val uhd = small.copy(width = 3840, height = 2160)
                choose(uhd, quietAudio, 6_000_000).copyVideo shouldBe true
            }

            test("encodes everything else") {
                listOf(small.copy(bitrate = 4_700_000) to 5_100_000L, small to null, small.copy(bitrate = null) to 5_100_000L)
                    .forEach { (video, bitrate) ->
                        choose(video, quietAudio, bitrate).run {
                            isDirect shouldBe false
                            reasons shouldBe setOf(BANDWIDTH_LIMIT)
                            if (video.bitrate != 4_500_000L) copyVideo shouldBe false
                        }
                    }
                choose(small, quietAudio, 9_000_000, VideoQuality(480, 1_500_000)).run {
                    reasons shouldBe setOf(QUALITY, BANDWIDTH_LIMIT)
                    encodeLimit?.height shouldBe 480
                }
            }

            test("reduces the size of what has to be encoded anyway") {
                val uhd = small.copy(codec = "av1", width = 3840, height = 2160)
                choose(uhd, quietAudio, 4_800_000).run {
                    encodeLimit?.height shouldBe 1080
                    (BANDWIDTH_LIMIT in reasons) shouldBe false
                }
            }
        }

        context("a chosen quality") {
            val quality = VideoQuality(1080, 5_000_000)
            val large = video.copy(bitrate = 9_000_000)
            val small = video.copy(bitrate = 4_800_000)
            val quietAudio = audio.copy(bitrate = 192_000)

            fun choose(
                info: MediaInfo,
                quality: VideoQuality = VideoQuality(1080, 5_000_000),
                failed: PlaybackMethod? = null,
            ) = choosePlayback(info, client, failed, quality)

            test("encodes what doesn't fit") {
                choose(info(large, quietAudio)).run {
                    method() shouldBe PlaybackMethod.HLS_PARTIAL
                    copyAudio shouldBe true
                    reasons shouldBe setOf(QUALITY)
                }
                choose(info(small, audio.copy(bitrate = 1_500_000))).run {
                    method() shouldBe PlaybackMethod.HLS_PARTIAL
                    copyVideo shouldBe true
                    encodeLimit shouldBe null
                }
                // Other tracks of the file can be the reason that it is too large.
                choose(info(small, quietAudio)).method() shouldBe PlaybackMethod.HLS_COPY
                choose(info(small, quietAudio), VideoQuality(720, 5_000_000)).copyVideo shouldBe false
            }

            test("doesn't copy tracks of unknown bitrate") {
                choose(info(video, audio)).method() shouldBe PlaybackMethod.HLS_FULL
            }

            test("copies audio that encoding wouldn't make smaller") {
                val lowest = VideoQuality(360, 700_000)
                choose(info(large, audio.copy(bitrate = 128_000)), lowest).copyAudio shouldBe true
                choose(info(large, quietAudio), lowest).copyAudio shouldBe false
            }

            test("limits the size together with the player") {
                val uhd = large.copy(width = 3840, height = 2160)
                choose(info(uhd)).encodeLimit shouldBe VideoLimit(1920, 1080, 30)
                choose(info(uhd.copy(frameRate = 60.0)), VideoQuality(2160, 5_000_000)).encodeLimit shouldBe VideoLimit(1920, 1080, 60)
                val portraitPlayer = ClientCapabilities(
                    hls = listOf(PlayableFormat(setOf("ts"), listOf(h264.copy(limits = listOf(VideoLimit(1080, 1920, 60)))))),
                )
                choosePlayback(info(uhd), portraitPlayer, quality = VideoQuality(720, 3_000_000)).encodeLimit shouldBe
                    VideoLimit(1280, 720, 60)
            }

            test("keeps the order of the methods") {
                val copyable = info(small, quietAudio)
                choose(copyable, quality, PlaybackMethod.DIRECT).method() shouldBe PlaybackMethod.HLS_COPY
                listOf(PlaybackMethod.HLS_COPY, PlaybackMethod.HLS_PARTIAL, PlaybackMethod.HLS_FULL).forEach {
                    choose(copyable, quality, it).run {
                        method() shouldBe PlaybackMethod.HLS_FULL
                        encodeLimit shouldBe VideoLimit(1920, 1080, 30)
                        reasons shouldBe setOf(QUALITY, PLAYER_FAILED)
                    }
                }
            }
        }
    })
