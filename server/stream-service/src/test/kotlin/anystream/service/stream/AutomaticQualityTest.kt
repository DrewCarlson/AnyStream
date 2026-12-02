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
import anystream.models.MediaLinkId
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackSessionId
import anystream.models.SubtitleTrack
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.encoding.EncoderDetector
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private val HLS = ClientCapabilities(hls = listOf(PlayableFormat(setOf("ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac")))))

private fun VideoQuality.short() = "$height@${bitrate / 1000}"

class AutomaticQualityTest :
    FunSpec({
        fun infoOf(
            width: Int = 1920,
            height: Int = 1080,
            bitrate: Long? = 20_000_000,
            dynamicRange: DynamicRange = DynamicRange.SDR,
            audio: MediaInfo.AudioTrack = MediaInfo.AudioTrack(1, "aac", profile = "LC", channels = 2, bitrate = 128_000),
        ) = MediaInfo(
            formats = setOf("matroska"),
            runtime = 60.seconds,
            video = MediaInfo.VideoTrack(
                index = 0,
                codec = "h264",
                width = width,
                height = height,
                hasBFrames = true,
                frameRate = 24.0,
                bitrate = bitrate,
                dynamicRange = dynamicRange,
            ),
            audio = audio,
            bitrate = bitrate,
        )

        fun sizesOf(
            info: MediaInfo,
            ceiling: VideoQuality? = null,
            client: ClientCapabilities = HLS,
            limit: VideoQuality? = null,
        ) = chooseSizes(info, client, ceiling, limit).map(VideoQuality::short)

        fun plansOf(
            info: MediaInfo,
            ceiling: VideoQuality? = null,
            client: ClientCapabilities = HLS,
            limit: VideoQuality? = null,
        ) = createSizePlans(info, client, chooseSizes(info, client, ceiling, limit), 6.seconds, null, null, null, limit)

        test("4K is only offered when the user allows it") {
            val uhd = infoOf(3840, 2160, 60_000_000)
            sizesOf(uhd) shouldBe listOf("1080@8000", "1080@5000", "720@3000", "480@1500", "360@700")
            sizesOf(uhd, VideoQuality(2160, 20_000_000)) shouldBe
                listOf("2160@20000", "1080@8000", "1080@5000", "720@3000", "480@1500", "360@700")
        }

        test("no size is larger than the file, the ceiling or what the player can show") {
            sizesOf(infoOf(1280, 536, 2_000_000)) shouldBe listOf("720@3490", "480@1500", "360@700")
            sizesOf(infoOf(bitrate = 1_000_000)) shouldBe listOf("1080@2000", "360@700")
            sizesOf(infoOf(), VideoQuality(720, 3_000_000)) shouldBe listOf("720@3000", "480@1500", "360@700")
            val small = ClientCapabilities(
                hls = listOf(PlayableFormat(setOf("ts"), listOf(VideoFormat("h264", limits = listOf(VideoLimit(1280, 720, 30)))))),
            )
            sizesOf(infoOf(), client = small).first() shouldBe "720@4354"
        }

        test("there has to be something to choose from") {
            sizesOf(infoOf(), VideoQuality(360, 700_000)).shouldBeEmpty()
            sizesOf(infoOf(480, 270, 300_000)).shouldBeEmpty()
            sizesOf(infoOf().copy(video = null)).shouldBeEmpty()
        }

        test("no size needs more than the user may use") {
            val limit = VideoQuality(720, 4_000_000)
            sizesOf(infoOf(), limit = limit) shouldBe listOf("720@3444", "480@1500", "360@700")
            sizesOf(infoOf(), VideoQuality(2160, 20_000_000), limit = limit).first() shouldBe "720@3444"
            sizesOf(infoOf(), limit = VideoQuality(360, 1_000_000)).shouldBeEmpty()

            val surround = infoOf(audio = MediaInfo.AudioTrack(1, "ac3", channels = 6, bitrate = 640_000))
            val hearsSurround = HLS.copy(outputChannels = 6)
            (plansOf(infoOf(), limit = limit) + plansOf(surround, client = hearsSurround, limit = limit)).forEach {
                it.bandwidth shouldBeLessThanOrEqualTo limit.bitrate
                it.reasons.contains(PlaybackReason.BANDWIDTH_LIMIT) shouldBe true
            }
        }

        test("all sizes have the same segments and audio") {
            val plans = plansOf(infoOf())
            plans.map { it.segmentStarts to it.copyAudio }.toSet().size shouldBe 1
            plans.all { it.copyAudio && !it.copyVideo } shouldBe true
            plans.first().reasons shouldBe setOf(PlaybackReason.QUALITY)
            plans.first().method shouldBe PlaybackMethod.HLS_PARTIAL
            plans.map { it.encodeLimit?.height to it.maxBitrate } shouldBe
                listOf(1080 to 8_000_000, 1080 to 5_000_000, 720 to 3_000_000, 480 to 1_500_000, 360 to 700_000)

            // It would be the largest part of the smallest size.
            val surround = MediaInfo.AudioTrack(1, "ac3", channels = 6, bitrate = 640_000)
            val client = HLS.copy(
                hls = HLS.hls.map { it.copy(audio = listOf(AudioFormat("aac"), AudioFormat("ac3"))) },
                outputChannels = 6,
            )
            plansOf(infoOf(audio = surround), client = client).forEach {
                it.copyAudio shouldBe false
                it.audioOutput.channels shouldBe 6
            }
        }

        test("playback starts with what fits the bandwidth") {
            val plans = plansOf(infoOf())
            plans.findStart(null).maxBitrate shouldBe 3_000_000
            plans.findStart(100_000_000).maxBitrate shouldBe 8_000_000
            plans.findStart(1).maxBitrate shouldBe 700_000
        }

        test("the master playlist describes every size and begins with the first to play") {
            val plans = plansOf(infoOf(1920, 804))
            createMasterPlaylist("token", plans, plans[1]) shouldBe
                """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=3440800,RESOLUTION=1280x536,CODECS="avc1.4d401f,mp4a.40.2",CLOSED-CAPTIONS=NONE
                playlist.m3u8?token=token&size=1
                #EXT-X-STREAM-INF:BANDWIDTH=7193524,RESOLUTION=1920x804,CODECS="avc1.4d4028,mp4a.40.2",CLOSED-CAPTIONS=NONE
                playlist.m3u8?token=token&size=0
                #EXT-X-STREAM-INF:BANDWIDTH=1790800,RESOLUTION=854x358,CODECS="avc1.4d401f,mp4a.40.2",CLOSED-CAPTIONS=NONE
                playlist.m3u8?token=token&size=2
                #EXT-X-STREAM-INF:BANDWIDTH=910800,RESOLUTION=640x268,CODECS="avc1.4d401f,mp4a.40.2",CLOSED-CAPTIONS=NONE
                playlist.m3u8?token=token&size=3

                """.trimIndent()
        }

        test("subtitles are listed for every size") {
            val plans = plansOf(infoOf())
            val lines = createMasterPlaylist("token", plans, plans.first(), listOf(SubtitleTrack("a", "subrip"))).trim().lines()
            lines.single { it.startsWith("#EXT-X-MEDIA") } shouldContain "URI=\"subtitles/a/playlist.m3u8?token=token\""
            lines.filter { it.startsWith("#EXT-X-STREAM-INF") }.run {
                size shouldBe plans.size
                forEach { it shouldEndWith ",SUBTITLES=\"subtitles\"" }
            }
        }

        test("audio that can't be named exactly is left to the player") {
            val audio = MediaInfo.AudioTrack(1, "aac", profile = "HE-AAC", channels = 2, bitrate = 64_000)
            val plans = plansOf(infoOf(audio = audio))
            plans.first().copyAudio shouldBe true
            createMasterPlaylist("token", plans, plans.first()).contains("CODECS") shouldBe false
        }
    })

