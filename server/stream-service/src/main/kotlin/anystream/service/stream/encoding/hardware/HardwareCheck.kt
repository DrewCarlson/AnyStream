/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.stream.encoding.hardware

import anystream.models.DynamicRange
import anystream.models.VideoLimit
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import anystream.service.stream.probeInBackground
import anystream.util.ignoreFailure
import com.github.kokorin.jaffree.ffprobe.FFprobe
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit.SECONDS

/** Small computers need long for the videos that the processor creates and converts. */
private val TIMEOUT = 5.minutes

private const val SECONDS_PER_VIDEO = 4
private const val VIDEO = "testsrc2=s=1920x1080:r=24:d=$SECONDS_PER_VIDEO"
private const val SUBTITLE = "color=c=white@0.5:s=1920x1080:r=24:d=$SECONDS_PER_VIDEO,format=yuva420p"
private const val MAX_BITRATE = 6_000_000
private val SMALLER = VideoLimit(1280, 720, 60)

/** What drivers create in Linux, containers only have those that they were given. */
private val DEVICE_FILES = listOf(
    "/dev/dri",
    "/dev/kfd",
    "/dev/nvidia0",
    "/dev/nvidiactl",
    "/dev/nvidia-uvm",
    "/dev/mpp_service",
    "/dev/rga",
    "/dev/dma_heap",
    "/dev/mali0",
    "/dev/video10",
    "/dev/video11",
    "/dev/video12",
).map(Path::of)

/**
 * Finds out for people what the hardware of their computer can do. Unlike the [DeviceTests] at every start, it converts
 * longer videos in all ways that the server knows, compares them with those of the processor, and explains every failure.
 */
