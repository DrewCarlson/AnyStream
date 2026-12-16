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
import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.HardwareStep
import anystream.models.MediaLinkId
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackRequest
import anystream.models.PlaybackSessionId
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.hardware.DecoderFormat
import anystream.service.stream.encoding.hardware.DetectedDevice
import anystream.service.stream.encoding.hardware.FFmpegBuild
import anystream.service.stream.encoding.hardware.HARDWARE_PLATFORMS
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.service.stream.encoding.hardware.HardwareDevice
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
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

internal val FFMPEG_DIR: Path? = System
    .getenv("PATH")
    .split(File.pathSeparator)
    .map { Path.of(it) }
    .firstOrNull { it.resolve("ffmpeg").exists() && it.resolve("ffprobe").exists() }

class FFmpegInstalled : Condition {
    override fun evaluate(kclass: KClass<out Spec>): Boolean = FFMPEG_DIR != null
}

internal fun createSegmentEncoder(encoder: VideoEncoder): FFmpegSegmentEncoder {
    // NVIDIA cards have a number instead, and the first one is used without it.
    val address = "/dev/dri/renderD128".takeIf { encoder != VideoEncoder.NVENC }
    val device = HardwareDevice("test", "Test", card = "test", address = address)
    val decoders = if (encoder == VideoEncoder.VIDEO_TOOLBOX) setOf(DecoderFormat("hevc"), DecoderFormat("hevc", 10)) else emptySet()
    val detected = DetectedDevice(device, encoder, steps = setOf(HardwareStep.DECODE, HardwareStep.ENCODE), decoders = decoders)
    val detector = mockk<EncoderDetector> {
        coEvery { findDevices() } returns if (encoder.isHardware) listOf(detected) else emptyList()
        every { findPlatform(any()) } answers { HARDWARE_PLATFORMS.find { it.encoder == firstArg<VideoEncoder>() } }
        every { build } returns FFmpegBuild("test")
    }
    return FFmpegSegmentEncoder({ KillableFFmpeg(FFMPEG_DIR!!.resolve("ffmpeg")) }, HardwareConversions(detector))
}