/** Plays real files and changes the size after every few segments. */
@EnabledIf(FFmpegInstalled::class)
class SizeChangeTest :
    FunSpec({
        val dir = tempdir().toPath()
        val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }

        fun run(vararg command: String): String {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            return output
        }

        fun createFile(
            name: String,
            vararg options: String,
        ): Path {
            val file = dir.resolve(name)
            val inputs = "-f lavfi -i testsrc2=s=1280x720:r=24000/1001:d=50 -f lavfi -i sine=d=50".split(" ")
            run("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", *inputs.toTypedArray(), *options, "$file")
            return file
        }

        /** The values of [entries], one line for each. */
        fun describe(
            file: Path,
            type: String,
            entries: String,
        ): String =
            run(
                "$FFMPEG_DIR/ffprobe",
                *"-loglevel quiet -select_streams $type -show_entries $entries -of csv=p=0".split(" ").toTypedArray(),
                "$file",
            )

        /** The first time and the end of the last frame of [type]. */
        fun Path.times(type: String): ClosedFloatingPointRange<Double> {
            val times = describe(this, type, "packet=pts_time,duration_time").lines().mapNotNull { line ->
                val values = line.split(",").mapNotNull(String::toDoubleOrNull)
                values.firstOrNull()?.let { it - 1.4 to it - 1.4 + (values.getOrNull(1) ?: 0.0) }
            }
            return times.minOf { it.first }..times.maxOf { it.second }
        }

        val x264 = arrayOf("-c:v", "libx264", "-preset", "ultrafast", "-g", "250")
        val x265 = arrayOf("-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=none", "-pix_fmt", "yuv420p10le")
        val hdr = "-color_primaries bt2020 -color_trc smpte2084 -colorspace bt2020nc".split(" ").toTypedArray()
        listOf(
            "copied audio in mkv" to { createFile("a.mkv", *x264, "-c:a", "aac", "-b:a", "96k") },
            "copied audio in mp4" to { createFile("a.mp4", *x264, "-c:a", "aac", "-b:a", "96k") },
            "encoded audio" to { createFile("b.mkv", *x264, "-c:a", "flac") },
            "a transport stream" to { createFile("c.ts", *x264, "-c:a", "aac") },
            "HDR" to { createFile("d.mkv", *x265, *hdr, "-c:a", "flac") },
        ).forEach { (name, create) ->
            test("segments of different sizes fit together with $name") {
                val file = create()
                val info = probe.probeFile(file).shouldNotBeNull()
                val plans = createSizePlans(info, HLS, chooseSizes(info, HLS, null), 6.seconds, null, null, null)
                val frameTime = 1001 / 24000.0
                EncoderDetector(FFMPEG_DIR!!.resolve("ffmpeg")).findEncoders().forEach { encoder ->
                    val manager = TranscodeSessionManager(createSegmentEncoder(encoder))
                    val id = PlaybackSessionId("session")
                    try {
                        manager.startSession(id, MediaLinkId("link"), file, dir.resolve("out"), plans[1], 0.seconds, sizes = plans)
                        val sizes = List(plans.first().segmentStarts.size) { (it / 2 + 1) % plans.size }
                        val segments = sizes.mapIndexed { index, size ->
                            manager.getFilePathForSegment(id, "link-s$size-$index.ts").shouldNotBeNull()
                        }
                        withClue("$encoder") {
                            val video = segments.map { it.times("v") }
                            video.zip(plans.first().segmentStarts).forEach { (times, start) ->
                                times.start shouldBe (start.toDouble(SECONDS) plusOrMinus frameTime * 1.5)
                            }
                            // With such a frame rate, another encoder can begin with the frame that the one before ended with.
                            video.zipWithNext { a, b -> b.start - a.endInclusive }.forEach { it shouldBe (0.0 plusOrMinus frameTime * 1.5) }
                            // Players drop what they get twice, a hole would be heard.
                            segments.map { it.times("a") }.zipWithNext { a, b -> b.start - a.endInclusive }.forEach {
                                it shouldBeLessThanOrEqualTo 0.001
                                it shouldBeGreaterThanOrEqualTo -0.08
                            }
                            segments.zip(sizes).forEach { (segment, size) ->
                                // Streams of transport streams are listed twice.
                                val (width, height, level) = describe(segment, "v", "stream=width,height,level")
                                    .lines()
                                    .first(String::isNotBlank)
                                    .trim(',')
                                    .split(",")
                                    .map(String::toInt)
                                val description = createMasterPlaylist("t", plans, plans[size]).lines()[1]
                                description.contains("RESOLUTION=${width}x$height,") shouldBe true
                                val named = Regex("avc1\\.4d40(..)").find(description).shouldNotBeNull().groupValues[1]
                                level shouldBeLessThanOrEqualTo named.toInt(16)
                            }
                        }
                    } finally {
                        manager.stopAll()
                    }
                }
            }
        }
    })
