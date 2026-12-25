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
import anystream.models.HardwareStep
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ToneMapper
import anystream.service.stream.encoding.VideoTarget
import java.nio.file.Path
import kotlin.time.DurationUnit.SECONDS
import kotlin.time.TimeSource

private val TEST_SIZE = FrameSize(1280, 720)

/** Some hardware doesn't decode anything smaller than a part of this. */
private const val TEST_VIDEO = "color=c=gray:s=1280x720:r=24:d=0.5"

/** Grey pictures should stay grey, broken drivers make them green or black without an error. */
private val VISIBLE_LUMA = 40.0..230.0
private val NEUTRAL_CHROMA = 112.0..144.0

/** The same grey in HDR becomes brighter, unless a driver ignores that it should be converted. Read as HDR10, HLG gets too bright. */
private val TONE_MAPPED_LUMA = mapOf(
    DynamicRange.HDR10 to 145.0..205.0,
    DynamicRange.HLG to 130.0..165.0,
    DynamicRange.DOLBY_VISION to 145.0..205.0,
)

/** Half transparent white on black. It is too bright or too dark when the filter expects another kind of transparency. */
private val OVERLAID_LUMA = 100.0..160.0
internal val PICTURE_VALUE = Regex("""lavfi\.signalstats\.([YUV])AVG=([\d.]+)""")
internal val READ_PICTURE = listOf("format=yuv420p", "signalstats", "metadata=mode=print:file=-")

/** The video that measures the speed. The same second is repeated, as creating it can take longer than encoding it. */
private const val SPEED_TEST_SECONDS = 10
private const val SPEED_TEST_FRAMES = 24 * SPEED_TEST_SECONDS
private val SPEED_TEST_SIZE = FrameSize(1920, 1080)

private const val ENCODER_TEST_SECONDS = 2

/** What x265 writes into files, which some tone mapping filters need. The peak is 1000 nits. */
private const val X265_PARAMS = "log-level=none:hdr10=1:max-cll=1000,400:" +
    "master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1)"

/**
 * Encoders take the colors from the pictures, not from the options. Fully saturated colors don't exist in SDR when they are
 * read as BT.2020, and each converter replaces them with others. These are as strong as in real videos.
 */
private const val HDR10_COLORS = "hue=s=0.15,${ToneMapper.KEEP_HDR10}"

/** All that a test file can be made for. Hardware for others is trusted, as a failure while playing is no problem. */
private val SAMPLES: List<Sample> = listOf(
    Sample(DecoderFormat("h264"), "libx264"),
    Sample(DecoderFormat("h264", bitDepth = 10), "libx264"),
    Sample(DecoderFormat("h264", isInterlaced = true), "libx264", "-flags", "+ildct+ilme", "-x264-params", "tff=1"),
    Sample(DecoderFormat("hevc"), "libx265", "-x265-params", "log-level=none"),
    Sample(
        DecoderFormat("hevc", bitDepth = 10),
        "libx265",
        "-x265-params",
        X265_PARAMS,
        filter = HDR10_COLORS,
    ),
    Sample(DecoderFormat("vp9"), "libvpx-vp9", "-deadline", "realtime"),
    Sample(DecoderFormat("vp9", bitDepth = 10), "libvpx-vp9", "-deadline", "realtime", "-profile:v", "2"),
    Sample(DecoderFormat("av1"), "libsvtav1"),
    Sample(DecoderFormat("av1", bitDepth = 10), "libsvtav1"),
    Sample(DecoderFormat("mpeg2video"), "mpeg2video"),
    Sample(DecoderFormat("mpeg2video", isInterlaced = true), "mpeg2video", "-flags", "+ildct+ilme"),
)

/** Can't be created, the files are trusted. */
private val UNTESTED_FORMATS = listOf(DecoderFormat("vc1"))

private class Sample(
    val format: DecoderFormat,
    val encoder: String,
    vararg options: String,
    val filter: String = "null",
) {
    val arguments: List<String> = options.toList()
}

/** Creates files that show [content] in [directory], as far as [build] has encoders for them. */
internal suspend fun FFmpegRunner.createSamples(
    build: FFmpegBuild,
    directory: Path,
    content: String = TEST_VIDEO,
): Map<DecoderFormat, Path> =
    SAMPLES
        .filter { it.encoder in build.encoders }
        .mapNotNull { sample ->
            val file = directory.resolve("${sample.format.toString().replace(' ', '-')}.mkv")
            val pixelFormat = if (sample.format.bitDepth > 8) "yuv420p10le" else "yuv420p"
            val frames = if (sample.format.isInterlaced) "setfield=tff" else "null"
            val arguments = listOf("-y", "-f", "lavfi", "-i", content, "-vf", "format=$pixelFormat,$frames,${sample.filter}") +
                listOf("-c:v", sample.encoder) + sample.arguments + file.toString()
            (sample.format to file).takeIf { run(arguments).problem == null }
        }.toMap()

