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

import anystream.models.MediaLinkId
import anystream.models.PlaybackSessionId
import anystream.models.TranscodeSession.State
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.SegmentJob
import anystream.service.stream.StreamPlan
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.createSegmentEncoder
import anystream.service.stream.planSegments
import anystream.service.stream.subtitle.streamIndex
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.walk
import kotlin.streams.toList
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private const val WIDTH = 640
private const val HEIGHT = 360

/** Pauses real conversions with two inputs, the video and its subtitles. */
@EnabledIf(FFmpegInstalled::class)
class PausedConversionTest :
    FunSpec({
        val dir = tempdir().toPath()
        val id = PlaybackSessionId("session")

        fun run(vararg arguments: String): ByteArray {
            val process = ProcessBuilder("$FFMPEG_DIR/ffmpeg", "-y", "-nostdin", "-loglevel", "error", *arguments)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start()
            val output = process.inputStream.readBytes()
            check(process.waitFor() == 0)
            return output
        }

        /** The columns of the subtitle in the first frame, empty when there is none. */
        fun findSubtitle(segment: Path): List<Int> {
            val pixels = run("-i", "$segment", "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "gray", "-")
            return (0..<WIDTH).filter { x -> (0..<HEIGHT).any { (pixels[it * WIDTH + x].toInt() and 0xFF) > 140 } }
        }

        fun processes() =
            ProcessHandle.current().children().toList().filter {
                it.isAlive && it
                    .info()
                    .command()
                    .orElse("")
                    .endsWith("ffmpeg")
            }

        test("a conversion that is paused before its process exists writes nothing until it continues") {
            val file = dir.resolve("early.mkv")
            run("-f", "lavfi", "-i", "sine=d=60", "-c:a", "aac", "$file")
            val info = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }.probeFile(file).shouldNotBeNull()
            val plan = StreamPlan(info, copyVideo = false, copyAudio = false, planSegments(info, 2.seconds))
            val output = dir.resolve("early").createDirectories()
            val process = createSegmentEncoder(VideoEncoder.SOFTWARE).start(SegmentJob(file, plan, "link", output, 0))
            try {
                process.setPaused(true)
                eventually(5.seconds) { processes().size shouldBe 1 }
                delay(2.seconds)
                process.isDone shouldBe false
                output.listDirectoryEntries().size shouldBeLessThan 2
                process.setPaused(false)
                eventually(60.seconds) { process.isDone shouldBe true }
                process.checkResult()
            } finally {
                process.kill()
            }
        }

        test("a paused conversion writes nothing, and removed segments get their subtitle again") {
            val subtitles = dir.resolve("video.sup")
            writePgs(subtitles, FrameSize(1920, 1080), listOf(PictureCue(20.0, 42.5, 600, 930, 360, 90, move = 24.0 to 300)))
            val file = dir.resolve("video.mkv")
            run(
                "-copyts",
                *arrayOf("-f", "lavfi", "-i", "color=0x203040:s=${WIDTH}x$HEIGHT:r=24:d=1200", "-f", "lavfi", "-i", "sine=d=1200"),
                *arrayOf("-i", "$subtitles", "-map", "0", "-map", "1", "-map", "2", "-c:v", "libx264", "-preset", "ultrafast"),
                *arrayOf("-c:a", "aac", "-c:s", "copy", "$file"),
            )
            val ffprobe = { FFprobe.atPath(FFMPEG_DIR) }
            val info = MediaFileProbe(ffprobe).probeFile(file).shouldNotBeNull()
            val track = info.subtitleTracks.single()
            val subtitle = findImageSubtitle(ffprobe, file, info, track.streamIndex()!!, track.codec)
            val plan = StreamPlan(info, copyVideo = false, copyAudio = false, planSegments(info, 2.seconds), subtitle = subtitle)
            val manager = TranscodeSessionManager(createSegmentEncoder(VideoEncoder.SOFTWARE)).apply { maxSessionSize = 1 }

            fun state() = manager.getSession(id).shouldNotBeNull()

            suspend fun segment(index: Int) = manager.getFilePathForSegment(id, "link-$index.ts").shouldNotBeNull()

            suspend fun awaitPause() = eventually(30.seconds) { state().state shouldBe State.PAUSED }
            try {
                manager.startSession(id, MediaLinkId("link"), file, dir.resolve("out"), plan, ZERO)
                val output = Path.of(state().outputPath)

                fun size() = output.walk().filter { it.isRegularFile() }.sumOf { it.fileSize() }
                awaitPause()
                delay(300)
                val size = size()
                delay(2.seconds)
                size() shouldBe size
                processes().size shouldBe 1
                state().lastTranscodedSegment shouldBeLessThan plan.lastSegment / 2
                val original = dir.resolve("original.ts")
                output.resolve("link-12.ts").copyTo(original)
                val box = findSubtitle(original)
                box.shouldNotBeEmpty()
                findSubtitle(output.resolve("link-5.ts")) shouldBe emptyList()

                // It continues where it was held.
                val last = state().lastTranscodedSegment
                segment(last + 3)
                state().startSegment shouldBe 0
                eventually(5.seconds) { output.resolve("link-12.ts").exists() shouldBe false }
                awaitPause()

                // From the middle of a subtitle that was sent earlier.
                val again = findSubtitle(segment(12))
                state().startSegment shouldBe 12
                again.first() shouldBeInRange box.first() - 2..box.first() + 2
                again.last() shouldBeInRange box.last() - 2..box.last() + 2

                manager.pauseTimeout = 1.seconds
                eventually(20.seconds) { state().state shouldBe State.IDLE }
                eventually(5.seconds) { processes().size shouldBe 0 }
                manager.pauseTimeout = 60.seconds
                val next = state().lastTranscodedSegment + 1
                segment(next)
                state().startSegment shouldBe next

                // Processes that are held have to end as well.
                awaitPause()
            } finally {
                manager.stopAll()
            }
            processes().size shouldBe 0
        }
    })
