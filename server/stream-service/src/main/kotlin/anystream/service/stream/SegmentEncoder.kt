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
import anystream.disc.discInputArguments
import anystream.models.VideoLimit
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.encoding.SubtitleOverlay
import anystream.service.stream.encoding.ToneMapper
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import anystream.service.stream.encoding.createSubtitleOverlay
import anystream.service.stream.encoding.defaultBitrate
import anystream.service.stream.encoding.encodedSize
import com.github.kokorin.jaffree.LogLevel
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffmpeg.FFmpeg
import com.github.kokorin.jaffree.ffmpeg.UrlInput
import com.github.kokorin.jaffree.ffmpeg.UrlOutput
import com.github.kokorin.jaffree.process.CommandSender
import com.github.kokorin.jaffree.process.Stopper
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import java.io.IOException
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** How far ffmpeg seeks ahead of the target when a file has b-frames and isn't an mp4. */
private val BFRAME_SEEK_OFFSET = (3_000.0 / 23).milliseconds
private val SEEK_MARGIN = 10.milliseconds

/** Files that can't be seeked accurately are read from earlier and trimmed. */
private val INACCURATE_SEEK_MARGIN = 15.seconds

/** Forced keyframes land up to one frame after the requested time. */
private val FORCED_KEYFRAME_MARGIN = 100.milliseconds

/** For files that don't tell theirs. */
private const val DEFAULT_FRAME_RATE = 24.0

private val IS_WINDOWS = System.getProperty("os.name").startsWith("Windows")

data class SegmentJob(
    val mediaFile: Path,
    val plan: StreamPlan,
    val name: String,
    val outputDir: Path,
    val startSegment: Int,
    val allowHardware: Boolean = true,
)

interface SegmentProcess {
    val command: String

    /** Null when the video is copied. */
    val videoEncoder: VideoEncoder? get() = null
    val isDone: Boolean

    /** Throws when the process failed, only valid when [isDone]. */
    fun checkResult()

    /** On Windows only supported by jellyfin-ffmpeg, other builds ignore it. */
    fun setPaused(paused: Boolean)

    /** Stop without finishing the current segment, also when the process has yet to start. */
    fun kill()
}

/** Unlike the default, stopping doesn't depend on ffmpeg reading its input. */
class KillableFFmpeg(
    executable: Path,
    private val onStart: (ProcessHandle) -> Unit = {},
) : FFmpeg(executable) {
    private val stopper = object : Stopper {
        private var process: Process? = null
        private var isStopped = false
        private var isPaused = false

        override fun graceStop() = forceStop()

        @Synchronized
        override fun forceStop() {
            isStopped = true
            process?.destroyForcibly()
        }

        @Synchronized
        override fun setProcess(process: Process) {
            this.process = process
            onStart(process.toHandle())
            if (isStopped) {
                process.destroyForcibly()
            } else if (isPaused) {
                signal("STOP")
            }
        }

        /** Also applies to a process that has yet to start. */
        @Synchronized
        fun setPaused(paused: Boolean): Boolean {
            isPaused = paused
            return signal(if (paused) "STOP" else "CONT")
        }

        private fun signal(name: String): Boolean = process?.signal(name) != false
    }

    override fun createStopper(): Stopper = stopper

    fun kill() = stopper.forceStop()

    /** Hold the whole process, not available on Windows. */
    fun setPaused(paused: Boolean) {
        val isSent = stopper.setPaused(paused)
        // One that can't be paused is noticed by its output.
        if (!isSent && !paused) throw IOException("ffmpeg could not be continued")
    }
}

fun interface SegmentEncoder {
    /** What can be used for a [StreamPlan.videoTarget] other than H.264. */
    val efficientEncoders: List<EfficientEncoder> get() = emptyList()

    /** Write segments to [SegmentJob.outputDir] until the end of the file. */
    suspend fun start(job: SegmentJob): SegmentProcess
}

