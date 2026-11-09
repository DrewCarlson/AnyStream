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

import anystream.di.ServerScope
import com.github.kokorin.jaffree.LogLevel
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffmpeg.FFmpeg
import com.github.kokorin.jaffree.ffmpeg.UrlInput
import com.github.kokorin.jaffree.ffmpeg.UrlOutput
import com.github.kokorin.jaffree.process.CommandSender
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ExecutionException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** How far ffmpeg seeks ahead of the target when a file has b-frames and isn't an mp4. */
private val BFRAME_SEEK_OFFSET = (3_000.0 / 23).milliseconds
private val SEEK_MARGIN = 10.milliseconds

/** Files without an index are read from earlier, as decoding only starts at the next keyframe. */
private val UNINDEXED_SEEK_MARGIN = 15.seconds

/** Forced keyframes land up to one frame after the requested time. */
private val FORCED_KEYFRAME_MARGIN = 100.milliseconds

data class SegmentJob(
    val mediaFile: Path,
    val plan: StreamPlan,
    val name: String,
    val outputDir: Path,
    val startSegment: Int,
)

interface SegmentProcess {
    val command: String
    val isDone: Boolean

    /** Throws when the process failed, only valid when [isDone]. */
    fun checkResult()

    /** Only supported by jellyfin-ffmpeg, other builds ignore it. */
    fun setPaused(paused: Boolean)

    fun kill()
}

fun interface SegmentEncoder {
    /** Write segments to [SegmentJob.outputDir] until the end of the file. */
    fun start(job: SegmentJob): SegmentProcess
}

@ContributesBinding(ServerScope::class)
@Inject
class FFmpegSegmentEncoder(
    private val ffmpeg: () -> FFmpeg,
) : SegmentEncoder {
    override fun start(job: SegmentJob): SegmentProcess {
        val command = ffmpeg()
            .addInput(createInput(job))
            .addOutput(createOutput(job))
            .setLogLevel(LogLevel.WARNING)
            .setOverwriteOutput(true)
        val commandString = command.buildCommandString()
        val commandSender = CommandSender()
        val handle = command.executeAsync(commandSender)
        return object : SegmentProcess {
            override val command: String = commandString
            override val isDone: Boolean get() = handle.isDone

            override fun checkResult() {
                try {
                    handle.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }

            override fun setPaused(paused: Boolean) {
                commandSender.sendCommand(if (paused) "p" else "u")
            }

            override fun kill() = handle.forceStop()
        }
    }

    private fun createInput(job: SegmentJob): UrlInput {
        val input = UrlInput.fromPath(job.mediaFile)
        val start = job.plan.segmentStarts[job.startSegment]
        if (start > ZERO) {
            if (job.plan.copyVideo && job.plan.info.video != null) {
                input.addArgument("-noaccurate_seek")
                input.addArguments("-ss", (start + job.plan.info.seekOffset()).toSeconds())
            } else if (!job.plan.info.hasIndex) {
                input.addArguments("-ss", (start - UNINDEXED_SEEK_MARGIN).coerceAtLeast(ZERO).toSeconds())
            } else {
                input.addArguments("-ss", start.toSeconds())
            }
        }
        return input
    }

    private fun MediaInfo.seekOffset(): Duration {
        val seeksEarly = video?.hasBFrames == true && "mp4" !in formats
        return if (seeksEarly) SEEK_MARGIN + BFRAME_SEEK_OFFSET else SEEK_MARGIN
    }

    private fun createOutput(job: SegmentJob): UrlOutput {
        val plan = job.plan
        val extension = plan.segmentExtension
        val start = plan.segmentStarts[job.startSegment]
        val laterStarts = plan.segmentStarts.drop(job.startSegment + 1)
        val isTrimmed = start > ZERO && !plan.info.hasIndex
        // Trimming moves the start to zero.
        val timeOffset = if (isTrimmed) start else ZERO
        return UrlOutput.toPath(job.outputDir.resolve("${job.name}-%d.$extension")).apply {
            plan.info.video?.let { video ->
                addMap(0, video.index.toString())
                if (plan.copyVideo) {
                    copyCodec(StreamType.VIDEO)
                    if (video.codec == "hevc") addArguments("-tag:v", "hvc1")
                } else {
                    setCodec(StreamType.VIDEO, "libx264")
                    addArguments("-profile:v", "main")
                    addArguments("-pix_fmt", "yuv420p")
                    addArguments("-sc_threshold", "0")
                    if ((video.width ?: 0) % 2 != 0 || (video.height ?: 0) % 2 != 0) {
                        addArguments("-vf", "crop=trunc(iw/2)*2:trunc(ih/2)*2")
                    }
                    if (laterStarts.isNotEmpty()) {
                        addArguments("-force_key_frames", laterStarts.joinToString(",") { (it - timeOffset).toSeconds() })
                    }
                }
            }
            plan.info.audio?.let { audio ->
                addMap(0, audio.index.toString())
                if (plan.copyAudio) {
                    copyCodec(StreamType.AUDIO)
                } else {
                    setCodec(StreamType.AUDIO, "aac")
                    addArguments("-b:a", "128000")
                    addArguments("-ac:a", "2")
                }
            }
            if (isTrimmed) {
                addArguments("-ss", start.toSeconds())
                addArguments("-output_ts_offset", start.toSeconds())
            }
            addArguments("-avoid_negative_ts", "0")
            addArgument("-copyts")
            addArgument("-start_at_zero")

            // The hls muxer picks different cuts after every seek, the segment muxer follows the plan.
            addArguments("-f", "segment")
            addArguments("-segment_format", if (plan.isFmp4) "mp4" else "mpegts")
            addArguments("-segment_start_number", job.startSegment.toString())
            // Times are relative to the first video frame.
            val firstFrame = if (job.startSegment == 0) plan.info.video?.start ?: ZERO else start
            val margin = if (plan.copyVideo) SEEK_MARGIN else FORCED_KEYFRAME_MARGIN
            val times = laterStarts.ifEmpty { listOf(plan.runtime * 2) }
            addArguments("-segment_times", times.joinToString(",") { (it - firstFrame - margin).toSeconds() })
            if (plan.isFmp4) {
                addArguments("-individual_header_trailer", "0")
                addArguments("-segment_header_filename", job.outputDir.resolve("${job.name}-init.$extension").toString())
                // frag_discont keeps the timestamps of the source when starting after a seek.
                addArguments(
                    "-segment_format_options",
                    "movflags=+frag_custom+dash+delay_moov+frag_discont+negative_cts_offsets",
                )
            }
        }
    }

    private fun Duration.toSeconds(): String = "%.3f".format(Locale.ROOT, toDouble(SECONDS))
}
