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
package anystream.service.stream.prepared

import anystream.disc.discInputArguments
import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.PlayableFormat
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.H264_PROFILES
import anystream.service.stream.INTERRUPTED_EXIT_CODES
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.ProcessRegistry
import anystream.service.stream.createStreamPlan
import anystream.service.stream.encoding.AudioOutput
import anystream.service.stream.encoding.VideoTarget
import anystream.service.stream.encoding.chooseAudioOutput
import anystream.service.stream.encoding.fits
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.service.stream.encoding.hardware.STALLED_PROBLEM
import anystream.service.stream.encoding.hardware.VideoJob
import anystream.service.stream.encoding.hardware.VideoPipeline
import anystream.service.stream.encoding.usefulBitrate
import anystream.service.stream.isFFmpegAvailable
import anystream.service.stream.probeInBackground
import anystream.service.stream.runInBackground
import anystream.service.stream.signal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.fileStore
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS
import kotlin.time.TimeSource

/** Short enough to seek quickly, and to cut the file into segments. */
private val KEYFRAME_INTERVAL = 5.seconds

private const val MAX_FRAME_RATE = 60

/** One attempt can take longer than failures are remembered, so they could go on forever. */
private const val MAX_HARDWARE_ATTEMPTS = 3

/** ffmpeg can't tell a full disk from a broken video. */
internal const val MIN_FREE_SPACE = 500L * 1024 * 1024

/** Timestamps and the index of the file. */
private const val CONTAINER_SHARE = 0.02

/** The end of damaged files is missing, and some containers tell a wrong runtime. */
internal const val MIN_CONVERTED_SHARE = 0.9

/** The last one is usually about the consequences, and the ones before it tell what went wrong. */
private const val MAX_ERRORS = 20

/** Of `-progress`, all other lines are errors. */
private val PROGRESS_LINE = Regex("\\w+=.*")
private const val POSITION_KEY = "out_time_us="

/** What every player shows without converting it. */
private val COMMON_FORMAT = PlayableFormat(
    containers = setOf("mp4", "ts"),
    video = listOf(
        VideoFormat(
            codec = "h264",
            profiles = H264_PROFILES,
            maxLevel = 42,
            maxBitDepth = 8,
            limits = listOf(VideoLimit(1920, 1080, MAX_FRAME_RATE)),
            interlaced = false,
        ),
    ),
    audio = listOf(AudioFormat("aac", maxChannels = 2)),
)
private val COMMON_CAPABILITIES = ClientCapabilities(direct = listOf(COMMON_FORMAT), hls = listOf(COMMON_FORMAT))

/** The file can't be converted, trying again doesn't help. */
class PreparedVersionException(
    message: String,
) : Exception(message)

/** How a file is converted into an MP4 that every player supports. */
class Conversion internal constructor(
    internal val file: Path,
    internal val info: MediaInfo,
    internal val video: MediaInfo.VideoTrack,
    internal val limit: VideoLimit,
    internal val maxBitrate: Int,
    /** For all tracks of the file, in the same order. */
    internal val audio: List<AudioOutput>,
) {
    /** The file is never larger, but usually smaller. */
    val maxBytes: Long =
        ((maxBitrate.toLong() + audio.sumOf { it.bitrate }) / 8 * info.runtime.toDouble(SECONDS) * (1 + CONTAINER_SHARE)).toLong()
}

