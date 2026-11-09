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

import anystream.models.ClientCapabilities
import anystream.models.MediaLinkId
import anystream.models.PlaybackStateId
import com.github.kokorin.jaffree.ffmpeg.FFmpeg
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Condition
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.Spec
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import java.io.File
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private val FFMPEG_DIR: Path? = System
    .getenv("PATH")
    .split(File.pathSeparator)
    .map { Path.of(it) }
    .firstOrNull { it.resolve("ffmpeg").exists() && it.resolve("ffprobe").exists() }

class FFmpegInstalled : Condition {
    override fun evaluate(kclass: KClass<out Spec>): Boolean = FFMPEG_DIR != null
}

/** Checks the segments of real files against their playlist. */
@EnabledIf(FFmpegInstalled::class)
class SegmentTimingTest :
    FunSpec({
        val dir = tempdir().toPath()
        val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
        val client = ClientCapabilities(listOf("h264", "h265"), listOf("aac"), listOf("mp4"))
        val irregularKeyframes = listOf("-g", "9999", "-force_key_frames", "0,3.1,4,9.5,13,20.7,22,23,31,33")

        fun run(vararg command: String): String {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            return output
        }

        fun createFile(
            name: String,
            vararg options: String,
            size: String = "160x90",
            duration: Int = 40,
        ): Path {
            val file = dir.resolve(name)
            run(
                "$FFMPEG_DIR/ffmpeg",
                "-y",
                "-loglevel",
                "error",
                "-f",
                "lavfi",
                "-i",
                "testsrc2=s=$size:r=24000/1001:d=$duration",
                "-f",
                "lavfi",
                "-i",
                "sine=d=$duration",
                *options,
                file.toString(),
            )
            return file
        }

        /** The time of the first video and audio frame. */
        fun firstFrames(
            header: Path?,
            segment: Path,
        ): Pair<Double, Double> {
            val file = File.createTempFile("segment", null, dir.toFile())
            file.writeBytes((header?.readBytes() ?: byteArrayOf()) + segment.readBytes())
            // MPEG-TS starts at 1.4 seconds.
            val offset = if (header == null) 1.4 else 0.0
            val (video, audio) = listOf("v", "a").map { type ->
                run(
                    "$FFMPEG_DIR/ffprobe",
                    "-loglevel",
                    "quiet",
                    "-select_streams",
                    type,
                    "-show_entries",
                    "packet=pts_time",
                    "-of",
                    "csv=p=0",
                    file.path,
                ).lines().mapNotNull { it.trim(',').toDoubleOrNull() }.min() - offset
            }
            return video to audio
        }

        /** Request every segment, in the order a player does after opening the file and seeking to each position. */
        suspend fun checkSegments(
            file: Path,
            capabilities: ClientCapabilities = client,
            seekTo: List<Duration> = listOf(ZERO, 24.seconds, 8.seconds),
        ): StreamPlan {
            val info = probe.probeFile(file).shouldNotBeNull()
            val plan = createStreamPlan(info, capabilities, 6.seconds) { probe.findKeyframes(file, info, 6.seconds) }
            seekTo.forEach { position ->
                val manager = TranscodeSessionManager(FFmpegSegmentEncoder { FFmpeg.atPath(FFMPEG_DIR) }, mockk(relaxed = true))
                val token = PlaybackStateId("state")
                manager.startSession(token, MediaLinkId("link"), file, dir.resolve("out"), plan, position, null)
                val header = if (plan.isFmp4) manager.getFilePathForSegment(token, "link-init.mp4").shouldNotBeNull() else null
                for (index in plan.segmentAt(position)..plan.lastSegment) {
                    withClue("${file.fileName} from $position, segment $index of ${plan.segmentStarts}") {
                        val segment = manager
                            .getFilePathForSegment(token, "link-$index.${plan.segmentExtension}")
                            .shouldNotBeNull()
                        val (video, audio) = firstFrames(header, segment)
                        val expected = plan.segmentStarts[index].toDouble(SECONDS)
                        video shouldBe (expected plusOrMinus 0.1)
                        audio shouldBe (expected plusOrMinus 0.3)
                    }
                }
                manager.stopAll()
                dir.resolve("out").exists() shouldBe false
            }
            return plan
        }

        test("copied h264 with irregular keyframes in mkv") {
            val file = createFile("irregular.mkv", "-c:v", "libx264", *irregularKeyframes.toTypedArray(), "-c:a", "aac")
            checkSegments(file).copyVideo shouldBe true
        }

        test("copied h264 with irregular keyframes in mp4") {
            val file = createFile("irregular.mp4", "-c:v", "libx264", *irregularKeyframes.toTypedArray(), "-c:a", "aac")
            checkSegments(file).copyVideo shouldBe true
        }

        test("copied h264 without b-frames") {
            val file = createFile("simple.mkv", "-c:v", "libx264", "-bf", "0", "-g", "48", "-c:a", "aac")
            checkSegments(file).copyVideo shouldBe true
        }

        test("copied hevc") {
            val file = createFile(
                "hevc.mkv",
                "-c:v",
                "libx265",
                "-preset",
                "ultrafast",
                "-x265-params",
                "log-level=none:keyint=100",
                "-c:a",
                "aac",
            )
            val plan = checkSegments(file)
            plan.copyVideo shouldBe true
            plan.isFmp4 shouldBe true
        }

        test("converted video with rare keyframes and an odd size") {
            val file = createFile("odd.mkv", "-c:v", "libx264", "-g", "9999", "-pix_fmt", "yuv444p", "-c:a", "flac", size = "161x91")
            val plan = checkSegments(file)
            plan.copyVideo shouldBe false
            plan.copyAudio shouldBe false
        }

        test("copied video with converted audio") {
            val file = createFile("mp3.mkv", "-c:v", "libx264", "-g", "120", "-c:a", "libmp3lame")
            val plan = checkSegments(file)
            plan.copyVideo shouldBe true
            plan.copyAudio shouldBe false
        }

        test("mpeg-ts files are converted") {
            val file = createFile("recording.ts", "-c:v", "libx264", "-g", "120", "-c:a", "aac")
            checkSegments(file).copyVideo shouldBe false
        }

        test("a file shorter than a segment") {
            val file = createFile("short.mkv", "-c:v", "libx264", "-c:a", "aac", duration = 3)
            checkSegments(file, seekTo = listOf(ZERO, 2.seconds)).segmentStarts shouldBe listOf(ZERO)
        }

        test("cover art and secondary audio are not used") {
            val cover = dir.resolve("cover.png")
            run("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "color=red:s=32x32:d=1", "-frames:v", "1", "$cover")
            val file = dir.resolve("tracks.mkv")
            run(
                "$FFMPEG_DIR/ffmpeg",
                "-y",
                "-loglevel",
                "error",
                "-f",
                "lavfi",
                "-i",
                "testsrc2=s=160x90:d=8",
                "-f",
                "lavfi",
                "-i",
                "sine=d=8",
                "-map",
                "0:v",
                "-map",
                "1:a",
                "-map",
                "1:a",
                "-c:v",
                "libx264",
                "-c:a:0",
                "ac3",
                "-c:a:1",
                "aac",
                "-disposition:a:0",
                "default",
                "-disposition:a:1",
                "0",
                "-attach",
                "$cover",
                "-metadata:s:t",
                "mimetype=image/png",
                "$file",
            )
            val info = probe.probeFile(file).shouldNotBeNull()
            info.video?.codec shouldBe "h264"
            info.audio?.codec shouldBe "ac3"
            val plan = createStreamPlan(info, client, 6.seconds) { probe.findKeyframes(file, info, 6.seconds) }
            plan.copyAudio shouldBe false
            plan.decision.name shouldBeIn listOf("AUDIO_ONLY")
        }

        test("a missing file can't be probed") {
            probe.probeFile(dir.resolve("missing.mkv")) shouldBe null
        }
    })
