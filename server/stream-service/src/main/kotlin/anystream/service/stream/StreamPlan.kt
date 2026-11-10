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

import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackRequest
import anystream.models.TranscodeDecision
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val MIN_SEGMENT_DURATION = 2.seconds

/** Copied video with rarer keyframes is encoded, to keep segments reasonably short. */
private val MAX_COPIED_SEGMENT_DURATION = 30.seconds

/** Clients only report codec names, so other formats of these that decoders often reject are not copied. */
private val COPYABLE_VIDEO = setOf("h264", "hevc")
private val H264_PIXEL_FORMATS = setOf(null, "yuv420p", "yuvj420p")

/** Audio that can be copied into the HLS segments of every client that supports the codec. */
private val COPYABLE_AUDIO = setOf("aac", "ac3", "eac3")

/** How a file is converted and where it is cut into segments. */
data class StreamPlan(
    val info: MediaInfo,
    val copyVideo: Boolean,
    val copyAudio: Boolean,
    /** The start of every segment, which are keyframes when the video is copied. */
    val segmentStarts: List<Duration>,
    /** Why tracks are not copied. */
    val reasons: Set<PlaybackReason> = emptySet(),
) {
    val runtime: Duration get() = info.runtime
    val isFmp4: Boolean = copyVideo && info.video?.codec == "hevc"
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
            copied.none { it } -> PlaybackMethod.HLS_FULL
            else -> PlaybackMethod.HLS_PARTIAL
        }
    }

    fun segmentAt(position: Duration): Int = segmentStarts.indexOfLast { it <= position }.coerceAtLeast(0)

    fun segmentDuration(index: Int): Duration = (segmentStarts.getOrNull(index + 1) ?: runtime) - segmentStarts[index]
}

/** @param findKeyframes only called when the client can play the video as it is. */
internal suspend fun createStreamPlan(
    info: MediaInfo,
    request: PlaybackRequest,
    segmentDuration: Duration,
    findKeyframes: suspend () -> List<Duration>?,
): StreamPlan {
    val videoCodecs = request.supportedVideoCodecs.map(::normalizeCodecName)
    val audioCodecs = request.supportedAudioCodecs.map(::normalizeCodecName)
    val copyAudio = info.audio == null || info.audio.codec.let { it in audioCodecs && it in COPYABLE_AUDIO }
    val videoMismatch = when {
        info.video == null -> null
        info.video.codec !in videoCodecs || info.video.codec !in COPYABLE_VIDEO -> PlaybackReason.VIDEO_CODEC
        info.video.codec == "h264" && info.video.pixelFormat !in H264_PIXEL_FORMATS -> PlaybackReason.VIDEO_PROFILE
        else -> null
    }
    val copiedSegments = when {
        info.video == null || videoMismatch != null -> null
        else -> findKeyframes()?.let { planCopiedSegments(it, info.runtime, info.video.start) }
    }
    val copyVideo = info.video == null || copiedSegments != null
    return StreamPlan(
        info = info,
        copyVideo = copyVideo,
        copyAudio = copyAudio,
        segmentStarts = copiedSegments ?: planSegments(info, segmentDuration),
        reasons = setOfNotNull(
            if (copyVideo) null else videoMismatch ?: PlaybackReason.KEYFRAMES,
            if (copyAudio) null else PlaybackReason.AUDIO_CODEC,
        ),
    )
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

/** Map client codec names to the names used by ffmpeg. */
private fun normalizeCodecName(name: String): String {
    val codec = name.lowercase()
    return when {
        codec.startsWith("h265") || codec.startsWith("hevc") -> "hevc"
        codec.startsWith("avc") || codec.startsWith("h264") -> "h264"
        codec == "ac-3" -> "ac3"
        codec == "ec-3" || codec == "e-ac-3" -> "eac3"
        codec.startsWith("aac") -> "aac"
        else -> codec
    }
}
