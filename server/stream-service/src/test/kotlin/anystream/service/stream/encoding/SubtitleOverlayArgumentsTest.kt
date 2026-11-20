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
import anystream.service.stream.MediaInfo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import kotlin.time.Duration.Companion.seconds

class SubtitleOverlayArgumentsTest :
    FunSpec({
        val bluray = FrameSize(1920, 1080)
        val pal = FrameSize(720, 576)

        fun video(
            width: Int,
            height: Int,
            pixelAspect: Double = 1.0,
            rotation: Int = 0,
        ) = MediaInfo.VideoTrack(0, "h264", width, height, hasBFrames = true, rotation = rotation, pixelAspect = pixelAspect)

        fun overlay(
            video: MediaInfo.VideoTrack,
            canvas: FrameSize = bluray,
            limit: VideoLimit? = null,
            filters: List<String> = emptyList(),
            encoder: VideoEncoder = VideoEncoder.SOFTWARE,
        ) = createSubtitleOverlay(video, null, ImageSubtitle(3, canvas), filters, encoder.inputFilter, limit, 100.seconds)

        test("the encoded video has the shape of the screen the subtitles were made for") {
            overlay(video(1920, 1080)).size shouldBe bluray
            overlay(video(1920, 1080)).filterComplex shouldStartWith "[1:3]"
            overlay(video(1916, 1076)).size shouldBe FrameSize(1916, 1076)
            overlay(video(1920, 800)).size shouldBe bluray
            overlay(video(1440, 1080)).size shouldBe bluray
            overlay(video(1440, 1080, pixelAspect = 4 / 3.0)).size shouldBe FrameSize(1440, 1080)
            overlay(video(3840, 1600)).size shouldBe FrameSize(3840, 2160)
            overlay(video(720, 576, pixelAspect = 64 / 45.0)).size shouldBe pal
        }

        test("DVD subtitles are stretched like the video") {
            overlay(video(720, 576, pixelAspect = 64 / 45.0), pal).size shouldBe pal
            overlay(video(720, 576, pixelAspect = 16 / 15.0), pal).size shouldBe pal
            overlay(video(720, 432, pixelAspect = 64 / 45.0), pal).size shouldBe pal
            overlay(video(1280, 544), pal).size shouldBe FrameSize(1280, 720)
            overlay(video(960, 720), pal).size shouldBe FrameSize(960, 720)
            overlay(video(1920, 1080), pal).size shouldBe bluray
            overlay(video(1440, 1080, pixelAspect = 4 / 3.0), pal).size shouldBe FrameSize(1440, 1080)
        }

        test("recordings with fewer columns still fill the screen") {
            val ntsc = FrameSize(720, 480)

            fun sizeOf(
                width: Int,
                height: Int,
                pixelAspect: Double,
                canvas: FrameSize = pal,
            ) = overlay(video(width, height, pixelAspect), canvas).size

            sizeOf(544, 576, 32 / 17.0) shouldBe FrameSize(544, 576)
            sizeOf(544, 576, 24 / 17.0) shouldBe FrameSize(544, 576)
            sizeOf(480, 576, 32 / 15.0) shouldBe FrameSize(480, 576)
            sizeOf(352, 576, 32 / 11.0) shouldBe FrameSize(352, 576)
            sizeOf(352, 480, 80 / 33.0, ntsc) shouldBe FrameSize(352, 480)
            sizeOf(544, 432, 32 / 17.0) shouldBe FrameSize(544, 576)
            // Half of 704x576, which misses 8 columns at both sides of the disc.
            sizeOf(704, 576, 16 / 11.0) shouldBe pal
            sizeOf(352, 288, 16 / 11.0) shouldBe FrameSize(360, 288)
            // The bars at the sides were cropped.
            sizeOf(540, 576, 64 / 45.0) shouldBe pal
            // Not a recording, its pixels are almost square.
            sizeOf(480, 360, 1.01).height shouldBeLessThan 400
        }

        test("the result fits into the limit") {
            overlay(video(1920, 800), limit = VideoLimit(1280, 720, 30)).size shouldBe FrameSize(1280, 720)
            overlay(video(1920, 800), limit = VideoLimit(1280, 536, 30)).size shouldBe FrameSize(952, 536)
            overlay(video(720, 304, pixelAspect = 64 / 45.0), pal, VideoLimit(854, 480, 30)).size shouldBe FrameSize(600, 480)
        }

        test("pictures are drawn after the other filters and before the encoder") {
            val filters = overlay(
                video(3840, 1600),
                limit = VideoLimit(1920, 1080, 30),
                filters = listOf("bwdif", "scale=1920:800", "tonemap"),
                encoder = VideoEncoder.VAAPI,
            ).filterComplex
            filters shouldStartWith "[0:0]bwdif,scale=1920:800,tonemap,pad=1920:1080:(ow-iw)/2:(oh-ih)/2[main];[1:3]"
            filters shouldEndWith "[main][subtitles]overlay=repeatlast=0,format=nv12,hwupload[video]"
        }

        test("subtitles are read from earlier than the video") {
            overlay(video(1920, 1080)).inputArguments shouldBe listOf("-ss", "70.000", "-canvas_size", "1920x1080")
            createSubtitleOverlay(video(1920, 1080), null, ImageSubtitle(3, bluray), emptyList(), "null", null, 30.seconds)
                .inputArguments shouldBe listOf("-canvas_size", "1920x1080")
        }

        test("the canvas is read from the packets") {
            val pgs = parseHexDump("\n00000000: 1600 0b07 8004 3810 0003 0000 0000 1700  ......8.........\n00000010: 0a01  ..\n")
            pgs.size shouldBe 18
            parseCanvas("hdmv_pgs_subtitle", pgs) shouldBe bluray
            parseCanvas("hdmv_pgs_subtitle", byteArrayOf(0x17, 0, 1, 0, 0, 0, 0)) shouldBe null
            // Another segment comes before the size of the display.
            val dvb = parseHexDump("00000000: 0f10 0001 0002 0100 0f14 0001 0005 0007  ................\n00000010: 7f04 37  ..7\n")
            parseCanvas("dvb_subtitle", dvb) shouldBe bluray
            parseCanvas("dvb_subtitle", dvb.copyOf(8)) shouldBe null
        }
    })
