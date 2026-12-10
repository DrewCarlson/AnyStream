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

import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.StreamFormat
import anystream.models.TranscodeDecision
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.encoding.AudioOutput
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.VideoTarget
import anystream.service.stream.encoding.usefulBitrate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val MIN_SEGMENT_DURATION = 2.seconds

/** Copied video with rarer keyframes is encoded, to keep segments reasonably short. */
private val MAX_COPIED_SEGMENT_DURATION = 30.seconds

/** Can't be described in a header before some of it was read. */
internal val LATE_HEADER_AUDIO = setOf("ac3", "eac3", "eac3_joc")

/** How a file is converted and where it is cut into segments. */
data class StreamPlan(
    val info: MediaInfo,
    val copyVideo: Boolean,
    val copyAudio: Boolean,
    /** The start of every segment, which are keyframes when the video is copied. */
    val segmentStarts: List<Duration>,
    /** Why the file isn't played as it is. */
    val reasons: Set<PlaybackReason> = emptySet(),
    /** What encoded video has to fit into. */
    val encodeLimit: VideoLimit? = null,
    /** The most bandwidth encoded video may use, in bits per second. */
    val maxBitrate: Int? = null,
    /** Drawn into the video, which is encoded then. */
    val subtitle: ImageSubtitle? = null,
    /** How the audio is encoded unless it is copied. */
    val audioOutput: AudioOutput = AudioOutput(),
    /** What the video is encoded to unless it is copied. */
    val videoTarget: VideoTarget = VideoTarget.H264,
    /** What the player asks for first, HLS is always possible. DASH needs [isFmp4]. */
    val format: StreamFormat = StreamFormat.HLS,
) {
    val runtime: Duration get() = info.runtime
    val encodesVideo: Boolean get() = info.video != null && !copyVideo

    /** Only hardware can encode it, and not every player that claims to play it really does. */
    val usesEfficientCodec: Boolean get() = encodesVideo && videoTarget != VideoTarget.H264

    /** Of the video that is delivered, null when it isn't known. */
    val frameRate: Double? = info.video?.frameRate?.let { minOf(it, encodeLimit?.frameRate?.toDouble() ?: it) }
    val isFmp4: Boolean = format == StreamFormat.DASH || usesEfficientCodec || (copyVideo && info.video?.codec == "hevc")

    /** AC-3 can't be described before it was read, so the first segment of every run starts with the header. */
    val isHeaderInSegment: Boolean = isFmp4 && copyAudio && info.audio?.codec in LATE_HEADER_AUDIO
    val segmentExtension: String = if (isFmp4) "mp4" else "ts"
    val lastSegment: Int get() = segmentStarts.lastIndex

    val decision: TranscodeDecision = when {
        copyVideo && copyAudio -> TranscodeDecision.DIRECT
        copyVideo -> TranscodeDecision.AUDIO_ONLY
        copyAudio -> TranscodeDecision.VIDEO_ONLY
        else -> TranscodeDecision.FULL
    }

    val method: PlaybackMethod = run {
        val copied = listOfNotNull(info.video?.let { copyVideo }, info.audio?.let { copyAudio })
        when {
            copied.all { it } -> PlaybackMethod.HLS_COPY

            // Players stop after the last method failed, and H.264 is still left.
            copied.none { it } && !usesEfficientCodec -> PlaybackMethod.HLS_FULL

            else -> PlaybackMethod.HLS_PARTIAL
        }
    }

    fun segmentAt(position: Duration): Int = segmentStarts.indexOfLast { it <= position }.coerceAtLeast(0)

    fun segmentDuration(index: Int): Duration = (segmentStarts.getOrNull(index + 1) ?: runtime) - segmentStarts[index]
}

/**
 * @param quality less than the original.
 * @param ceiling for the bitrate without a [quality], the original can fit and still need more once it is encoded.
 * @param limit for the bitrate of the whole stream.
 * @param subtitle to draw into the video.
 * @param audioMode changes the audio.
 * @param streamsSubtitle why the original isn't played, even if it could.
 * @param encoders for better codecs than H.264.
 * @param format of the stream, DASH is only possible with video.
 * @param findKeyframes only called when the client can play the video as it is.
 */