/** Tries what a device can do, one thing after the other. */
internal class DeviceTests(
    private val runner: FFmpegRunner,
    private val build: FFmpegBuild,
    private val platform: HardwarePlatform,
) {
    /** Whether it encodes to H.264, without which it isn't used at all. */
    suspend fun testEncoder(device: HardwareDevice): DetectedDevice {
        val result = testEncoder(device, isLowPower = false)
        val problem = result ?: return DetectedDevice(device, platform.encoder, steps = setOf(HardwareStep.ENCODE))
        if (platform.hasLowPowerMode && testEncoder(device, isLowPower = true) == null) {
            return DetectedDevice(device, platform.encoder, steps = setOf(HardwareStep.ENCODE), needsLowPower = true)
        }
        return DetectedDevice(device, platform.encoder, problems = mapOf(platform.encoder.codec to problem))
    }

    /** Returns the problem. */
    private suspend fun testEncoder(
        device: HardwareDevice,
        isLowPower: Boolean,
    ): String? {
        val context = HardwareContext(device, build, isLowPower)
        return testEncoder(context, platform.encoderUploadFilters(context, VideoTarget.H264))
    }

    private suspend fun testEncoder(
        context: HardwareContext,
        filters: List<String>,
    ): String? {
        val source = "testsrc2=s=640x360:r=24:d=$ENCODER_TEST_SECONDS"
        return encode(context, source, filters.joinToString(","), 2_000_000, VideoTarget.H264, ENCODER_TEST_SECONDS)
    }

    /** Encodes a video with a forced keyframe in every second. Returns the problem. */
    private suspend fun encode(
        context: HardwareContext,
        source: String,
        filter: String,
        bitrate: Int,
        target: VideoTarget,
        seconds: Int,
    ): String? {
        val arguments = platform.deviceArguments(context, setOf(HardwareStep.ENCODE)) +
            listOf("-f", "lavfi", "-i", source, "-vf", filter) +
            platform.encoderArguments(context, bitrate, target) +
            listOf("-force_key_frames", "expr:gte(t,n_forced)") +
            // Lists the keyframes.
            listOf("-bsf:v", "noise=drop=not(key)", "-f", "framecrc", "-")
        val result = runner.run(arguments)
        if (result.problem != null) return result.problem
        // Some versions ignore that a keyframe is needed, and segments can't start without one.
        val keyframes = result.output.lines().count { it.startsWith("0,") }
        return if (keyframes < seconds) "Only $keyframes of $seconds keyframes were created" else null
    }

    /** Everything but the encoders for other targets, for a device that encodes to H.264. */
    suspend fun testSteps(
        detected: DetectedDevice,
        samples: Map<DecoderFormat, Path>,
    ): DetectedDevice {
        val context = HardwareContext(detected.device, build, detected.needsLowPower)
        val encoderFilters = platform.encoderFilters(context, VideoTarget.H264)
        if (encoderFilters.isNotEmpty()) {
            // The other steps are no use when their pictures can't reach the encoder.
            testEncoder(context, platform.uploadFilters(context, 8) + encoderFilters)?.let { problem ->
                return detected.copy(problems = detected.problems + ("Encode hardware frames" to problem))
            }
        }
        val problems = detected.problems.toMutableMap()
        val steps = detected.steps.toMutableSet()

        suspend fun test(
            name: String,
            arguments: List<String>?,
            reads: Boolean = true,
            luma: ClosedFloatingPointRange<Double> = VISIBLE_LUMA,
        ): Boolean {
            val problem = if (arguments == null) return false else findPictureProblem(arguments, reads, luma) ?: return true
            problems[name] = problem
            return false
        }

        val decoders = (SAMPLES.map { it.format } + UNTESTED_FORMATS)
            .filter { it.codec in platform.decodedCodecs && (platform.keepsFieldOrder || !it.isInterlaced) }
            .filterTo(mutableSetOf()) { format ->
                val sample = samples[format] ?: return@filterTo !format.isInterlaced
                test("Decode $format", decoderTest(context, format, sample), platform.decoderArguments(context, format.codec, true) != null)
            }
        if (decoders.isNotEmpty()) steps += HardwareStep.DECODE
        if (test("Deinterlace", filterTest(context, HardwareStep.DEINTERLACE, 8, platform.deinterlaceFilters(context), "setfield=tff"))) {
            steps += HardwareStep.DEINTERLACE
        }
        val scaling = platform.scaleFilters(context, TEST_SIZE, FrameSize(640, 360), bitDepth = 8)
        if (test("Scale", filterTest(context, HardwareStep.SCALE, scaling?.bitDepth ?: 8, scaling?.filters))) steps += HardwareStep.SCALE
        val ranges = DynamicRange.entries.minus(DynamicRange.SDR).filterTo(mutableSetOf()) { range ->
            val arguments = toneMapTest(context, range, samples[DecoderFormat("hevc", bitDepth = 10)])
            test("Tone map $range to SDR", arguments, luma = TONE_MAPPED_LUMA.getValue(range))
        }
        if (ranges.isNotEmpty()) steps += HardwareStep.TONE_MAP
        if (test("Burn in subtitles", overlayTest(context), luma = OVERLAID_LUMA)) steps += HardwareStep.OVERLAY
        return detected.copy(steps = steps, decoders = decoders, toneMappedRanges = ranges, problems = problems)
    }

    /** Null when the pictures look as they should. */
    private suspend fun findPictureProblem(
        arguments: List<String>,
        reads: Boolean,
        luma: ClosedFloatingPointRange<Double>,
    ): String? {
        val result = runner.run(arguments + listOf("-frames:v", "5", "-f", "null", "-"))
        if (result.problem != null || !reads) return result.problem
        val values = PICTURE_VALUE.findAll(result.output).associate { it.groupValues[1] to it.groupValues[2].toDouble() }
        val isGrey = values["Y"]?.let { it in luma } == true &&
            listOf("U", "V").all { name -> values[name]?.let { it in NEUTRAL_CHROMA } == true }
        return if (isGrey) null else "The colors are wrong: $values"
    }

    /** Pictures of the software can't be downloaded, so this fails when it does the work. */
    private fun decoderTest(
        context: HardwareContext,
        format: DecoderFormat,
        sample: Path,
    ): List<String>? {
        val surfaces = platform.decoderArguments(context, format.codec, keepsSurfaces = true)
        val decoder = surfaces ?: platform.decoderArguments(context, format.codec, keepsSurfaces = false) ?: return null
        val filters = if (surfaces == null) listOf("null") else platform.downloadFilters(context, format.bitDepth) + READ_PICTURE
        return platform.deviceArguments(context, setOf(HardwareStep.DECODE)) + decoder +
            listOf("-i", sample.toString(), "-vf", filters.joinToString(","))
    }

    /** @param bitDepth of what leaves the [filters]. */
    private fun filterTest(
        context: HardwareContext,
        step: HardwareStep,
        bitDepth: Int,
        filters: List<String>?,
        preparation: String = "null",
    ): List<String>? {
        val all = listOf(preparation) + platform.uploadFilters(context, 8) + (filters ?: return null) +
            platform.downloadFilters(context, bitDepth) + READ_PICTURE
        return platform.deviceArguments(context, setOf(step)) + listOf("-f", "lavfi", "-i", TEST_VIDEO, "-vf", all.joinToString(","))
    }

    private fun toneMapTest(
        context: HardwareContext,
        range: DynamicRange,
        sample: Path?,
    ): List<String>? {
        val filters = platform.toneMapFilters(context, range) ?: return null
        val input = if (sample == null) listOf("-f", "lavfi", "-i", TEST_VIDEO) else listOf("-i", sample.toString())
        val all = listOfNotNull(ToneMapper.createHardwareFilter(range)) + platform.uploadFilters(context, 10) + filters +
            platform.downloadFilters(context, 8) + READ_PICTURE
        return platform.deviceArguments(context, setOf(HardwareStep.TONE_MAP)) + input + listOf("-vf", all.joinToString(","))
    }

    private fun overlayTest(context: HardwareContext): List<String>? {
        val overlay = platform.overlay(context) ?: return null
        val black = "color=c=black:s=1280x720:r=24:d=0.5"
        val subtitle = "color=c=white@0.5:s=1280x720:r=24:d=0.5,format=yuva420p"
        val video = (platform.uploadFilters(context, 8) + overlay.videoFilters).joinToString(",")
        val result = (listOf(overlay.filter) + platform.downloadFilters(context, 8) + READ_PICTURE).joinToString(",")
        val drawn = overlay.subtitleFilters.ifEmpty { listOf("null") }.joinToString(",")
        val graph = "[0:v]$video[main];[1:v]$drawn[subtitles];[main][subtitles]$result"
        return platform.deviceArguments(context, setOf(HardwareStep.OVERLAY)) +
            listOf("-f", "lavfi", "-i", black, "-f", "lavfi", "-i", subtitle, "-filter_complex", graph)
    }

    /** Adds the targets other than H.264. Nothing else should run meanwhile, as the speed is measured. */
    suspend fun testTargets(detected: DetectedDevice): DetectedDevice {
        val context = HardwareContext(detected.device, build, detected.needsLowPower)
        val problems = detected.problems.toMutableMap()
        val pixelRates = mutableMapOf<VideoTarget, Double>()
        VideoTarget.entries
            .minus(VideoTarget.H264)
            .filter { platform.encoder.codecFor(it) in build.encoders }
            .forEach { target ->
                val source = SPEED_TEST_SIZE.run { "testsrc2=s=${width}x$height:r=24:d=1" }
                val filters = listOf("loop=loop=${SPEED_TEST_SECONDS - 1}:size=24") + platform.encoderUploadFilters(context, target)
                val start = TimeSource.Monotonic.markNow()
                val problem = encode(context, source, filters.joinToString(","), 6_000_000, target, SPEED_TEST_SECONDS)
                val seconds = start.elapsedNow().toDouble(SECONDS)
                if (problem == null) {
                    pixelRates[target] = SPEED_TEST_SIZE.width.toDouble() * SPEED_TEST_SIZE.height * SPEED_TEST_FRAMES / seconds
                } else {
                    problems["$target"] = problem
                }
            }
        return detected.copy(pixelRates = pixelRates, problems = problems)
    }
}