/** Converts whole files in the background, for [PreparedVersionFiles]. */
class PreparedVersionEncoder(
    private val ffmpeg: Path,
    private val probe: MediaFileProbe,
    private val hardware: HardwareConversions,
    private val processRegistry: ProcessRegistry,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** How long ffmpeg may take for the next picture or to finish the file, broken drivers wait forever. */
    internal var stallTimeout = 10.minutes

    /**
     * Null when no player needs the video of [file] to be converted for this [quality].
     *
     * @throws PreparedVersionException when the file can't be converted.
     */
    suspend fun plan(
        file: Path,
        quality: VideoQuality,
    ): Conversion? {
        val info = probe.probeInBackground(file, ffmpeg) ?: throw PreparedVersionException("Couldn't read the file")
        val video = info.video ?: throw PreparedVersionException("The file has no video")
        if (info.fits(quality) && !isConvertedForSome(file, info)) return null
        // Players choose the tracks of the original by their position.
        if (info.audioTracks.withIndex().any { (position, track) -> track.index != position }) {
            throw PreparedVersionException("The file's audio format isn't supported")
        }
        val limit = VideoLimit(quality.width, quality.height, MAX_FRAME_RATE)
        return Conversion(
            file = file,
            info = info,
            video = video,
            limit = limit,
            maxBitrate = minOf(quality.bitrate, usefulBitrate(video, limit)),
            audio = info.audioTracks.map { track ->
                chooseAudioOutput(
                    audio = MediaInfo.AudioTrack(index = track.index, codec = track.codec, channels = track.channels),
                    capabilities = COMMON_CAPABILITIES,
                    mode = null,
                    maxBitrate = quality.bitrate,
                    isLastResort = false,
                )
            },
        )
    }

    private suspend fun isConvertedForSome(
        file: Path,
        info: MediaInfo,
    ): Boolean {
        val plan = createStreamPlan(info, COMMON_CAPABILITIES, KEYFRAME_INTERVAL) {
            probe.findKeyframes(file, info, KEYFRAME_INTERVAL)
        }
        return plan.encodesVideo
    }

    /**
     * Write the converted file to [target], whose directory is only used for this.
     *
     * @param isPaused holds ffmpeg while it is true.
     * @param onProgress gets values from 0 to 1.
     * @throws PreparedVersionException when that isn't possible with this file.
     * @throws IOException for problems that have nothing to do with it, or when the computer can't pause.
     */
    suspend fun convert(
        conversion: Conversion,
        target: Path,
        isPaused: StateFlow<Boolean>,
        onProgress: (Float) -> Unit,
    ) {
        val job = VideoJob(
            file = conversion.file,
            video = conversion.video,
            target = VideoTarget.H264,
            limit = conversion.limit,
            subtitle = null,
            maxBitrate = conversion.maxBitrate,
            directory = target.parent,
        )
        var allowHardware = true
        var failedAttempts = 0
        while (true) {
            val attempt = hardware.start(job, allowHardware)
            val pipeline = attempt.pipeline
            val problem = try {
                run(conversion, pipeline, target, isPaused, onProgress) ?: break
            } finally {
                attempt.close()
            }
            if (!pipeline.encoder.isHardware) throw PreparedVersionException(problem.lines().last())
            logger.warn("Failed to convert {} with {}, trying again in another way: {}", conversion.file, pipeline.encoder, problem)
            allowHardware = attempt.avoidFailure(problem) && ++failedAttempts < MAX_HARDWARE_ATTEMPTS
        }
        val converted = probe.probeInBackground(target, ffmpeg)?.takeIf { it.video != null }
            ?: throw PreparedVersionException("Couldn't read the transcoded file")
        if (converted.runtime < conversion.info.runtime * MIN_CONVERTED_SHARE) {
            val (convertedMinutes, minutes) = listOf(converted, conversion.info).map { it.runtime.inWholeMinutes }
            throw PreparedVersionException("Transcoding stopped after $convertedMinutes of $minutes minutes")
        }
    }

    /** Returns why it failed, null when it worked. */
    private suspend fun run(
        conversion: Conversion,
        pipeline: VideoPipeline,
        target: Path,
        isPaused: StateFlow<Boolean>,
        onProgress: (Float) -> Unit,
    ): String? =
        coroutineScope {
            val started = CompletableDeferred<Process>()
            val stalled = CompletableDeferred<String>()
            var position = Duration.ZERO
            val pausing = launch(IO) {
                val process = started.await()
                var isHeld = false
                isPaused.collect { paused ->
                    if (paused == isHeld) return@collect
                    isHeld = paused
                    if (!process.signal(if (paused) "STOP" else "CONT")) throw IOException("ffmpeg can't be paused on this computer")
                }
            }
            val watching = launch(IO) {
                val process = started.await()
                var lastPosition = position
                var lastChange = TimeSource.Monotonic.markNow()
                while (true) {
                    delay(stallTimeout / 10)
                    if (position != lastPosition || isPaused.value) {
                        lastPosition = position
                        lastChange = TimeSource.Monotonic.markNow()
                    } else if (lastChange.elapsedNow() > stallTimeout) {
                        stalled.complete("$STALLED_PROBLEM $stallTimeout")
                        process.destroyForcibly()
                    }
                }
            }
            val (exitCode, message) = runInBackground(
                command = createCommand(conversion, pipeline, target),
                errors = ProcessBuilder.Redirect.PIPE,
                onStart = { process ->
                    processRegistry.add(process.toHandle())
                    started.complete(process)
                },
            ) { output ->
                val errors = ArrayDeque<String>()
                output.bufferedReader().forEachLine { line ->
                    if (!PROGRESS_LINE.matches(line)) {
                        errors += line
                        if (errors.size > MAX_ERRORS) errors.removeFirst()
                    } else if (line.startsWith(POSITION_KEY)) {
                        // Not a number before the first picture.
                        line.removePrefix(POSITION_KEY).toLongOrNull()?.microseconds?.takeIf { it > position }?.let {
                            position = it
                            onProgress((it / conversion.info.runtime).toFloat().coerceIn(0f, 1f))
                        }
                    }
                }
                errors.joinToString("\n").ifEmpty { null }
            }
            pausing.cancel()
            watching.cancel()
            when {
                stalled.isCompleted -> {
                    stalled.await()
                }

                exitCode == 0 -> {
                    null
                }

                exitCode in INTERRUPTED_EXIT_CODES -> {
                    throw IOException("ffmpeg was ended with exit code $exitCode")
                }

                withContext(IO) { target.parent.fileStore().usableSpace } < MIN_FREE_SPACE -> {
                    throw IOException("There isn't enough free space in ${target.parent}")
                }

                else -> {
                    message ?: "ffmpeg failed with exit code $exitCode"
                }
            }
        }

    private fun createCommand(
        conversion: Conversion,
        pipeline: VideoPipeline,
        target: Path,
    ): List<String> {
        val input = conversion.info.discScript ?: conversion.file
        val filters = pipeline.videoFilters + pipeline.encoderFilters
        val audioArguments = conversion.audio.flatMapIndexed { index, output ->
            listOf("-map", "0:a:$index", "-b:a:$index", "${output.bitrate}", "-ac:a:$index", "${output.channels}") +
                if (output.filters.isEmpty()) emptyList() else listOf("-filter:a:$index", output.filters.joinToString(","))
        }
        return listOf(ffmpeg.toString(), "-nostdin", "-y", "-loglevel", "error", "-nostats", "-progress", "pipe:1") +
            pipeline.inputArguments +
            discInputArguments(input) +
            listOf("-i", input.toString(), "-map", "0:${conversion.video.index}") +
            pipeline.encoderArguments +
            (if (filters.isEmpty()) emptyList() else listOf("-vf", filters.joinToString(","))) +
            listOf("-fpsmax", "$MAX_FRAME_RATE") +
            listOf("-force_key_frames", "expr:gte(t,n_forced*${KEYFRAME_INTERVAL.inWholeSeconds})") +
            audioArguments +
            // Browsers play the first one, some only when it is marked.
            (if (conversion.audio.isEmpty()) emptyList() else listOf("-c:a", "aac", "-disposition:a", "0", "-disposition:a:0", "default")) +
            // Skips anything an edit list hides before the start.
            listOf("-ss", "0", "-map_chapters", "-1", "-movflags", "+faststart", "-f", "mp4", target.toString())
    }

    /** Whether ffmpeg can be started, nothing is known about a file otherwise. */
    suspend fun isAvailable(): Boolean = isFFmpegAvailable(ffmpeg)
}