@ContributesBinding(ServerScope::class)
@Inject
class FFmpegSegmentEncoder(
    private val ffmpeg: () -> KillableFFmpeg,
    private val encoderDetector: EncoderDetector,
) : SegmentEncoder {
    override val efficientEncoders: List<EfficientEncoder> get() = encoderDetector.efficientEncoders

    override suspend fun start(job: SegmentJob): SegmentProcess {
        val encoder = when {
            job.plan.copyVideo || job.plan.info.video == null -> {
                null
            }

            job.plan.usesEfficientCodec -> {
                efficientEncoders.find { it.target == job.plan.videoTarget }?.encoder
                    ?: throw IOException("Nothing can encode to ${job.plan.videoTarget}")
            }

            job.allowHardware -> {
                encoderDetector.findEncoders().first()
            }

            else -> {
                VideoEncoder.SOFTWARE
            }
        }
        val instance = ffmpeg()
        val overlay = encoder?.let { createOverlay(job, it) }
        val command = instance
            .addInput(createInput(job, encoder))
            .addOutput(createOutput(job, encoder, overlay))
            .setLogLevel(LogLevel.WARNING)
            .setOverwriteOutput(true)
        if (overlay != null) command.addOverlay(job, overlay)
        val commandString = command.buildCommandString()
        val commandSender = CommandSender()
        val isFinished = AtomicBoolean()
        val handle = command.executeAsync(
            { runnable ->
                thread(isDaemon = true, name = "ffmpeg-${job.name}") {
                    try {
                        runnable.run()
                    } finally {
                        isFinished.set(true)
                    }
                }
            },
            commandSender,
        )
        return object : SegmentProcess {
            override val command: String = commandString
            override val videoEncoder: VideoEncoder? = encoder
            override val isDone: Boolean get() = isFinished.get()

            override fun checkResult() {
                try {
                    handle.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }

            override fun setPaused(paused: Boolean) {
                if (IS_WINDOWS) commandSender.sendCommand(if (paused) "p" else "u") else instance.setPaused(paused)
            }

            override fun kill() = instance.kill()
        }
    }

    private fun createInput(
        job: SegmentJob,
        encoder: VideoEncoder?,
    ): UrlInput {
        val input = job.openInput()
        val video = job.plan.info.video
        if (encoder != null && video != null) {
            (encoderDetector.globalArguments(encoder) + encoder.decoderArguments(video)).forEach { input.addArgument(it) }
        }
        val start = job.plan.segmentStarts[job.startSegment]
        if (start > ZERO) {
            if (job.plan.copyVideo && job.plan.info.video != null) {
                input.addArgument("-noaccurate_seek")
                input.addArguments("-ss", (start + job.plan.info.seekOffset()).toSeconds())
            } else {
                input.addArguments("-ss", job.readFrom().toSeconds())
            }
        }
        return input
    }

    private fun SegmentJob.openInput(): UrlInput {
        val file = plan.info.discScript ?: mediaFile
        return UrlInput.fromPath(file).also { input -> discInputArguments(file).forEach { input.addArgument(it) } }
    }

    /** Where to start reading tracks that are encoded. */
    private fun SegmentJob.readFrom(): Duration {
        val start = plan.segmentStarts[startSegment]
        return if (plan.info.isSeekAccurate) start else (start - INACCURATE_SEEK_MARGIN).coerceAtLeast(ZERO)
    }

    private fun createOverlay(
        job: SegmentJob,
        encoder: VideoEncoder,
    ): SubtitleOverlay? {
        val video = job.plan.info.video ?: return null
        return createSubtitleOverlay(
            video = video,
            audio = job.plan.info.audio,
            subtitle = job.plan.subtitle ?: return null,
            videoFilters = createFilters(job, video),
            encoderFilter = encoder.inputFilter(job.plan.videoTarget),
            limit = job.plan.encodeLimit,
            readFrom = job.readFrom(),
        )
    }

    private fun FFmpeg.addOverlay(
        job: SegmentJob,
        overlay: SubtitleOverlay,
    ) {
        val input = job.openInput()
        overlay.inputArguments.forEach { input.addArgument(it) }
        addInput(input)
        setComplexFilter(overlay.filterComplex)
        addOutput(overlay.reader)
    }

    /** All filters but the one for the encoder. */
    private fun createFilters(
        job: SegmentJob,
        video: MediaInfo.VideoTrack,
    ): List<String> {
        val videoFilters = createVideoFilters(video, job.plan.encodeLimit)
        return if (job.plan.videoTarget == VideoTarget.HEVC_HDR10) {
            listOf(ToneMapper.KEEP_HDR10) + videoFilters
        } else {
            listOfNotNull(ToneMapper.createInputFilter(video.dynamicRange)) +
                videoFilters +
                ToneMapper.createFilters(video.dynamicRange, job.outputDir)
        }
    }

    private fun MediaInfo.seekOffset(): Duration {
        val seeksEarly = video?.hasBFrames == true && "mp4" !in formats
        return if (seeksEarly) SEEK_MARGIN + BFRAME_SEEK_OFFSET else SEEK_MARGIN
    }

    private fun createOutput(
        job: SegmentJob,
        encoder: VideoEncoder?,
        overlay: SubtitleOverlay?,
    ): UrlOutput {
        val plan = job.plan
        val extension = plan.segmentExtension
        val start = plan.segmentStarts[job.startSegment]
        val laterStarts = plan.segmentStarts.drop(job.startSegment + 1)
        val isVideoCopied = plan.copyVideo && plan.info.video != null
        val isTrimmed = start > ZERO && !isVideoCopied && !plan.info.isSeekAccurate
        // Keyframes and cuts are timed from the first video frame.
        val firstFrame = if (job.startSegment == 0) plan.info.video?.start ?: ZERO else start
        val outputDir = job.outputDir.toString().replace("%", "%%")
        val output = job.outputDir.fileSystem.getPath(outputDir, "${job.name}-%d.$extension")
        return UrlOutput.toPath(output).apply {
            plan.info.video?.let { video ->
                if (overlay == null) addMap(0, video.index.toString()) else addMap(SubtitleOverlay.VIDEO_LABEL)
                if (encoder == null) {
                    copyCodec(StreamType.VIDEO)
                    if (video.codec == "hevc") addArguments("-tag:v", "hvc1")
                } else {
                    val size = overlay?.size ?: video.encodedSize(plan.encodeLimit)
                    val frameRate = listOfNotNull(video.frameRate, plan.encodeLimit?.frameRate?.toDouble()).minOrNull()
                    val bitrate = plan.maxBitrate ?: defaultBitrate(size.width, size.height, frameRate)
                    encoder.arguments(bitrate, plan.videoTarget).forEach { addArgument(it) }
                    if (overlay == null) {
                        addArguments("-vf", (createFilters(job, video) + encoder.inputFilter(plan.videoTarget)).joinToString(","))
                    }
                    // Files with a variable frame rate can be encoded at far more than their average.
                    plan.encodeLimit?.let { addArguments("-fpsmax", it.frameRate.toString()) }
                    if (laterStarts.isNotEmpty()) {
                        // Starts of encoded segments are evenly spaced, a list could exceed the command length on Windows.
                        val first = (laterStarts.first() - firstFrame).toSeconds()
                        val interval = laterStarts.getOrNull(1)?.minus(laterStarts.first()) ?: plan.runtime
                        addArguments("-force_key_frames", "expr:gte(t,$first+n_forced*${interval.toSeconds()})")
                    }
                }
            }
            plan.info.audio?.let { audio ->
                addMap(0, audio.index.toString())
                if (plan.copyAudio) {
                    copyCodec(StreamType.AUDIO)
                    // Copied audio would start at the keyframe before the seek position.
                    if (!isVideoCopied) addArguments("-copypriorss:a", "0")
                } else {
                    val audioOutput = plan.audioOutput
                    setCodec(StreamType.AUDIO, "aac")
                    addArguments("-b:a", audioOutput.bitrate.toString())
                    addArguments("-ac:a", audioOutput.channels.toString())
                    if (audioOutput.filters.isNotEmpty()) addArguments("-af", audioOutput.filters.joinToString(","))
                }
            }
            if (start == ZERO && !isVideoCopied) {
                // Skips anything an edit list hides before the start.
                addArguments("-ss", "0")
            }
            if (isTrimmed) {
                // Trimming moves the start to zero.
                addArguments("-ss", start.toSeconds())
                addArguments("-output_ts_offset", start.toSeconds())
            }
            addArguments("-avoid_negative_ts", "0")
            addArgument("-copyts")
            addArgument("-start_at_zero")

            // Low frame rates delay the video, audio has to wait for it to end up in the same segment.
            if (!plan.copyVideo) addArguments("-max_interleave_delta", "0")
            if (encoder != null && encoder.reorderedFrames > 0) {
                // Segments are cut at the decoding time of a keyframe. Without this, their audio would end that much before
                // the next segment, which is heard when another encoder begins there.
                val delay = (encoder.reorderedFrames / (plan.frameRate ?: DEFAULT_FRAME_RATE)).seconds
                addArguments("-audio_preload", delay.inWholeMicroseconds.toString())
            }

            // The hls muxer picks different cuts after every seek, the segment muxer follows the plan.
            addArguments("-f", "segment")
            addArguments("-segment_format", if (plan.isFmp4) "mp4" else "mpegts")
            addArguments("-segment_start_number", job.startSegment.toString())
            val margin = if (plan.copyVideo) SEEK_MARGIN else FORCED_KEYFRAME_MARGIN
            val times = laterStarts.ifEmpty { listOf(plan.runtime * 2) }
            addArguments("-segment_times", times.joinToString(",") { (it - firstFrame - margin).toSeconds() })
            if (plan.isFmp4) {
                // Audio starts slightly before zero, which Android rejects.
                if (plan.info.audio != null) addArguments("-bsf:a", "noise=drop=lt(pts\\,0)")
                addArguments("-individual_header_trailer", "0")
                // frag_discont keeps the timestamps of the source when starting after a seek.
                val options = "movflags=+frag_custom+dash+delay_moov+frag_discont+negative_cts_offsets"
                if (plan.isHeaderInSegment) {
                    // The muxer only puts media after a late header when it creates fragments itself.
                    addArguments("-segment_format_options", "$options:frag_duration=1000000")
                } else {
                    addArguments("-segment_header_filename", job.outputDir.resolve("${job.name}-init.$extension").toString())
                    addArguments("-segment_format_options", options)
                }
            } else {
                addArguments("-segment_format_options", "avoid_negative_ts=disabled")
            }
        }
    }

    /** Kept short, as Windows limits the length of a command. */
    private fun Duration.toSeconds(): String {
        return "%.3f".format(Locale.ROOT, toDouble(SECONDS)).trimEnd('0').trimEnd('.')
    }
}

internal fun createVideoFilters(
    video: MediaInfo.VideoTrack,
    limit: VideoLimit?,
): List<String> {
    val isScaled = limit != null && limit.scaleFor(video) < 1
    // ffmpeg rotates the video before it is filtered.
    val size = video.encodedSize(limit)
    return listOfNotNull(
        "bwdif=mode=send_frame:deint=interlaced".takeIf { video.isInterlaced },
        when {
            isScaled -> "scale=${size.width}:${size.height}"
            listOfNotNull(video.width, video.height).any { it % 2 != 0 } -> "crop=trunc(iw/2)*2:trunc(ih/2)*2"
            else -> null
        },
    )
}
