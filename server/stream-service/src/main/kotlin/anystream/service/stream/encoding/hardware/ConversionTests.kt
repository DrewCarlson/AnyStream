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

import anystream.models.HardwareStep
import anystream.service.stream.encoding.SubtitleOverlay
import anystream.service.stream.encoding.createSubtitleOverlay
import java.nio.file.Path
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.TimeSource

/** Of the average. Every converter for HDR looks a bit different, what is more than this is broken. */
private const val MAX_LUMA_DIFFERENCE = 24.0
private const val MAX_CHROMA_DIFFERENCE = 8.0

/** What a converted file looks like. */
internal data class ConvertedVideo(
    val pictures: Int,
    val keyframes: Int,
    /** The averages of Y, U and V with 8 bits. */
    val colors: List<Double>,
)

/** One way to convert a video, [problem] is null when it worked. */
internal class ConversionAttempt(
    val pipeline: VideoPipeline,
    /** What ffmpeg was started with. */
    val arguments: List<String>,
    val duration: Duration,
    val video: ConvertedVideo?,
    val problem: String?,
)

/**
 * Converts whole files like the server does for players.
 *
 * @param directory where the converted files are written, only the last one is kept.
 * @param subtitleSource a video for lavfi that is drawn instead of a subtitle, as ffmpeg can't create those with pictures.
 */
internal class ConversionTests(
    private val runner: FFmpegRunner,
    private val directory: Path,
    private val subtitleSource: String,
) {
    /**
     * Tries again with less help of the hardware after each failure like [HardwareConversions], so only the last attempt
     * can have worked.
     *
     * @param device null for the processor.
     * @param expected the same video from the processor, null when it isn't known.
     */
    suspend fun convert(
        job: VideoJob,
        device: UsableDevice?,
        expected: ConvertedVideo?,
    ): List<ConversionAttempt> =
        buildList {
            var usable = device
            while (true) {
                val current = usable
                val attempt = convert(job, planPipeline(job, current), expected).also { add(it) }
                if (attempt.problem == null || current == null) break
                val steps = current.steps - attempt.pipeline.findSuspects(attempt.problem)
                if (HardwareStep.ENCODE !in steps || steps == current.steps) break
                usable = UsableDevice(current.detected, current.platform, current.context, steps)
            }
        }

    private suspend fun convert(
        job: VideoJob,
        pipeline: VideoPipeline,
        expected: ConvertedVideo?,
    ): ConversionAttempt {
        val target = directory.resolve("converted.mp4")
        val arguments = createArguments(job, pipeline, target)
        val start = TimeSource.Monotonic.markNow()
        val result = runner.run(arguments)
        val duration = start.elapsedNow()
        val video = if (result.problem == null) read(target) else null
        return ConversionAttempt(pipeline, arguments, duration, video, result.problem ?: findProblem(video, expected))
    }

    private fun createArguments(
        job: VideoJob,
        pipeline: VideoPipeline,
        target: Path,
    ): List<String> {
        val overlay = job.subtitle?.let { subtitle ->
            createSubtitleOverlay(
                video = job.video,
                audio = null,
                subtitle = subtitle,
                videoFilters = pipeline.videoFilters,
                encoderFilter = pipeline.encoderFilters.joinToString(","),
                limit = job.limit,
                readFrom = ZERO,
                hardware = pipeline.overlay,
            )
        }
        val filters = pipeline.videoFilters + pipeline.encoderFilters
        val filterArguments = when {
            overlay != null -> {
                listOf("-f", "lavfi", "-i", subtitleSource, "-filter_complex", overlay.filterComplex) +
                    listOf("-map", "[${SubtitleOverlay.VIDEO_LABEL}]")
            }

            filters.isEmpty() -> {
                emptyList()
            }

            else -> {
                listOf("-vf", filters.joinToString(","))
            }
        }
        return listOf("-y") + pipeline.inputArguments + listOf("-i", job.file.toString()) + filterArguments +
            pipeline.encoderArguments + listOf("-force_key_frames", "expr:gte(t,n_forced)", target.toString())
    }

    /** Null when [file] can't be read. */
    suspend fun read(file: Path): ConvertedVideo? {
        val pictures = runner.run(listOf("-i", file.toString(), "-vf", READ_PICTURE.joinToString(","), "-f", "null", "-"))
        // Lists the keyframes.
        val packets = runner.run(listOf("-i", file.toString(), "-c", "copy", "-bsf:v", "noise=drop=not(key)", "-f", "framecrc", "-"))
        if (pictures.problem != null || packets.problem != null) return null
        val values = PICTURE_VALUE.findAll(pictures.output).groupBy({ it.groupValues[1] }, { it.groupValues[2].toDouble() })
        return ConvertedVideo(
            pictures = values["Y"].orEmpty().size,
            keyframes = packets.output.lines().count { it.startsWith("0,") },
            colors = listOf("Y", "U", "V").map { values[it].orEmpty().average() },
        )
    }

    private fun findProblem(
        video: ConvertedVideo?,
        expected: ConvertedVideo?,
    ): String? {
        if (video == null) return "The converted file can't be read"
        if (expected == null) return null
        val (luma, blue, red) = video.colors.zip(expected.colors) { actual, other -> abs(actual - other) }
        return when {
            // The first or last one can be lost by rounding.
            abs(video.pictures - expected.pictures) > 1 -> "${video.pictures} instead of ${expected.pictures} pictures"

            video.keyframes < expected.keyframes -> "${video.keyframes} instead of ${expected.keyframes} keyframes"

            luma <= MAX_LUMA_DIFFERENCE && maxOf(blue, red) <= MAX_CHROMA_DIFFERENCE -> null

            else -> "The colors are wrong, ${video.colors} instead of ${expected.colors}"
        }
    }
}
