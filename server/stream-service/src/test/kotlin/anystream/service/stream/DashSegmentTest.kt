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
import anystream.models.MediaLinkId
import anystream.models.PlayableFormat
import anystream.models.PlaybackSessionId
import anystream.models.StreamFormat
import anystream.models.VideoFormat
import anystream.service.stream.encoding.VideoEncoder
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.io.path.outputStream
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Checks the separate tracks of real files against the timeline of the manifest. */
@EnabledIf(FFmpegInstalled::class)
class DashSegmentTest :
    FunSpec({
        val dir = tempdir().toPath()
        val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
        val codecs = listOf("h264", "hevc", "vp9").map(::VideoFormat)
        val client = ClientCapabilities(
            dash = listOf(PlayableFormat(setOf("fmp4"), codecs, listOf("aac", "ac3", "opus").map(::AudioFormat))),
        )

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
            val picture = arrayOf("-f", "lavfi", "-i", "testsrc2=s=160x90:r=24000/1001:d=20")
            val sound = arrayOf("-f", "lavfi", "-i", "sine=d=20:r=48000")
            run("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", *picture, *sound, *options, "$file")
            return file
        }

        /** The codec and the time of the first packet, there has to be only one track. */
        fun describe(file: Path): Pair<String, Double> {
            val entries = "stream=codec_name:packet=pts_time"
            val lines = run("$FFMPEG_DIR/ffprobe", "-loglevel", "error", "-show_entries", entries, "-of", "csv", "$file").lines()
            val codec = lines.single { it.startsWith("stream,") }.split(',')[1]
            return codec to lines.filter { it.startsWith("packet,") }.minOf { it.split(',')[1].toDouble() }
        }

        suspend fun checkTracks(file: Path): StreamPlan {
            val info = probe.probeFile(file).shouldNotBeNull()
            val plan = createStreamPlan(info, client, 6.seconds, format = StreamFormat.DASH) {
                probe.findKeyframes(file, info, 6.seconds)
            }
            val expectedCodecs = mapOf(
                TrackKind.VIDEO to if (plan.copyVideo) info.video?.codec else "h264",
                TrackKind.AUDIO to if (plan.copyAudio) info.audio?.codec else "aac",
            )
            listOf(ZERO, 13.seconds).forEach { position ->
                val manager = TranscodeSessionManager(createSegmentEncoder(VideoEncoder.SOFTWARE))
                val id = PlaybackSessionId("session")
                manager.startSession(id, MediaLinkId("link"), file, dir.resolve("out"), plan, position)
                val header = readMp4Header(manager.getHeader(id, size = 0).shouldNotBeNull())
                TrackKind.entries.forEach { kind ->
                    header.findCodec(kind).shouldNotBeNull()
                    for (index in plan.segmentAt(position)..plan.lastSegment) {
                        val segment = manager.getSegment(id, size = 0, index).shouldNotBeNull()
                        val single = dir.resolve("track.mp4")
                        single.outputStream().use { output ->
                            output.write(header.keepTrack(kind).shouldNotBeNull())
                            readSegmentTrack(segment, header.findTrackId(kind).shouldNotBeNull()).writeTo(output)
                        }
                        withClue("$kind of ${file.fileName} from $position, segment $index of ${plan.segmentStarts}") {
                            val (codec, start) = describe(single)
                            codec shouldBe expectedCodecs[kind]
                            val videoStart = info.video?.start?.takeIf { index == 0 && kind == TrackKind.VIDEO }
                            val expected = (videoStart ?: plan.segmentStarts[index]).toDouble(SECONDS)
                            // Pictures begin up to a frame late, and ffprobe adds two more frames because of reordered ones.
                            start shouldBe (expected plusOrMinus if (kind == TrackKind.VIDEO) 0.15 else 0.3)
                        }
                    }
                }
                manager.stopAll()
            }
            return plan
        }

        test("copied h264 and aac") {
            val plan = checkTracks(createFile("h264.mkv", "-c:v", "libx264", "-g", "96", "-c:a", "aac"))
            (plan.copyVideo to plan.copyAudio) shouldBe (true to true)
        }

        test("copied vp9 and opus") {
            val vp9 = arrayOf("-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", "-g", "96")
            val plan = checkTracks(createFile("vp9.webm", *vp9, "-c:a", "libopus"))
            (plan.copyVideo to plan.copyAudio) shouldBe (true to true)
        }

        test("copied hevc and ac3, whose header comes with the first segment") {
            val hevc = arrayOf("-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=none:keyint=96")
            val plan = checkTracks(createFile("hevc.mkv", *hevc, "-c:a", "ac3"))
            plan.isHeaderInSegment shouldBe true
        }

        test("converted video and audio") {
            val plan = checkTracks(createFile("old.avi", "-c:v", "mpeg4", "-c:a", "libmp3lame"))
            (plan.copyVideo to plan.copyAudio) shouldBe (false to false)
        }
    })
