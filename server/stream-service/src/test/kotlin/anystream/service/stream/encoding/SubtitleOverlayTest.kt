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
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.createVideoFilters
import anystream.service.stream.subtitle.streamIndex
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.DataInputStream
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private const val FRAME = 1001 / 24_000.0

/** Draws subtitles into real files and looks for them in the result. */
@EnabledIf(FFmpegInstalled::class)
class SubtitleOverlayTest :
    FunSpec({
        val dir = tempdir().toPath()
        val ffprobe = { FFprobe.atPath(FFMPEG_DIR) }
        val hd = FrameSize(1920, 1080)

        /** Starts at a time when something is shown. */
        val cues = listOf(
            PictureCue(5.0, 8.0, 780, 930, 360, 90),
            PictureCue(20.0, 42.5, 600, 930, 360, 90, move = 24.0 to 300),
            PictureCue(50.0, 52.0, 900, 930, 360, 90),
        )

        fun ffmpeg(vararg options: String): Process =
            ProcessBuilder("$FFMPEG_DIR/ffmpeg", "-y", "-nostdin", "-loglevel", "error", *options)
                .redirectErrorStream(true)
                .start()

        fun run(vararg options: String) {
            val process = ffmpeg(*options)
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
        }

        fun createFile(
            name: String,
            vararg options: String,
            size: String = "640x360",
            canvas: FrameSize = hd,
            pictures: List<PictureCue> = cues,
            duration: Int = 60,
            frameRate: String = "24000/1001",
        ): Path {
            val subtitles = dir.resolve("$name.sup")
            writePgs(subtitles, canvas, pictures)
            val file = dir.resolve(name)
            run(
                "-copyts",
                *arrayOf("-f", "lavfi", "-i", "color=0x203040:s=$size:r=$frameRate:d=$duration"),
                *arrayOf("-f", "lavfi", "-i", "sine=d=$duration"),
                // The encoders of other formats need to know when a picture ends.
                *(if ("-c:s" in options) arrayOf("-fix_sub_duration") else emptyArray()),
                *arrayOf("-i", "$subtitles", "-map", "0", "-map", "1", "-map", "2"),
                *arrayOf("-c:v", "libx264", "-preset", "ultrafast", "-g", "48", "-c:a", "aac", "-c:s", "copy"),
                *options,
                "$file",
            )
            return file
        }

        suspend fun probe(file: Path): Pair<MediaInfo, ImageSubtitle> {
            val info = MediaFileProbe(ffprobe).probeFile(file).shouldNotBeNull()
            val track = info.subtitleTracks.single()
            return info to findImageSubtitle(ffprobe, file, info, track.streamIndex()!!, track.codec)
        }

        fun overlayFor(
            info: MediaInfo,
            subtitle: ImageSubtitle,
            limit: VideoLimit?,
            readFrom: Duration,
        ): SubtitleOverlay {
            val video = info.video.shouldNotBeNull()
            return createSubtitleOverlay(
                video,
                info.audio,
                subtitle,
                createVideoFilters(video, limit),
                VideoEncoder.SOFTWARE.inputFilter,
                limit,
                readFrom,
            )
        }

        fun seekTo(position: Duration) = if (position > ZERO) arrayOf("-ss", "${position.toDouble(SECONDS)}") else emptyArray()

        val timing = arrayOf("-avoid_negative_ts", "0", "-copyts", "-start_at_zero")

        /** The frames where the box changes, null while there is none. */
        fun findBoxes(
            file: Path,
            size: FrameSize,
        ): List<Pair<Double, PictureCue?>> {
            val times = ffprobe()
                .setInput(file)
                .setSelectStreams("v")
                .setShowEntries("packet=pts_time")
                .execute()
                .packets
                .map { it.ptsTime.toDouble() }
                .sorted()
            // Subtitles don't add frames after the last one.
            times.last() shouldBe (60.0 plusOrMinus 0.2)
            val process = ffmpeg("-i", "$file", "-fps_mode", "passthrough", "-f", "rawvideo", "-pix_fmt", "gray", "-")
            val input = DataInputStream(process.inputStream.buffered())
            val pixels = ByteArray(size.width * size.height)
            val boxes = times.map { time ->
                input.readFully(pixels)

                fun isWhite(index: Int) = (pixels[index].toInt() and 0xFF) > 140
                val rows = (0..<size.height).filter { y -> (0..<size.width step 4).any { isWhite(y * size.width + it) } }
                val box = rows.takeIf { it.isNotEmpty() }?.let {
                    val middle = rows[rows.size / 2] * size.width
                    val columns = (0..<size.width).filter { isWhite(middle + it) }
                    PictureCue(0.0, 0.0, columns.first(), rows.first(), columns.last() - columns.first() + 1, rows.size)
                }
                time to box
            }
            input.read() shouldBe -1
            return boxes.filterIndexed { index, (_, box) -> index == 0 || box != boxes[index - 1].second }
        }

        /** Encode from [position] to the end like the segment encoder and find the subtitles. */
        suspend fun encode(
            file: Path,
            position: Duration = ZERO,
            limit: VideoLimit? = null,
            expectedSize: FrameSize,
        ): List<Pair<Double, PictureCue?>> {
            val (info, subtitle) = probe(file)
            val isTrimmed = position > ZERO && !info.isSeekAccurate
            val readFrom = if (isTrimmed) (position - 15.seconds).coerceAtLeast(ZERO) else position
            val overlay = overlayFor(info, subtitle, limit, readFrom)
            overlay.size shouldBe expectedSize
            val output = dir.resolve("output.mkv")
            run(
                *seekTo(readFrom),
                *arrayOf("-i", "$file", *overlay.inputArguments.toTypedArray(), "-i", "$file"),
                *arrayOf("-filter_complex", overlay.filterComplex, "-map", "[${SubtitleOverlay.VIDEO_LABEL}]"),
                *arrayOf("-c:v", "libx264", "-preset", "ultrafast"),
                *(if (isTrimmed) seekTo(position) + arrayOf("-output_ts_offset", "${position.toDouble(SECONDS)}") else emptyArray()),
                *timing,
                "$output",
                *overlay.reader.buildArguments().toTypedArray(),
            )
            return findBoxes(output, expectedSize)
        }

        fun List<Pair<Double, PictureCue?>>.shouldBeAt(
            vararg expected: Pair<Double, List<Int>?>,
            tolerance: Double = FRAME,
        ) {
            withClue(joinToString("\n")) {
                size shouldBe expected.size
                zip(expected).forEach { (actual, wanted) ->
                    actual.first shouldBe (wanted.first plusOrMinus tolerance)
                    val box = actual.second?.run { listOf(x, y, width, height) }
                    (box == null) shouldBe (wanted.second == null)
                    box.orEmpty().zip(wanted.second.orEmpty()).forEach { (value, other) -> value shouldBeInRange other - 2..other + 2 }
                }
            }
        }

        /** The [cues] in a third of the size. */
        val first = listOf(260, 310, 120, 30)
        val second = listOf(200, 310, 120, 30)
        val moved = listOf(100, 310, 120, 30)
        val third = listOf(300, 310, 120, 30)
        val fromStart = arrayOf(
            0.0 to null,
            5.0 to first,
            8.0 to null,
            20.0 to second,
            24.0 to moved,
            42.5 to null,
            50.0 to third,
            52.0 to null,
        )
        val small = FrameSize(640, 360)

        test("subtitles appear on time, also when the video starts in the middle of one") {
            val file = createFile("bluray.mkv")
            encode(file, expectedSize = small).shouldBeAt(*fromStart)
            // The picture was only sent at 20 seconds.
            encode(file, 30.seconds, expectedSize = small)
                .shouldBeAt(30.0 to moved, 42.5 to null, 50.0 to third, 52.0 to null)
            encode(file, 51.seconds, expectedSize = small).shouldBeAt(51.0 to third, 52.0 to null)
        }

        test("files that don't start at zero") {
            val source = createFile("zero.mkv")
            listOf("mkv", "m2ts").forEach { type ->
                val file = dir.resolve("offset.$type")
                run("-copyts", "-i", "$source", "-map", "0", "-c", "copy", "-output_ts_offset", "7", "$file")
                encode(file, expectedSize = small).shouldBeAt(*fromStart, tolerance = 0.1)
                encode(file, 30.seconds, expectedSize = small)
                    .shouldBeAt(30.0 to moved, 42.5 to null, 50.0 to third, 52.0 to null, tolerance = 0.1)
            }
        }

        test("black bars that were cropped are added again") {
            val file = createFile("cropped.mkv", size = "640x268")
            encode(file, 30.seconds, expectedSize = small)
                .shouldBeAt(30.0 to moved, 42.5 to null, 50.0 to third, 52.0 to null)
        }

        test("subtitles are scaled with the video") {
            val file = createFile("scaled.mkv", size = "1280x536")
            encode(file, 45.seconds, VideoLimit(640, 360, 30), small)
                .shouldBeAt(45.0 to null, 50.0 to third, 52.0 to null)
        }

        test("subtitles of rotated video") {
            val source = createFile("landscape.mkv", size = "360x640")
            val file = dir.resolve("rotated.mkv")
            run("-display_rotation", "90", "-copyts", "-i", "$source", "-map", "0", "-c", "copy", "$file")
            encode(file, 45.seconds, expectedSize = small).shouldBeAt(45.0 to null, 50.0 to third, 52.0 to null)
        }

        test("subtitles of DVDs and broadcasts") {
            val canvas = FrameSize(720, 576)
            val pictures = listOf(PictureCue(5.0, 8.0, 200, 480, 320, 60), PictureCue(20.0, 42.5, 100, 480, 320, 60))
            val box = listOf(100, 480, 320, 60)
            listOf("dvd.mkv" to "dvdsub", "dvb.mkv" to "dvbsub", "dvb.ts" to "dvbsub").forEach { (name, codec) ->
                val options = arrayOf("-c:s", codec, "-s:s", "720x576")
                val file = createFile(
                    name,
                    *options,
                    "-vf",
                    "setsar=64/45",
                    size = "720x576",
                    canvas = canvas,
                    pictures = pictures,
                    frameRate = "25",
                )
                probe(file).second.canvas shouldBe canvas
                encode(file, 30.seconds, expectedSize = canvas).shouldBeAt(30.0 to box, 42.5 to null, tolerance = 0.1)
            }
        }

        test("rare subtitles are not searched before the video starts") {
            val pictures = listOf(PictureCue(1.0, 2.0, 780, 930, 360, 90), PictureCue(590.0, 595.0, 780, 930, 360, 90))
            val file = createFile("rare.mkv", size = "64x36", pictures = pictures, duration = 600)
            val (info, subtitle) = probe(file)
            val overlay = overlayFor(info, subtitle, null, 60.seconds)
            val process = ffmpeg(
                *arrayOf("-loglevel", "verbose", "-ss", "60", "-i", "$file"),
                *arrayOf(*overlay.inputArguments.toTypedArray(), "-i", "$file", "-filter_complex", overlay.filterComplex),
                *arrayOf("-map", "[${SubtitleOverlay.VIDEO_LABEL}]", *timing, "-t", "70", "$dir/rare-part.mkv"),
                // Ends after the video, like it does when neither is limited.
                *arrayOf("-t", "80", *overlay.reader.buildArguments().toTypedArray()),
            )
            val log = process.inputStream.bufferedReader().readText()
            withClue(log) {
                process.waitFor() shouldBe 0
                val bytesRead = "(\\d+) bytes read".toRegex().findAll(log).map { it.groupValues[1].toLong() }.toList()
                bytesRead.size shouldBe 2
                bytesRead.max() shouldBeLessThan file.fileSize() / 4
            }
        }

        test("the canvas is found in files that don't store it") {
            val file = createFile("canvas.mkv", canvas = FrameSize(1280, 720), pictures = cues.map { it.copy(x = 10, y = 10) })
            probe(file).second.canvas shouldBe FrameSize(1280, 720)
        }
    })
