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

import anystream.models.DynamicRange
import anystream.models.SubtitleTrack
import anystream.service.stream.encoding.VideoTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.util.Locale
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

class HlsPlaylistTest :
    FunSpec({
        fun plan(
            range: DynamicRange = DynamicRange.SDR,
            frameRate: Double? = 23.976,
            copyVideo: Boolean = true,
            bitrate: Long? = 8_000_000,
        ) = StreamPlan(
            info = MediaInfo(
                formats = setOf("matroska"),
                runtime = 20.seconds,
                video = MediaInfo.VideoTrack(0, "hevc", 3840, 2160, hasBFrames = true, dynamicRange = range, frameRate = frameRate),
                audio = MediaInfo.AudioTrack(1, "aac"),
                bitrate = bitrate,
            ),
            copyVideo = copyVideo,
            copyAudio = true,
            segmentStarts = listOf(ZERO, 5.seconds, 11.seconds),
            maxBitrate = 3_000_000.takeUnless { copyVideo },
        )

        val tracks = listOf(SubtitleTrack("embedded-2", "subrip", "eng"))

        fun master(plan: StreamPlan) = createMasterPlaylist("token", plan, tracks)?.lines()?.filter(String::isNotEmpty)

        test("a subtitle has the segments of the video") {
            val lengths = Regex("#EXTINF:(.*),")

            fun lengthsOf(playlist: String) = lengths.findAll(playlist).map { it.groupValues[1] }.toList()
            val subtitles = createSubtitlePlaylist("token", plan())
            lengthsOf(subtitles) shouldBe lengthsOf(createHlsPlaylist("link", "token", plan()))
            subtitles.lines() shouldContain "#EXT-X-TARGETDURATION:9"
            subtitles.lines() shouldContain "2.vtt?token=token"
        }

        test("the stream is listed with its subtitles") {
            master(plan()) shouldBe listOf(
                "#EXTM3U",
                "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subtitles\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=NO,AUTOSELECT=NO," +
                    "FORCED=NO,URI=\"subtitles/embedded-2/playlist.m3u8?token=token\"",
                "#EXT-X-STREAM-INF:BANDWIDTH=8192000,SUBTITLES=\"subtitles\",CLOSED-CAPTIONS=NONE",
                "playlist.m3u8?token=token",
            )
            master(plan(copyVideo = false)).shouldNotBeNull()[2] shouldContain "BANDWIDTH=3192000,"
            createMasterPlaylist("token", plan(), emptyList()).shouldBeNull()
        }

        test("names are unique and can't break the playlist") {
            val titles = listOf("Say \"hi\"\n#EXT-X-ENDLIST", "Signs", "Signs", "Signs 2")
            val playlist = createMasterPlaylist(
                "token",
                plan(),
                titles.mapIndexed {
                    i,
                    title,
                    ->
                    SubtitleTrack("$i", "ass", title = title)
                },
            )
            val lines = playlist.shouldNotBeNull().lines().filter { it.startsWith("#EXT-X-MEDIA") }
            lines.map { it.substringAfter("NAME=\"").substringBefore('"') } shouldBe
                listOf("Say 'hi' #EXT-X-ENDLIST", "Signs", "Signs 2", "Signs 2 2")
        }

        test("HDR is only listed with everything that AVPlayer needs") {
            val default = Locale.getDefault()
            try {
                Locale.setDefault(Locale.GERMANY)
                master(plan(DynamicRange.HDR10)).shouldNotBeNull()[2] shouldContain ",VIDEO-RANGE=PQ,FRAME-RATE=23.976"
                master(plan(DynamicRange.HLG)).shouldNotBeNull()[2] shouldContain ",VIDEO-RANGE=HLG,FRAME-RATE=23.976"
            } finally {
                Locale.setDefault(default)
            }
            master(plan(DynamicRange.HDR10, frameRate = null)).shouldBeNull()
            master(plan(DynamicRange.DOLBY_VISION)).shouldBeNull()
            // Everything that is encoded to H.264 is SDR.
            master(plan(DynamicRange.DOLBY_VISION, copyVideo = false)).shouldNotBeNull().any { "VIDEO-RANGE" in it } shouldBe false
        }

        test("efficient codecs are listed with their details and refer to the segments") {
            fun encoded(
                target: VideoTarget,
                frameRate: Double? = 23.976,
            ) = plan(DynamicRange.HDR10, frameRate, copyVideo = false).copy(videoTarget = target)

            val hevc = master(encoded(VideoTarget.HEVC)).shouldNotBeNull()
            hevc[2] shouldContain "RESOLUTION=3840x2160,CODECS=\"hvc1.1.6.L150.B0,mp4a.40.2\",SUBTITLES=\"subtitles\""
            hevc[2] shouldNotContain "VIDEO-RANGE"
            hevc.last() shouldBe "playlist.m3u8?token=token&size=0"

            val hdr = master(encoded(VideoTarget.HEVC_HDR10)).shouldNotBeNull()
            hdr[2] shouldContain "CODECS=\"hvc1.2.4.L150.B0,"
            hdr[2] shouldContain ",VIDEO-RANGE=PQ,FRAME-RATE=23.976"
            master(encoded(VideoTarget.HEVC_HDR10, frameRate = null)).shouldBeNull()
        }
    })
