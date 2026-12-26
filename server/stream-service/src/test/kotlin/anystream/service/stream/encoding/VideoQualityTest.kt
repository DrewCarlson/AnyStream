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

import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.MediaInfo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeBetween
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

class VideoQualityTest :
    FunSpec({
        fun video(
            width: Int? = 1920,
            height: Int? = 1080,
            codec: String = "h264",
            bitrate: Long? = null,
        ) = MediaInfo.VideoTrack(0, codec, width, height, hasBFrames = true, frameRate = 24.0, bitrate = bitrate)

        fun info(
            video: MediaInfo.VideoTrack?,
            bitrate: Long?,
        ) = MediaInfo(setOf("matroska"), 10.minutes, video, audio = null, bitrate = bitrate)

        fun choose(
            video: MediaInfo.VideoTrack?,
            bitrate: Long?,
            height: Int,
            most: Int,
        ) = SessionQualities(info(video, bitrate), VideoQuality(height, most)).chosen

        test("qualities don't exceed the video") {
            availableQualities(1920, 800, "h264", 10_000_000).map { it.height to it.bitrate / 1_000 } shouldBe
                listOf(1080 to 8_000, 1080 to 5_000, 720 to 3_000, 480 to 1_500, 360 to 700)
            availableQualities(1440, 1080, "h264", null).first().height shouldBe 1080
            availableQualities(1080, 1920, "h264", null).first().height shouldBe 1080
            availableQualities(1280, 720, "h264", null).first().height shouldBe 720
            availableQualities(3840, 1600, "hevc", 15_000_000).first() shouldBe VideoQuality(2160, 20_000_000)
            availableQualities(320, 240, "h264", 300_000).shouldBeEmpty()
        }

        test("the default bitrate grows with size and frame rate") {
            defaultBitrate(1920, 1080, 24.0) shouldBe 8_000_000
            defaultBitrate(3840, 2160, 24.0).shouldBeBetween(20_000_000, 25_000_000)
            defaultBitrate(1920, 1080, 60.0).shouldBeBetween(12_000_000, 13_000_000)
            defaultBitrate(160, 90, null) shouldBe 500_000
        }

        test("the original is kept when it fits") {
            choose(video(), 8_700_000, 1080, 8_000_000) shouldBe null
            choose(video(1920, 1088), 5_000_000, 1080, 8_000_000) shouldBe null
            choose(video(1080, 1920), 5_000_000, 1080, 8_000_000) shouldBe null
            choose(video(1280, 720), 2_000_000, 2160, 40_000_000) shouldBe null
            SessionQualities(info(video(), 90_000_000), wanted = null).chosen shouldBe null
        }

        test("otherwise the best quality below the wanted one is chosen") {
            choose(video(), 9_000_000, 1080, 8_000_000) shouldBe VideoQuality(1080, 8_000_000)
            choose(video(3840, 1600), 15_000_000, 1080, 12_000_000) shouldBe VideoQuality(1080, 12_000_000)
            choose(video(1080, 1920), 5_000_000, 720, 3_000_000) shouldBe VideoQuality(720, 3_000_000)
        }

        test("a file between two qualities doesn't lose more than necessary") {
            choose(video(1280, 720), 10_000_000, 1080, 8_000_000) shouldBe VideoQuality(720, 8_000_000)
            choose(video(2560, 1440), 25_000_000, 2160, 20_000_000) shouldBe VideoQuality(1440, 20_000_000)
            choose(video(720, 576, "mpeg2video"), 6_000_000, 1080, 5_000_000) shouldBe VideoQuality(576, 3_600_000)
            choose(video(3840, 2160, "hevc"), 3_000_000, 1080, 8_000_000) shouldBe VideoQuality(1080, 4_800_000)
            SessionQualities(info(video(1280, 720), 10_000_000), VideoQuality(1080, 8_000_000)).available shouldBe
                listOf(VideoQuality(720, 8_000_000), VideoQuality(720, 3_000_000), VideoQuality(480, 1_500_000), VideoQuality(360, 700_000))
        }

        test("every offered quality is used when it is chosen") {
            listOf(
                info(video(codec = "hevc"), 4_000_000),
                info(video(codec = "hevc"), 8_000_000),
                info(video(codec = "av1"), 3_000_000),
                info(video(), 8_500_000),
                info(video(), null),
                info(video(3840, 1600, "hevc"), 15_000_000),
                info(video(720, 576, "mpeg2video"), 6_000_000),
                info(video(1080, 1920), 20_000_000),
            ).forEach { file ->
                val qualities = SessionQualities(file, wanted = null).available
                qualities.shouldNotBeEmpty()
                qualities.forEach {
                    SessionQualities(file, it).run {
                        chosen shouldBe it
                        available shouldBe qualities
                    }
                }
            }
        }

        test("nothing above the allowed bandwidth is offered") {
            fun qualities(
                file: MediaInfo,
                maxBitrate: Int,
                wanted: VideoQuality? = null,
            ) = SessionQualities(file, wanted, maxBitrate)

            val file = info(video(), 20_000_000)
            val best = VideoQuality(1080, 6_000_000)
            qualities(file, 6_000_000).run {
                isOriginalTooLarge shouldBe true
                chosen shouldBe null
                current shouldBe best
                available shouldBe
                    listOf(
                        best,
                        VideoQuality(1080, 5_000_000),
                        VideoQuality(720, 3_000_000),
                        VideoQuality(480, 1_500_000),
                        VideoQuality(360, 700_000),
                    )
                available.forEach { wanted ->
                    qualities(file, 6_000_000, wanted).current shouldBe wanted
                    qualities(file, 6_000_000, wanted).available shouldBe available
                }
            }
            // More than is allowed, or than the file has.
            qualities(file, 6_000_000, VideoQuality(1080, 12_000_000)).current shouldBe best
            qualities(file, 6_000_000, VideoQuality(2160, 40_000_000)).current shouldBe best
            // The picture gets smaller with the bandwidth.
            listOf(1_000_000 to 360, 2_000_000 to 480, 4_000_000 to 720, 19_000_000 to 1080).forEach { (bitrate, height) ->
                qualities(file, bitrate).current shouldBe VideoQuality(height, bitrate)
            }
        }

        test("an original of unknown bitrate or size is too large") {
            listOf(info(video(), null), info(video(width = null), null), info(video(height = null), 9_000_000)).forEach {
                SessionQualities(it, wanted = null, maxBitrate = 8_000_000).run {
                    isOriginalTooLarge shouldBe true
                    current shouldBe VideoQuality(1080, 8_000_000)
                    available.first() shouldBe current
                }
            }
            SessionQualities(info(null, null), wanted = null, maxBitrate = 8_000_000).isOriginalTooLarge shouldBe false
        }

        test("an original within the limit is still offered") {
            SessionQualities(info(video(codec = "hevc"), 6_000_000), VideoQuality(720, 40_000_000), maxBitrate = 6_000_000).run {
                isOriginalTooLarge shouldBe false
                chosen shouldBe VideoQuality(720, 6_000_000)
                available.maxOf { it.bitrate } shouldBe 6_000_000
            }
            SessionQualities(info(video(), 6_000_000), wanted = null, maxBitrate = 6_000_000).current shouldBe null
        }

        test("the lowest quality is chosen when all exceed the wanted one") {
            choose(video(), 9_000_000, 240, 300_000) shouldBe VideoQuality(360, 700_000)
            choose(video(320, 240), 600_000, 240, 300_000) shouldBe null
        }

        test("an unknown bitrate counts as the usual one") {
            choose(video(), null, 1080, 8_000_000) shouldBe null
            choose(video(), null, 1080, 5_000_000) shouldBe VideoQuality(1080, 5_000_000)
        }

        test("only video of known size has qualities") {
            listOf(null, video(width = null), video(height = null)).forEach {
                val qualities = SessionQualities(info(it, 9_000_000), VideoQuality(360, 700_000))
                qualities.available.shouldBeEmpty()
                qualities.chosen shouldBe null
                qualities.original shouldBe null
            }
        }

        test("the original is described by its box") {
            fun original(
                width: Int,
                height: Int,
            ) = SessionQualities(info(video(width, height), 9_000_000), null).original?.height
            listOf(1920 to 800, 1440 to 1080, 1080 to 1920, 1920 to 1088, 1998 to 1080).forEach { (width, height) ->
                original(width, height) shouldBe 1080
            }
            original(3840, 1600) shouldBe 2160
            original(720, 576) shouldBe 576
            SessionQualities(info(video(), 5_000_000_000), null).original?.bitrate shouldBe Int.MAX_VALUE
            SessionQualities(info(video(), null), null).original shouldBe null
        }

        test("the bitrate without a chosen quality depends on the result and the source") {
            val limit = VideoLimit(1920, 1080, 60)
            usefulBitrate(video(3840, 2160, bitrate = 60_000_000), limit) shouldBe 8_000_000
            usefulBitrate(video(bitrate = 2_000_000), limit) shouldBe 4_000_000
            usefulBitrate(video(codec = "hevc", bitrate = 2_000_000), limit) shouldBe 6_400_000
            usefulBitrate(video(bitrate = 50_000), limit) shouldBe 500_000
            usefulBitrate(video(null, null), limit) shouldBe 8_000_000
            usefulBitrate(video().copy(frameRate = 240.0), limit) shouldBe defaultBitrate(1920, 1080, 60.0)
            // The black bars are added again.
            val subtitle = ImageSubtitle(3, FrameSize(1920, 1080))
            usefulBitrate(video(1920, 800), limit, subtitle) shouldBe 8_000_000
            usefulBitrate(video(3840, 1600), limit, subtitle) shouldBe 8_000_000
            usefulBitrate(video(1920, 800, bitrate = 2_000_000), limit, subtitle) shouldBe 4_000_000
        }
    })