class HardwareCheck internal constructor(
    private val ffmpeg: Path,
    private val runner: FFmpegRunner,
    private val detector: EncoderDetector,
    private val probe: MediaFileProbe,
    private val report: (String) -> Unit,
) {
    /**
     * @param ffmpeg the program, ffprobe has to be next to it.
     * @param report gets one line after the other.
     */
    constructor(
        ffmpeg: Path,
        report: (String) -> Unit,
    ) : this(
        ffmpeg = ffmpeg,
        runner = FFmpegProcessRunner(ffmpeg, TIMEOUT),
        detector = EncoderDetector(ffmpeg),
        probe = MediaFileProbe { FFprobe.atPath(ffmpeg.parent) },
        report = report,
    )

    private class Video(
        val name: String,
        val job: VideoJob,
    )

    /** Returns whether there is hardware and all that the detection found works. Takes some minutes. */
    suspend fun run(): Boolean {
        printComputer()
        report("Testing your hardware. This takes a minute…")
        detector.detectCapabilities()
        val build = detector.build
        if (build == null) {
            report("Couldn't start $ffmpeg.")
            return false
        }
        report("FFmpeg ${build.version}")
        val devices = detector.findDevices().filter { it.isWorking || it.device.isFound }
        devices.forEach { printDevice(it) }
        val working = devices.filter { it.isWorking }
        if (working.isEmpty()) {
            report("")
            report("No supported hardware found. The CPU will transcode all videos.")
            if (devices.isEmpty()) printUnfound(build)
            return false
        }
        val directory = withContext(IO) { createTempDirectory("hardware-check") }
        var failures = 0
        try {
            report("")
            report("Creating test videos…")
            val videos = createVideos(build, directory)
            val tests = ConversionTests(runner, directory, SUBTITLE)
            for (video in videos) {
                val usable = working.filter { it.supports(video.job.target) }
                if (usable.isNotEmpty()) failures += convert(tests, video, usable, build)
            }
        } finally {
            // The commands of the report need them.
            if (failures == 0) ignoreFailure { directory.deleteRecursively() }
        }
        report("")
        report(if (failures == 0) "All transcoding tests passed." else "$failures transcoding tests failed. Their files are in $directory")
        return failures == 0
    }

    private fun printComputer() {
        report("${System.getProperty("os.name")} ${System.getProperty("os.version")}, ${System.getProperty("os.arch")}")
        val files = DEVICE_FILES.filter { it.exists() }.flatMap { file ->
            if (!file.isDirectory()) return@flatMap listOf(file)
            runCatching { file.listDirectoryEntries() }.getOrDefault(emptyList()).filterNot { it.isDirectory() }
        }
        files.sorted().forEach { file ->
            val access = if (file.isUsable) "is accessible" else "IS NOT ACCESSIBLE, it belongs to the group ${file.findGroup() ?: "?"}"
            report("$file $access")
        }
    }

    /** Hardware that is only tried isn't listed otherwise, as most computers don't have it. */
    private suspend fun printUnfound(build: FFmpegBuild) {
        val devices = detector.findDevices()
        if (devices.isEmpty()) {
            val names = VideoEncoder.entries.filter { it.isHardware }.map { it.codec }
            report("FFmpeg ${build.version} doesn't support any of ${names.joinToString()}")
        }
        devices.forEach { device -> report("  ${device.device.name}: ${device.problems.values.joinToString().lines().first()}") }
    }

    private fun printDevice(device: DetectedDevice) {
        report("")
        report(
            "${device.device.name} [${device.device.id}]" + device.device.driver
                ?.let { ", driver $it" }
                .orEmpty(),
        )
        device.findHint()?.let { report("  $it") }
        if (device.isWorking) {
            report("  Supported steps: ${device.steps.sorted().joinToString()}")
            report("  Decodes: ${device.decoders.joinToString().ifEmpty { "nothing" }}")
            report("  Tone maps to SDR: ${device.toneMappedRanges.joinToString().ifEmpty { "nothing" }}")
            val targets = VideoTarget.entries.filter(device::supports)
            report("  Encodes: ${targets.joinToString()}" + if (device.needsLowPower) " with low power" else "")
        }
        device.problems.forEach { (name, problem) ->
            report("  $name failed:")
            problem.shorten().forEach { report("    $it") }
        }
    }

    private suspend fun createVideos(
        build: FFmpegBuild,
        directory: Path,
    ): List<Video> {
        val samples = runner.createSamples(build, directory, VIDEO)
        if (samples.isEmpty()) throw IOException("This version of FFmpeg can't create the test videos")
        val jobs = samples.mapNotNull { (format, file) ->
            val video = probe.probeInBackground(file, ffmpeg)?.video ?: return@mapNotNull null
            format to VideoJob(file, video, VideoTarget.H264, SMALLER, subtitle = null, MAX_BITRATE, directory)
        }
        val sdr = jobs.find { (format) -> format == DecoderFormat("h264") }?.second
        val hdr = jobs.find { (format) -> format == DecoderFormat("hevc", bitDepth = 10) }?.second
        val hlg = hdr?.let { createHlg(it, directory) }
        val subtitle = ImageSubtitle(streamIndex = 0, canvas = FrameSize(1920, 1080))
        return jobs.map { (format, job) -> Video("$format${job.describeRange()}", job) } + listOfNotNull(
            sdr?.let { Video("h264 without scaling", it.copy(limit = null)) },
            sdr?.let { Video("h264 with a subtitle", it.copy(subtitle = subtitle)) },
            sdr?.let { Video("h264 with a subtitle, without scaling", it.copy(subtitle = subtitle, limit = null)) },
            hdr?.let { Video("hevc 10 bit HDR10 without scaling", it.copy(limit = null)) },
            hlg?.let { Video("hevc 10 bit HLG", it) },
            hdr?.let { Video("hevc 10 bit HDR10 with a subtitle", it.copy(subtitle = subtitle)) },
            sdr?.copy(target = VideoTarget.HEVC)?.let { Video("h264", it) },
            sdr?.copy(target = VideoTarget.AV1)?.let { Video("h264", it) },
            hdr?.copy(target = VideoTarget.HEVC_HDR10)?.let { Video("hevc 10 bit HDR10", it) },
        )
    }

    /** The same video marked as HLG. The colors look odd, but the same as from the processor. */
    private suspend fun createHlg(
        hdr: VideoJob,
        directory: Path,
    ): VideoJob? {
        val file = directory.resolve("hlg.mkv")
        val filter = "hevc_metadata=transfer_characteristics=18"
        val result = runner.run(listOf("-y", "-i", hdr.file.toString(), "-c", "copy", "-bsf:v", filter, file.toString()))
        return hdr.copy(file = file, video = hdr.video.copy(dynamicRange = DynamicRange.HLG)).takeIf { result.problem == null }
    }

    private fun VideoJob.describeRange(): String = if (video.dynamicRange == DynamicRange.SDR) "" else " ${video.dynamicRange}"

    /** Returns how often it failed, including the processor, whose result is needed for the comparison. */
    private suspend fun convert(
        tests: ConversionTests,
        video: Video,
        devices: List<DetectedDevice>,
        build: FFmpegBuild,
    ): Int {
        report("")
        report("${video.name} to ${video.job.target}")
        var failures = 0
        val expected = if (video.job.target == VideoTarget.H264) {
            val attempt = tests.convert(video.job, device = null, expected = null).single()
            printAttempt("CPU", attempt)
            if (attempt.problem != null) failures++
            attempt.video
        } else {
            // The processor only encodes to H.264. The colors stay as they are in the file, but it has fewer keyframes.
            val original = tests.read(video.job.file)
            if (original == null) {
                report("  FAILED CPU: Couldn't read the test video")
                failures++
            }
            original?.copy(keyframes = SECONDS_PER_VIDEO)
        }
        for (device in devices) {
            val platform = detector.findPlatform(device.encoder) ?: continue
            val context = HardwareContext(device.device, build, device.needsLowPower)
            val attempts = tests.convert(video.job, UsableDevice(device, platform, context, device.steps), expected)
            attempts.forEach { printAttempt(device.device.id, it) }
            failures += attempts.count { it.problem != null }
        }
        return failures
    }

    private fun printAttempt(
        name: String,
        attempt: ConversionAttempt,
    ) {
        val steps = attempt.pipeline.steps
            .sorted()
            .joinToString()
            .ifEmpty { "no hardware steps" }
        val speed = "%.1f".format(Locale.ROOT, SECONDS_PER_VIDEO / attempt.duration.toDouble(SECONDS))
        val colors = attempt.video
            ?.colors
            ?.takeIf { colors -> colors.none(Double::isNaN) }
            ?.joinToString("/") { it.roundToInt().toString() }
        val details = if (attempt.problem == null) ", ${speed}x, colors $colors" else ""
        report("  ${if (attempt.problem == null) "OK    " else "FAILED"} $name: $steps$details")
        if (attempt.problem == null) return
        attempt.problem.shorten().forEach { report("    $it") }
        report("    ${(listOf(ffmpeg.toString()) + QUIET_OPTIONS + attempt.arguments).joinToString(" ") { it.quoteForShell() }}")
    }
}

private const val MAX_PROBLEM_LINES = 6
private const val MAX_PROBLEM_LENGTH = 200
private val ADDRESS = Regex(""" @ 0x[0-9a-f]+""")

/** ffmpeg repeats the same errors for every picture. */
internal fun String.shorten(): List<String> {
    return lines()
        .map { it.replace(ADDRESS, "").trimEnd().take(MAX_PROBLEM_LENGTH) }
        .filter { it.isNotBlank() }
        .distinct()
        .take(MAX_PROBLEM_LINES)
}

private val PLAIN_ARGUMENT = Regex("""[\w./:=,@%+-]+""")

/** For the shells of Linux and macOS. */
private fun String.quoteForShell(): String = if (PLAIN_ARGUMENT.matches(this)) this else "'${replace("'", "'\\''")}'"
