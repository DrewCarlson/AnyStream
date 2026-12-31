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

import anystream.models.DynamicRange
import anystream.models.MediaLinkId
import anystream.models.PlaybackSessionId
import anystream.models.VideoLimit
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.FFmpegSegmentEncoder
import anystream.service.stream.KillableFFmpeg
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.StreamPlan
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.service.stream.planSegments
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Encodes real files to HEVC and AV1, with nothing to do on computers without the hardware. */
@EnabledIf(FFmpegInstalled::class)
class EfficientEncodingTest :
    FunSpec({
        val dir = tempdir().toPath()
        val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
        val ffmpeg = FFMPEG_DIR!!.resolve("ffmpeg")

        fun run(command: List<String>): List<String> {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            return output.lines().filter { it.isNotBlank() }
        }

        fun probeVideo(
            file: Path,
            entries: String,
        ) = run("$FFMPEG_DIR/ffprobe -v error -select_streams v -of csv=p=0 -show_entries $entries $file".split(" "))

        fun createSource(isHdr: Boolean): Path {
            val file = dir.resolve(if (isHdr) "hdr.mkv" else "sdr.mkv")
            val codec = if (isHdr) {
                "-c:v libx265 -preset ultrafast -x265-params log-level=none -pix_fmt yuv420p10le " +
                    "-color_primaries bt2020 -color_trc smpte2084 -colorspace bt2020nc"
            } else {
                "-c:v libx264 -preset ultrafast"
            }
            val input = "-y -loglevel error -f lavfi -i testsrc2=s=640x360:r=24:d=20 -f lavfi -i sine=d=20"
            run(listOf("$ffmpeg") + "$input $codec -c:a aac $file".split(" "))
            return file
        }

        test("server configuration can disable efficient output") {
            EncoderDetector(ffmpeg).run {
                detectCapabilities()
                HardwareConversions(this, allowsEfficientCodecs = false).findEfficientEncoders().shouldBeEmpty()
            }
        }

        test("segments start with a keyframe at the right time, also after seeking") {
            val detector = EncoderDetector(ffmpeg)
            detector.detectCapabilities()
            val conversions = HardwareConversions(detector)
            conversions.findEfficientEncoders().forEach { (target, encoder) ->
                val isHdr = target.dynamicRange == DynamicRange.HDR10
                val file = createSource(isHdr)
                val info = probe.probeFile(file).shouldNotBeNull()
                val plan = StreamPlan(
                    info = info,
                    copyVideo = false,
                    copyAudio = false,
                    segmentStarts = planSegments(info, 6.seconds),
                    encodeLimit = VideoLimit(1280, 720, 60),
                    videoTarget = target,
                )
                listOf(0, 2).forEach { first ->
                    val manager = TranscodeSessionManager(FFmpegSegmentEncoder({ KillableFFmpeg(ffmpeg) }, conversions))
                    val id = PlaybackSessionId("session")
                    try {
                        manager.startSession(id, MediaLinkId("link"), file, dir.resolve("out"), plan, plan.segmentStarts[first])
                        manager.getSession(id)?.videoEncoder shouldBe encoder.codecFor(target)
                        val header = manager.getFilePathForSegment(id, "link-init.mp4").shouldNotBeNull().readBytes()
                        (first..plan.lastSegment).forEach { index ->
                            val segment = manager.getFilePathForSegment(id, "link-$index.mp4").shouldNotBeNull()
                            val video = dir.resolve("segment.mp4").apply { writeBytes(header + segment.readBytes()) }
                            withClue("$target with $encoder, segment $index from $first") {
                                val packets = probeVideo(video, "packet=pts_time,flags").map { it.split(",") }
                                packets.first()[0].toDouble() shouldBe (plan.segmentStarts[index].toDouble(SECONDS) plusOrMinus 0.1)
                                packets.first()[1].startsWith("K") shouldBe true
                                packets.count { it[1].startsWith("K") } shouldBe 1
                                val stream = probeVideo(video, "stream=codec_name,codec_tag_string,color_transfer").first().split(",")
                                stream shouldContain target.codec
                                stream shouldContain if (target == VideoTarget.AV1) "av01" else "hvc1"
                                if (isHdr) stream shouldContain "smpte2084"
                            }
                        }
                    } finally {
                        manager.stopAll()
                    }
                }
            }
        }
    })
