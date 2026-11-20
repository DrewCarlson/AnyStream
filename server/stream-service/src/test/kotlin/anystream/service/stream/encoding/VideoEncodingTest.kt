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
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.StreamPlan
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.createSegmentEncoder
import anystream.service.stream.planSegments
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.outputStream
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Encodes real files with every encoder that works on this computer. */
@EnabledIf(FFmpegInstalled::class)
class VideoEncodingTest :
    FunSpec({
        val dir = tempdir().toPath()
        val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
        val id = PlaybackSessionId("session")

        fun run(vararg command: String): ByteArray {
            val log = dir.resolve("log.txt").toFile()
            val process = ProcessBuilder(*command).redirectError(log).start()
            val output = process.inputStream.readBytes()
            check(process.waitFor() == 0) { log.readText() }
            return output
        }

        fun ffmpeg(vararg arguments: String) = run("$FFMPEG_DIR/ffmpeg", "-y", "-nostdin", "-loglevel", "error", *arguments)

        fun probeEntries(
            file: Path,
            entries: String,
        ): List<String> =
            run("$FFMPEG_DIR/ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", entries, "-of", "csv=p=0", "$file")
                .decodeToString()
                .lines()
                .filter { it.isNotBlank() }
                // MPEG-TS files list streams twice.
                .let { if (entries.startsWith("stream")) it.distinct() else it }

        suspend fun createPlan(
            file: Path,
            limit: VideoLimit? = null,
            range: DynamicRange? = null,
        ): StreamPlan {
            val info = probe.probeFile(file).shouldNotBeNull().let { info ->
                if (range == null) info else info.copy(video = info.video!!.copy(dynamicRange = range))
            }
            return StreamPlan(info, copyVideo = false, copyAudio = false, planSegments(info, 6.seconds), encodeLimit = limit)
        }

        /** All segments from the one at [startAt]. */
        suspend fun encode(
            file: Path,
            plan: StreamPlan,
            encoder: VideoEncoder,
            startAt: Int = 0,
            expectedEncoder: VideoEncoder = encoder,
            block: suspend (List<Path>) -> Unit,
        ) {
            val manager = TranscodeSessionManager(createSegmentEncoder(encoder))
            try {
                val start = plan.segmentStarts[startAt]
                manager.startSession(id, MediaLinkId("link"), file, dir.resolve("it's [100%], a: test"), plan, start)
                val segments = (startAt..plan.lastSegment).map {
                    manager.getFilePathForSegment(id, "link-$it.ts").shouldNotBeNull()
                }
                manager.getSession(id).shouldNotBeNull().apply {
                    videoEncoder shouldBe expectedEncoder.codec
                    isHardwareEncoded shouldBe expectedEncoder.isHardware
                }
                block(segments)
            } finally {
                manager.stopAll()
            }
        }

        fun nalTypes(segment: Path): List<Int> {
            val bytes = ffmpeg("-i", "$segment", "-map", "0:v", "-c", "copy", "-frames:v", "1", "-f", "h264", "-")
            return (0..bytes.size - 4)
                .filter { bytes[it] == 0.toByte() && bytes[it + 1] == 0.toByte() && bytes[it + 2] == 1.toByte() }
                .map { bytes[it + 3].toInt() and 0x1f }
        }

        /** The times of all frames, after checking that segments start with an IDR frame and join without gaps. */
        fun checkTimes(
            segments: List<Path>,
            plan: StreamPlan,
            startAt: Int,
            frameTime: Double,
        ): List<Double> {
            val times = segments.mapIndexed { i, segment ->
                val packets = probeEntries(segment, "packet=pts_time,flags").map { it.split(",") }
                val start = plan.segmentStarts[startAt + i].toDouble(SECONDS)
                // MPEG-TS starts at 1.4 seconds.
                val sorted = packets.map { it[0].toDouble() - 1.4 }.sorted()
                packets.first()[0].toDouble() - 1.4 shouldBe (sorted.first() plusOrMinus 0.001)
                // Forced keyframes are timed from the first frame, which can be later than the seek position.
                sorted.first() shouldBe (start plusOrMinus frameTime * 2)
                packets.count { it[1].startsWith("K") } shouldBe 1
                nalTypes(segment).let {
                    it shouldContain 5
                    it shouldContain 7
                }
                sorted
            }
            times.flatten().zipWithNext { a, b -> b - a }.forEach { it shouldBe (frameTime plusOrMinus 0.002) }
            times.last().last() shouldBe (plan.runtime.toDouble(SECONDS) - frameTime plusOrMinus frameTime * 2)
            return times.flatten()
        }

        val fast = arrayOf("-c:v", "libx264", "-preset", "ultrafast", "-c:a", "aac")
        val sources = mapOf(
            "23.976 fps" to { file: String -> createSource(::ffmpeg, file, "640x360", "24000/1001", *fast) },
            "59.94 fps" to { file: String -> createSource(::ffmpeg, file, "640x360", "60000/1001", *fast) },
            "interlaced" to { file: String ->
                createSource(::ffmpeg, file, "720x576", "25", *fast, "-flags", "+ildct+ilme", "-x264-params", "tff=1")
            },
            "odd size" to { file: String -> createSource(::ffmpeg, file, "641x361", "25", *fast, "-pix_fmt", "yuv444p") },
            "rotated" to { file: String ->
                createSource(::ffmpeg, "$file.mp4", "640x360", "30", *fast)
                ffmpeg("-display_rotation", "90", "-i", "$file.mp4", "-c", "copy", file)
            },
            "large hevc" to { file: String ->
                val hevc = "-c:v libx265 -preset ultrafast -x265-params log-level=none -pix_fmt yuv420p10le -c:a aac"
                createSource(::ffmpeg, file, "2560x1440", "24000/1001", *hevc.split(" ").toTypedArray())
            },
        )

        sources.forEach { (name, create) ->
            test("segments of $name video start with an IDR frame and join without gaps") {
                val file = dir.resolve("${name.replace(" ", "-")}.mp4").also { create("$it") }
                val limit = VideoLimit(1280, 720, 60)
                val plan = createPlan(file, limit)
                plan.segmentStarts.size shouldBe 4
                val frameTime = 1 / plan.info.video!!
                    .frameRate
                    .shouldNotBeNull()
                EncoderDetector(FFMPEG_DIR!!.resolve("ffmpeg")).findEncoders().forEach { encoder ->
                    listOf(0, 2, 3).forEach { startAt ->
                        encode(file, plan, encoder, startAt) { segments ->
                            withClue("$encoder from segment $startAt") { checkTimes(segments, plan, startAt, frameTime) }
                        }
                    }
                }
            }
        }

        val film = "-c:v libx264 -preset ultrafast"
        val hdr = "-c:v libx265 -preset ultrafast -x265-params log-level=none -pix_fmt yuv420p10le " +
            "-color_primaries bt2020 -color_trc smpte2084 -colorspace bt2020nc"
        listOf(
            BurnedSource("cropped film", "mkv", "640x268", "24000/1001", "-c:v libx264 -preset veryfast -bf 8 -b_strategy 0"),
            BurnedSource("transport stream", "m2ts", "640x360", "25", film),
            BurnedSource("interlaced video", "mkv", "640x360", "25", "$film -flags +ildct+ilme -x264-params tff=1"),
            BurnedSource("large HDR video", "mkv", "2560x1072", "24", hdr, VideoLimit(640, 360, 60)),
            BurnedSource("video with a high frame rate", "mkv", "1280x720", "60", film, VideoLimit(640, 360, 30)),
        ).forEach { source ->
            test("subtitles are drawn into the segments of a ${source.name}") {
                val file = dir.resolve("${source.name.replace(" ", "-")}.${source.extension}")
                val pictures = dir.resolve("pictures.sup")
                val cues = listOf(2.0 to 4.0, 8.0 to 14.5, 19.0 to 20.0)
                writePgs(pictures, FrameSize(1920, 1080), cues.map { (start, end) -> PictureCue(start, end, 780, 930, 360, 90) })
                ffmpeg(
                    *"-copyts -f lavfi -i color=0x203040:s=${source.size}:r=${source.frameRate}:d=22".split(" ").toTypedArray(),
                    *"-f lavfi -i sine=d=22 -i $pictures -map 0 -map 1 -map 2 -c:a aac -c:s copy".split(" ").toTypedArray(),
                    *source.options.split(" ").toTypedArray(),
                    "$file",
                )
                val info = probe.probeFile(file).shouldNotBeNull()
                val subtitle = probe.findImageSubtitle(file, info, info.subtitleTracks.single())
                val plan = createPlan(file, source.limit).copy(subtitle = subtitle)
                val frameRate = info.video!!
                    .frameRate
                    .shouldNotBeNull()
                    .coerceAtMost(source.limit?.frameRate?.toDouble() ?: 60.0)
                val working = EncoderDetector(FFMPEG_DIR!!.resolve("ffmpeg")).findEncoders()
                // The software takes over from an encoder that is missing.
                (working + VideoEncoder.entries.first { it !in working }).forEach { encoder ->
                    val expectedEncoder = encoder.takeIf { it in working } ?: VideoEncoder.SOFTWARE
                    listOf(0, 2, 3).forEach { startAt ->
                        encode(file, plan, encoder, startAt, expectedEncoder) { segments ->
                            withClue("$encoder from segment $startAt") {
                                val times = checkTimes(segments, plan, startAt, 1 / frameRate)
                                val brightness = segments.flatMap { segment ->
                                    probeEntries(segment, "stream=width,height") shouldBe listOf("640,360")
                                    // The middle of the picture.
                                    ffmpeg(
                                        *arrayOf("-i", "$segment", "-vf", "crop=2:2:320:324", "-fps_mode", "passthrough"),
                                        *arrayOf("-f", "rawvideo", "-pix_fmt", "gray", "-"),
                                    ).toList().chunked(4) { it.first().toUByte().toInt() }
                                }
                                brightness.size shouldBe times.size
                                times.zip(brightness).forEach { (time, value) ->
                                    // MPEG-TS and the frames themselves are not exact.
                                    val isNearChange = cues.any { (start, end) -> abs(time - start) < 0.1 || abs(time - end) < 0.1 }
                                    val isShown = cues.any { (start, end) -> time in start..end }
                                    if (!isNearChange) withClue("$time: $value") { (value > 200) shouldBe isShown }
                                }
                            }
                        }
                    }
                }
            }
        }

        test("software encodes when the hardware is missing") {
            val file = dir.resolve("fallback.mp4").also { createSource(::ffmpeg, "$it", "640x360", "24", *fast) }
            val working = EncoderDetector(FFMPEG_DIR!!.resolve("ffmpeg")).findEncoders()
            val missing = VideoEncoder.entries.first { it !in working }
            encode(file, createPlan(file), missing, startAt = 1, expectedEncoder = VideoEncoder.SOFTWARE) { segments ->
                segments.size shouldBe 3
            }
        }

        test("the bitrate stays below the limit") {
            val file = dir.resolve("noise.mp4")
            ffmpeg("-f", "lavfi", "-i", "testsrc2=s=1280x720:r=24:d=20,noise=alls=15:allf=t", *fast, "$file")
            val plan = createPlan(file).copy(maxBitrate = 1_500_000)
            EncoderDetector(FFMPEG_DIR!!.resolve("ffmpeg")).findEncoders().forEach { encoder ->
                encode(file, plan, encoder) { segments ->
                    val bitrate = segments.sumOf { it.toFile().length() } * 8 / plan.runtime.toDouble(SECONDS)
                    // The first seconds may use the buffer of the decoder.
                    withClue("$encoder: $bitrate") { (bitrate < 1_500_000 * 1.35) shouldBe true }
                }
            }
        }

        test("HDR video looks right in SDR") {
            val colors = listOf(
                // Linear BT.709 at a brightness in nits, and what is expected.
                Patch("black", listOf(0.0, 0.0, 0.0), 100, 0..1, 0..1, 0..1),
                Patch("grey", listOf(0.18, 0.18, 0.18), 203, 112..132, 112..132, 112..132),
                Patch("100 nits", listOf(1.0, 1.0, 1.0), 100, 170..200, 170..200, 170..200),
                Patch("203 nits", listOf(1.0, 1.0, 1.0), 203, 205..230, 205..230, 205..230),
                Patch("1000 nits", listOf(1.0, 1.0, 1.0), 1000, 240..255, 240..255, 240..255),
                Patch("red", listOf(1.0, 0.02, 0.02), 203, 200..230, 20..60, 20..60),
                Patch("green", listOf(0.02, 1.0, 0.02), 203, 15..60, 200..230, 20..60),
                Patch("blue", listOf(0.02, 0.02, 1.0), 203, 20..60, 20..60, 200..230),
                Patch("skin", listOf(0.6, 0.33, 0.22), 203, 183..203, 140..160, 116..136),
                Patch("sky", listOf(0.2, 0.42, 0.8), 203, 106..126, 147..167, 194..214),
            )
            val encoders = EncoderDetector(FFMPEG_DIR!!.resolve("ffmpeg")).findEncoders()
            val sizes = listOf(1280 to 720, 2560 to 1440)
            listOf(DynamicRange.HDR10, DynamicRange.HLG, DynamicRange.DOLBY_VISION).forEach { range ->
                sizes.forEach { (width, height) ->
                    val file = dir.resolve("$range-$height.mkv")
                    val raw = dir.resolve("raw.yuv").also { it.writePatches(colors.map { color -> color.encode(range) }, width, height) }
                    val transfer = if (range == DynamicRange.HLG) "arib-std-b67" else "smpte2084"
                    val tags = "setparams=color_primaries=bt2020:color_trc=$transfer:colorspace=bt2020nc:range=tv"

                    // Such a low peak would change the picture if the conversion depended on it.
                    val mastering = "hdr10=1:max-cll=1000,400:master-display=" +
                        "G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1)"
                    // Real files with profile 5 are tagged like this.
                    val metadata = if (range == DynamicRange.DOLBY_VISION) {
                        "hevc_metadata=matrix_coefficients=15:video_full_range_flag=1"
                    } else {
                        "null"
                    }
                    ffmpeg(
                        *"-f rawvideo -pix_fmt yuv420p10le -s ${width}x$height -r 24 -i $raw".split(" ").toTypedArray(),
                        *arrayOf("-vf", "loop=23:1,$tags", "-c:v", "libx265", "-preset", "ultrafast"),
                        *arrayOf("-x265-params", "log-level=none:crf=8:$mastering", "-bsf:v", metadata, "$file"),
                    )
                    val plan = createPlan(file, VideoLimit(1280, 720, 60), range)
                    encoders.forEach { encoder ->
                        encode(file, plan, encoder) { segments ->
                            val segment = segments.single()
                            val entries = "stream=pix_fmt,color_range,color_space,color_transfer,color_primaries"
                            probeEntries(segment, entries) shouldBe listOf("yuv420p,tv,bt709,bt709,bt709")
                            probeEntries(segment, "frame=pts:frame_side_data=side_data_type").joinToString().let {
                                withClue(it) { ("Mastering" in it || "light level" in it) shouldBe false }
                            }
                            val frame = ffmpeg("-i", "$segment", "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "yuv420p", "-")
                            colors.forEachIndexed { i, color ->
                                val (red, green, blue) = readPatch(frame, 1280, 720, i, colors.size)
                                withClue("$range $height $encoder ${color.name}: $red $green $blue") {
                                    red shouldBeInRange color.red
                                    green shouldBeInRange color.green
                                    blue shouldBeInRange color.blue
                                }
                            }
                        }
                    }
                }
            }
        }

        test("hardware only decodes large hevc video") {
            val video = MediaInfo.VideoTrack(0, "hevc", 3840, 2160, hasBFrames = true)
            VideoEncoder.VIDEO_TOOLBOX.decoderArguments(video) shouldBe listOf("-hwaccel", "videotoolbox")
            VideoEncoder.VIDEO_TOOLBOX.decoderArguments(video.copy(width = 1920, height = 1080)) shouldBe emptyList()
            VideoEncoder.VIDEO_TOOLBOX.decoderArguments(video.copy(dynamicRange = DynamicRange.DOLBY_VISION)) shouldBe emptyList()
            VideoEncoder.VIDEO_TOOLBOX.decoderArguments(video.copy(codec = "h264")) shouldBe emptyList()
            VideoEncoder.entries.minus(VideoEncoder.VIDEO_TOOLBOX).forEach { it.decoderArguments(video) shouldBe emptyList() }
        }

        test("paths are escaped for filters") {
            """C:\it's [1], 2;3""".escapeForFilter() shouldBe """C\\:\\\\it\\\'s \[1\]\, 2\;3"""
        }
    })

private fun createSource(
    ffmpeg: (Array<String>) -> Unit,
    file: String,
    size: String,
    frameRate: String,
    vararg options: String,
) = ffmpeg(
    arrayOf("-f", "lavfi", "-i", "testsrc2=s=$size:r=$frameRate:d=22", "-f", "lavfi", "-i", "sine=d=22", *options, file),
)

private class BurnedSource(
    val name: String,
    val extension: String,
    val size: String,
    val frameRate: String,
    val options: String,
    val limit: VideoLimit? = null,
)

private class Patch(
    val name: String,
    val color: List<Double>,
    val nits: Int,
    val red: IntRange,
    val green: IntRange,
    val blue: IntRange,
) {
    /** 10 bit luma and chroma. */
    fun encode(range: DynamicRange): List<Int> {
        val (red, green, blue) = color
        val light = listOf(
            0.627404 * red + 0.329283 * green + 0.043313 * blue,
            0.069097 * red + 0.919540 * green + 0.011362 * blue,
            0.016391 * red + 0.088013 * green + 0.895595 * blue,
        ).map { it * nits }
        if (range == DynamicRange.DOLBY_VISION) return encodeIpt(light)
        val signal = if (range == DynamicRange.HDR10) {
            light.map(::encodePq)
        } else {
            val luma = 0.2627 * light[0] + 0.678 * light[1] + 0.0593 * light[2]
            val scene = if (luma > 0) (luma / 1000).pow(1 / 1.2 - 1) / 1000 else 0.0
            light.map { encodeHlg(it * scene) }
        }
        val luma = 0.2627 * signal[0] + 0.678 * signal[1] + 0.0593 * signal[2]
        return listOf(
            64 + 876 * luma,
            512 + 896 * (signal[2] - luma) / 1.8814,
            512 + 896 * (signal[0] - luma) / 1.4746,
        ).map { it.roundToInt() }
    }

    private fun encodeIpt(light: List<Double>): List<Int> {
        val (red, green, blue) = light
        // BT.2020 to Hunt-Pointer-Estevez cone responses.
        val cones = listOf(
            0.440820 * red + 0.535373 * green + 0.023813 * blue,
            0.161985 * red + 0.758653 * green + 0.079363 * blue,
            0.025777 * green + 0.974073 * blue,
        )
        val (l, m, s) = cones.map { encodePq(0.94 * it + 0.02 * cones.sum()) }
        return listOf(
            1023 * (0.4 * l + 0.4 * m + 0.2 * s),
            512 + 1023 * (4.455 * l - 4.851 * m + 0.396 * s),
            512 + 1023 * (0.8056 * l + 0.3572 * m - 1.1628 * s),
        ).map { it.roundToInt() }
    }

    private fun encodePq(nits: Double): Double {
        val power = (nits / 10_000).pow(0.1593017578125)
        return ((0.8359375 + 18.8515625 * power) / (1 + 18.6875 * power)).pow(78.84375)
    }

    private fun encodeHlg(scene: Double): Double =
        if (scene <= 1 / 12.0) sqrt(3 * scene) else (0.17883277 * ln(12 * scene - 0.28466892) + 0.55991073).coerceAtMost(1.0)
}

/** One yuv420p10le frame with a vertical stripe for each color. */
private fun Path.writePatches(
    colors: List<List<Int>>,
    width: Int,
    height: Int,
) = outputStream().buffered().use { output ->
    listOf(width to height, width / 2 to height / 2, width / 2 to height / 2).forEachIndexed { plane, (planeWidth, planeHeight) ->
        val row = ByteArray(planeWidth * 2)
        repeat(planeWidth) { x ->
            val value = colors[x * colors.size / planeWidth][plane]
            row[x * 2] = value.toByte()
            row[x * 2 + 1] = (value shr 8).toByte()
        }
        repeat(planeHeight) { output.write(row) }
    }
}

/** The color in the middle of a stripe, read as BT.709 with a limited range. */
private fun readPatch(
    frame: ByteArray,
    width: Int,
    height: Int,
    index: Int,
    count: Int,
): List<Int> {
    val x = (2 * index + 1) * width / (2 * count)
    val chroma = height / 4 * (width / 2) + x / 2
    val luma = (frame[height / 2 * width + x].toUByte().toInt() - 16) / 219.0
    val (blueDifference, redDifference) = listOf(0, 1).map {
        (frame[width * height + it * width * height / 4 + chroma].toUByte().toInt() - 128) / 224.0
    }
    val red = luma + 1.5748 * redDifference
    val blue = luma + 1.8556 * blueDifference
    val green = (luma - 0.2126 * red - 0.0722 * blue) / 0.7152
    return listOf(red, green, blue).map { (it * 255).roundToInt().coerceIn(0, 255) }
}
