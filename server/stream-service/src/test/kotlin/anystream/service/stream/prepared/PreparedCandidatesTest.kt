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
package anystream.service.stream.prepared

import anystream.models.DynamicRange
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.MediaInfo
import anystream.service.stream.StreamPlan
import anystream.service.stream.encoding.VideoTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes

class PreparedCandidatesTest :
    FunSpec({
        fun info(
            width: Int,
            height: Int,
            bitrate: Long,
        ) = MediaInfo(
            formats = setOf("mp4"),
            runtime = 100.minutes,
            video = MediaInfo.VideoTrack(0, "h264", width, height, hasBFrames = true, dynamicRange = DynamicRange.SDR, bitrate = bitrate),
            audio = null,
            bitrate = bitrate,
        )

        val fullHd = PreparedCandidate(Path.of("1080"), info(1920, 800, 6_000_000), VideoQuality(1080, 8_000_000))
        val lowFullHd = PreparedCandidate(Path.of("1080-low"), info(1920, 800, 3_900_000), VideoQuality(1080, 5_000_000))
        val small = PreparedCandidate(Path.of("720"), info(1280, 534, 2_400_000), VideoQuality(720, 3_000_000))
        val all = listOf(small, lowFullHd, fullHd)

        fun live(
            limit: VideoLimit?,
            maxBitrate: Int,
        ) = StreamPlan(
            info = info(3840, 1600, 50_000_000),
            copyVideo = false,
            copyAudio = true,
            segmentStarts = listOf(ZERO),
            encodeLimit = limit,
            maxBitrate = maxBitrate,
        )

        test("Full HD is enough without a choice, but not less") {
            findBestPrepared(all, live(null, 22_000_000), wanted = null, acceptsLess = false) shouldBe listOf(fullHd, lowFullHd)
            findBestPrepared(listOf(small), live(null, 22_000_000), wanted = null, acceptsLess = false).shouldBeEmpty()
            findBestPrepared(listOf(small), live(null, 22_000_000), wanted = null, acceptsLess = true) shouldBe listOf(small)
        }

        test("devices with small screens accept small versions") {
            findBestPrepared(all, live(VideoLimit(1280, 720, 60), 5_000_000), wanted = null, acceptsLess = false) shouldBe
                listOf(fullHd, lowFullHd, small)
        }

        test("a chosen quality is the most, and hardly anything less is taken") {
            fun find(quality: VideoQuality) =
                findBestPrepared(
                    all,
                    live(VideoLimit(quality.width, quality.height, 60), quality.bitrate),
                    wanted = quality,
                    acceptsLess = false,
                )
            find(VideoQuality(2160, 20_000_000)).shouldBeEmpty()
            find(VideoQuality(1080, 12_000_000)) shouldBe listOf(fullHd)
            find(VideoQuality(1080, 5_000_000)) shouldBe listOf(lowFullHd)
            find(VideoQuality(720, 3_000_000)) shouldBe listOf(small)
            find(VideoQuality(480, 1_500_000)).shouldBeEmpty()
        }

        test("a better codec needs less for the same picture, and HDR is only given up when nothing else plays") {
            val quality = VideoQuality(1080, 12_000_000)

            fun find(
                target: VideoTarget,
                acceptsLess: Boolean = false,
            ) = findBestPrepared(
                all,
                live(VideoLimit(1920, 1080, 60), target.bitrateFor(quality.bitrate)).copy(videoTarget = target),
                wanted = quality,
                acceptsLess = acceptsLess,
            )
            find(VideoTarget.HEVC) shouldBe listOf(fullHd)
            find(VideoTarget.AV1) shouldBe listOf(fullHd)
            find(VideoTarget.HEVC_HDR10).shouldBeEmpty()
            find(VideoTarget.HEVC_HDR10, acceptsLess = true) shouldBe listOf(fullHd, lowFullHd, small)
        }
    })