internal suspend fun createStreamPlan(
    info: MediaInfo,
    capabilities: ClientCapabilities,
    segmentDuration: Duration,
    failedMethod: PlaybackMethod? = null,
    quality: VideoQuality? = null,
    ceiling: Int? = null,
    limit: VideoQuality? = null,
    subtitle: ImageSubtitle? = null,
    audioMode: AudioMode? = null,
    streamsSubtitle: Boolean = false,
    encoders: List<EfficientEncoder> = emptyList(),
    format: StreamFormat = StreamFormat.HLS,
    findKeyframes: suspend () -> List<Duration>?,
): StreamPlan {
    fun chooseWith(
        usedEncoders: List<EfficientEncoder>,
        allowVideoCopy: Boolean,
    ) = choosePlayback(
        info = info,
        capabilities = capabilities,
        failedMethod = failedMethod,
        quality = quality,
        ceiling = ceiling,
        limit = limit,
        allowVideoCopy = allowVideoCopy,
        burnsSubtitle = subtitle != null,
        audioMode = audioMode,
        streamsSubtitle = streamsSubtitle,
        encoders = usedEncoders,
        format = format,
    )

    fun choose(allowVideoCopy: Boolean): PlaybackChoice {
        val choice = chooseWith(encoders, allowVideoCopy)
        // It can only be copied next to these codecs when every segment is known to have some of it.
        val isAudioLost = choice.videoTarget != VideoTarget.H264 &&
            choice.copyAudio &&
            info.audio?.codec in LATE_HEADER_AUDIO &&
            info.audio?.end == null
        return if (isAudioLost) chooseWith(emptyList(), allowVideoCopy) else choice
    }
    val preferred = choose(allowVideoCopy = true)
    val copiedSegments = when {
        info.video == null || !preferred.copyVideo -> null
        else -> findKeyframes()?.let { planCopiedSegments(it, info.runtime, info.video.start) }
    }
    val choice = when {
        info.video == null || !preferred.copyVideo || copiedSegments != null -> preferred
        else -> choose(allowVideoCopy = false)
    }
    val plan = StreamPlan(
        info = info,
        copyVideo = choice.copyVideo,
        copyAudio = choice.copyAudio,
        segmentStarts = copiedSegments ?: planSegments(info, segmentDuration),
        reasons = choice.reasons,
        encodeLimit = choice.encodeLimit,
        maxBitrate = choice.encodeLimit?.let { box ->
            info.video?.let { video ->
                // More doesn't help when the player only supports smaller video than the quality.
                val isSmaller = quality != null && box.scaleFor(video) < quality.scaleFor(video)
                val most = quality?.bitrate ?: ceiling ?: Int.MAX_VALUE
                val needed = if (quality == null || isSmaller) minOf(usefulBitrate(video, box, subtitle), most) else most
                val wanted = choice.videoTarget.bitrateFor(needed)
                minOf(wanted, limit?.let { streamBitrate(it.bitrate) - choice.audioBitrate(info) } ?: wanted)
            }
        },
        subtitle = subtitle,
        audioOutput = choice.audioOutput,
        videoTarget = choice.videoTarget,
        format = format,
    )
    return if (plan.isHeaderInSegment && !plan.hasAudioInEverySegment()) {
        plan.copy(copyAudio = false, reasons = plan.reasons + PlaybackReason.AUDIO_CODEC)
    } else {
        plan
    }
}

/** Copied audio has a known bitrate when it is needed here. */
private fun PlaybackChoice.audioBitrate(info: MediaInfo): Int =
    when {
        info.audio == null -> 0
        copyAudio -> info.audio.bitrate?.toInt() ?: audioOutput.bitrate
        else -> audioOutput.bitrate
    }

/** Only checks both ends, gaps between them are very rare. */
private fun StreamPlan.hasAudioInEverySegment(): Boolean {
    val audio = info.audio ?: return false
    // Not known when the probe didn't expect such segments.
    if (audio.end == null && info.video?.codec != "hevc") return false
    val firstEnd = segmentStarts.getOrNull(1) ?: runtime
    return (audio.start ?: ZERO) < firstEnd && (audio.end ?: runtime) > segmentStarts.last()
}

internal fun planSegments(
    info: MediaInfo,
    segmentDuration: Duration,
): List<Duration> {
    // Segments are cut on video frames, so none can start after the last one.
    val firstFrame = info.video?.start ?: ZERO
    val end = info.video?.run { duration?.plus(start) }?.coerceAtMost(info.runtime) ?: info.runtime
    return listOf(ZERO) + generateSequence(segmentDuration) { it + segmentDuration }
        .takeWhile { end - it >= MIN_SEGMENT_DURATION }
        .filter { it - firstFrame >= MIN_SEGMENT_DURATION || firstFrame == ZERO }
}

internal fun planCopiedSegments(
    keyframes: List<Duration>,
    runtime: Duration,
    firstFrame: Duration = ZERO,
): List<Duration>? {
    if (keyframes.isEmpty()) return null
    val starts = mutableListOf(ZERO)
    keyframes.forEach { keyframe ->
        // The first segment has to contain the first frame.
        val previous = maxOf(starts.last(), firstFrame)
        if (keyframe - previous >= MIN_SEGMENT_DURATION) starts += keyframe
    }
    val longest = (starts + runtime).zipWithNext { start, end -> end - start }.max()
    return starts.takeIf { longest <= MAX_COPIED_SEGMENT_DURATION }
}