/** Checks the segments of real files against their playlist. */
@EnabledIf(FFmpegInstalled::class)
class SegmentTimingTest :
    FunSpec({
        val dir = tempdir().toPath()
        val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }

        fun clientFor(vararg videoCodecs: String) = PlaybackRequest(videoCodecs.toList(), listOf("aac")).toCapabilities()
        val client = clientFor("h264", "h265")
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
            frameRate: String = "24000/1001",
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
                "testsrc2=s=$size:r=$frameRate:d=$duration",
                "-f",
                "lavfi",
                "-i",
                "sine=d=$duration",
                *options,
                file.toString(),
            )
            return file
        }

        /** The start of every fragment in an mp4 segment. */
        fun decodeTimes(segment: Path): List<Long> {
            val bytes = ByteBuffer.wrap(segment.readBytes())
            val type = "tfdt".toByteArray().let { ByteBuffer.wrap(it).int }
            return (4..bytes.limit() - 16)
                .filter { bytes.getInt(it) == type && bytes.getInt(it - 4) == 20 }
                .map { bytes.getLong(it + 8) }
                .also { check(it.isNotEmpty()) }
        }

        /** The time of the first video and audio frame. */
        fun firstFrames(
            header: Path?,
            segment: Path,
        ): Pair<Double, Double?> {
            val file = File.createTempFile("segment", null, dir.toFile())
            file.writeBytes((header?.readBytes() ?: byteArrayOf()) + segment.readBytes())
            val offset = if (header == null) MPEG_TS_OFFSET.toDouble(SECONDS) else 0.0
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
                ).lines().mapNotNull { it.trim(',').toDoubleOrNull() }.minOrNull()?.minus(offset)
            }
            return video.shouldNotBeNull() to audio
        }

        fun describeVideo(segment: Path): String {
            val lines = run(
                "$FFMPEG_DIR/ffprobe",
                "-loglevel",
                "quiet",
                "-select_streams",
                "v",
                "-show_entries",
                "stream=field_order,width,height,avg_frame_rate",
                "-of",
                "default=nw=1",
                segment.toString(),
            ).lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            return listOf("field_order", "width", "height", "avg_frame_rate").joinToString(",") { lines.getValue(it) }
        }

        /** Request every segment, in the order a player does after opening the file and seeking to each position. */
        suspend fun checkSegments(
            file: Path,
            capabilities: ClientCapabilities = client,
            audioMode: AudioMode? = null,
            seekTo: List<Duration> = listOf(ZERO, 24.seconds, 8.seconds),
            /** Null when some segments have no audio. */
            audioTolerance: Double? = 0.3,
            /** Width, height and frame rate of the segments. */
            expectedVideo: Triple<Int, Int, Int>? = null,
        ): StreamPlan {
            val outputDir = dir.resolve("100% out")
            val info = probe.probeFile(file).shouldNotBeNull()
            val plan = createStreamPlan(info, capabilities, 6.seconds, audioMode = audioMode) {
                probe.findKeyframes(file, info, 6.seconds)
            }
            seekTo.forEach { position ->
                val manager = TranscodeSessionManager(createSegmentEncoder(VideoEncoder.SOFTWARE))
                val sessionId = PlaybackSessionId("session")
                manager.startSession(sessionId, MediaLinkId("link"), file, outputDir, plan, position)
                val header = if (plan.isFmp4) manager.getFilePathForSegment(sessionId, "link-init.mp4").shouldNotBeNull() else null
                for (index in plan.segmentAt(position)..plan.lastSegment) {
                    if (plan.isFmp4) {
                        val segment = manager.getFilePathForSegment(sessionId, "link-$index.mp4").shouldNotBeNull()
                        withClue("${file.fileName} has negative times") { decodeTimes(segment).all { it >= 0 } shouldBe true }
                    }
                    withClue("${file.fileName} from $position, segment $index of ${plan.segmentStarts}") {
                        val segment = manager
                            .getFilePathForSegment(sessionId, "link-$index.${plan.segmentExtension}")
                            .shouldNotBeNull()
                        val (video, audio) = firstFrames(header, segment)
                        val start = if (index == 0) info.video.shouldNotBeNull().start else plan.segmentStarts[index]
                        val expected = start.toDouble(SECONDS)
                        video shouldBe (expected plusOrMinus 0.1)
                        if (expectedVideo != null) {
                            val (width, height, frameRate) = expectedVideo
                            describeVideo(segment) shouldBe "progressive,$width,$height,$frameRate/1"
                        }
                        if (audioTolerance != null) {
                            audio.shouldNotBeNull() shouldBe (plan.segmentStarts[index].toDouble(SECONDS) plusOrMinus audioTolerance)
                        }
                    }
                }
                withClue("${file.fileName} has more segments than ${plan.segmentStarts}") {
                    outputDir.resolve("link-${plan.lastSegment + 1}.${plan.segmentExtension}").exists() shouldBe false
                }
                manager.stopAll()
                outputDir.exists() shouldBe false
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

        test("copied hevc with ac3 and eac3") {
            listOf("ac3", "eac3").forEach { codec ->
                val file = createFile(
                    "hevc-$codec.mkv",
                    "-c:v",
                    "libx265",
                    "-preset",
                    "ultrafast",
                    "-x265-params",
                    "log-level=none:keyint=100",
                    "-c:a",
                    codec,
                )
                val capabilities = PlaybackRequest(listOf("h265"), listOf(codec)).toCapabilities()
                checkSegments(file, capabilities).method shouldBe PlaybackMethod.HLS_COPY
            }
        }

        test("copied hevc with audio that starts late or ends early") {
            val hevc = arrayOf("-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=none:keyint=100")
            val late = arrayOf("-af", "adelay=9000,atrim=start=9")
            val short = arrayOf("-af", "atrim=end=20")
            listOf("ac3", "eac3", "aac").forEach { codec ->
                listOf(late, short).forEachIndexed { i, filter ->
                    val file = createFile("gap-$i-$codec.mkv", *hevc, "-c:a", codec, *filter)
                    val capabilities = PlaybackRequest(listOf("h265"), listOf("aac", codec)).toCapabilities()
                    val plan = checkSegments(file, capabilities, audioTolerance = null)
                    plan.copyVideo shouldBe true
                    plan.copyAudio shouldBe (codec == "aac")
                }
            }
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

        test("converted audio with 6 channels and in night mode") {
            val surround = arrayOf("-af", "pan=5.1(side)|c0=c0|c1=c0|c2=c0|c3=c0|c4=c0|c5=c0", "-c:a", "ac3")
            val receiver = client.copy(outputChannels = 6)
            val hevc = arrayOf("-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=none:keyint=100")
            listOf("h264" to arrayOf("-c:v", "libx264", "-g", "120"), "hevc" to hevc).forEach { (name, video) ->
                val file = createFile("surround-$name.mkv", *video, *surround)
                listOf(client to 2, receiver to 6).forEach { (capabilities, channels) ->
                    listOf(null, AudioMode.NIGHT).forEach { mode ->
                        checkSegments(file, capabilities, mode).run {
                            copyVideo shouldBe true
                            copyAudio shouldBe false
                            audioOutput.channels shouldBe channels
                        }
                    }
                }
            }
            // The filters also have to work next to those of the video.
            val recording = createFile("surround.ts", "-c:v", "libx264", "-g", "120", *surround)
            checkSegments(recording, receiver, AudioMode.NIGHT).method shouldBe PlaybackMethod.HLS_FULL
        }

        test("mpeg-ts files are converted") {
            val file = createFile("recording.ts", "-c:v", "libx264", "-g", "120", "-c:a", "aac")
            checkSegments(file).copyVideo shouldBe false
        }

        test("converted video with copied audio") {
            listOf("mkv", "mp4").forEach { type ->
                val file =
                    createFile("hevc-aac.$type", "-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=none", "-c:a", "aac")
                val plan = checkSegments(file, clientFor("h264"))
                plan.copyVideo shouldBe false
                plan.copyAudio shouldBe true
            }
        }

        test("losslessly trimmed mp4") {
            val source = createFile("untrimmed.mp4", "-c:v", "libx264", "-g", "100", "-c:a", "aac")
            val file = dir.resolve("trimmed.mp4")
            run("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", "-ss", "3.3", "-i", "$source", "-c", "copy", "$file")
            checkSegments(file).copyVideo shouldBe false
        }

        test("video that starts later than the audio") {
            listOf("3" to "copied", "8" to "converted").forEach { (delay, name) ->
                val file = dir.resolve("late-$name.mkv")
                run(
                    "$FFMPEG_DIR/ffmpeg",
                    "-y",
                    "-loglevel",
                    "error",
                    "-itsoffset",
                    delay,
                    "-f",
                    "lavfi",
                    "-i",
                    "testsrc2=s=160x90:r=25:d=30",
                    "-f",
                    "lavfi",
                    "-i",
                    "sine=d=40",
                    "-c:v",
                    "libx264",
                    "-g",
                    "100",
                    "-c:a",
                    "aac",
                    "$file",
                )
                checkSegments(file, if (name == "copied") client else clientFor()).copyVideo shouldBe (name == "copied")
            }
        }

        test("video that ends before the audio") {
            val file = dir.resolve("long-audio.mkv")
            run(
                "$FFMPEG_DIR/ffmpeg",
                "-y",
                "-loglevel",
                "error",
                "-f",
                "lavfi",
                "-i",
                "testsrc2=s=160x90:d=30",
                "-f",
                "lavfi",
                "-i",
                "sine=d=45",
                "-c:v",
                "libx264",
                "-c:a",
                "flac",
                "$file",
            )
            val plan = checkSegments(file, clientFor())
            plan.segmentStarts.last() shouldBe 24.seconds
        }

        test("files that don't start at zero") {
            val source = createFile("zero.mkv", "-c:v", "libx264", "-g", "100", "-c:a", "aac")
            listOf("mkv", "mp4").forEach { type ->
                val file = dir.resolve("offset.$type")
                run("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", "-i", "$source", "-c", "copy", "-output_ts_offset", "7", "$file")
                checkSegments(file)
                checkSegments(file, clientFor()).copyAudio shouldBe true
            }
        }

        test("audio stays with the video at low frame rates") {
            val file = dir.resolve("slides.mkv")
            run(
                "$FFMPEG_DIR/ffmpeg",
                "-y",
                "-loglevel",
                "error",
                "-f",
                "lavfi",
                "-i",
                "testsrc2=s=160x90:r=1:d=60",
                "-f",
                "lavfi",
                "-i",
                "sine=d=60",
                "-c:v",
                "libx264",
                "-c:a",
                "aac",
                "$file",
            )
            // Packets are ordered by decoding time, which is two frames early.
            checkSegments(file, clientFor(), audioTolerance = 2.1)
        }

        test("late video that ends before the audio") {
            val file = dir.resolve("late-short.mkv")
            run(
                "$FFMPEG_DIR/ffmpeg",
                "-y",
                "-loglevel",
                "error",
                "-itsoffset",
                "8",
                "-f",
                "lavfi",
                "-i",
                "testsrc2=s=160x90:r=25:d=22",
                "-f",
                "lavfi",
                "-i",
                "sine=d=70",
                "-c:v",
                "libx264",
                "-c:a",
                "aac",
                "$file",
            )
            checkSegments(file, clientFor()).segmentStarts.last() shouldBe 24.seconds
        }

        test("fragmented mp4") {
            val file = createFile("dash.mp4", "-c:v", "libx264", "-g", "48", "-c:a", "aac", "-movflags", "dash+global_sidx")
            checkSegments(file)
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

        fun clientLimitedTo(vararg limits: VideoLimit) =
            ClientCapabilities(
                hls = listOf(
                    PlayableFormat(
                        containers = setOf("ts"),
                        video = listOf(VideoFormat("h264", limits = limits.toList())),
                        audio = listOf(AudioFormat("aac")),
                    ),
                ),
            )

        val fast = arrayOf("-c:v", "libx264", "-preset", "ultrafast", "-g", "9999", "-c:a", "aac")

        test("high frame rates are reduced") {
            listOf("120", "240").forEach { frameRate ->
                val file = createFile("fast-$frameRate.mkv", *fast, duration = 20, frameRate = frameRate)
                checkSegments(
                    file,
                    clientFor(),
                    seekTo = listOf(ZERO, 12.seconds),
                    expectedVideo = Triple(160, 90, 60),
                ).segmentStarts shouldBe listOf(ZERO, 6.seconds, 12.seconds, 18.seconds)
            }
        }

        test("video larger than 4K is scaled down") {
            val file = createFile("huge.mkv", *fast, size = "5120x2160", duration = 8, frameRate = "24")
            checkSegments(file, clientFor(), seekTo = listOf(ZERO, 7.seconds), expectedVideo = Triple(3840, 1620, 24))
        }

        test("video is scaled to the limit of the client") {
            val file = createFile("scaled.mkv", *fast, size = "1280x720", duration = 14, frameRate = "50")
            val limited = clientLimitedTo(VideoLimit(640, 360, 25), VideoLimit(320, 200, 60))
            checkSegments(file, limited, seekTo = listOf(ZERO, 7.seconds), expectedVideo = Triple(320, 180, 50))
        }

        test("a variable frame rate is limited") {
            val file = createFile(
                "variable.mp4",
                *fast,
                "-vf",
                "select=eq(mod(n\\,9)\\,0)+eq(mod(n\\,9)\\,4)",
                "-fps_mode",
                "vfr",
                duration = 14,
                frameRate = "120",
            )
            checkSegments(file, clientFor(), seekTo = listOf(ZERO, 7.seconds), expectedVideo = Triple(160, 90, 60))
        }

        test("rotated video is turned and scaled") {
            val source = createFile("unrotated.mp4", *fast, size = "640x360", duration = 14, frameRate = "25")
            val file = dir.resolve("rotated.mp4")
            run("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", "-display_rotation", "90", "-i", "$source", "-c", "copy", "$file")
            val seekTo = listOf(ZERO, 7.seconds)
            checkSegments(file, seekTo = seekTo, expectedVideo = Triple(360, 640, 25)).copyVideo shouldBe false
            checkSegments(file, clientLimitedTo(VideoLimit(320, 180, 30)), seekTo = seekTo, expectedVideo = Triple(180, 320, 25))
        }

        test("interlaced video is deinterlaced when it is encoded") {
            val file = createFile(
                "interlaced.mkv",
                "-c:v",
                "libx264",
                "-flags",
                "+ildct+ilme",
                "-x264-params",
                "tff=1",
                "-c:a",
                "aac",
                size = "160x96",
                duration = 14,
                frameRate = "25",
            )
            checkSegments(file, clientFor(), seekTo = listOf(ZERO, 7.seconds), expectedVideo = Triple(160, 96, 25))
        }

        test("a missing file can't be probed") {
            probe.probeFile(dir.resolve("missing.mkv")) shouldBe null
        }
    })
