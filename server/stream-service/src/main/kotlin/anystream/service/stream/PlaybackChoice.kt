/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.StreamFormat
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.encoding.AudioOutput
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.VideoTarget
import anystream.service.stream.encoding.chooseAudioOutput
import anystream.service.stream.encoding.exceeds
import anystream.service.stream.encoding.holds
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val FRAME_RATE_TOLERANCE = 0.5

/** ffprobe doesn't know the level of these. */
private val CODECS_WITHOUT_LEVEL = setOf("vp8", "vp9")

/** For clients that don't state any, larger H.264 is rarely playable. */
internal val DEFAULT_ENCODE_LIMIT = VideoLimit(3840, 2160, 60)

/** The part of the bandwidth that audio may use to be copied. */
private const val COPIED_AUDIO_SHARE = 0.1

/** The part of the bandwidth that MPEG-TS needs around the tracks. */
private const val CONTAINER_SHARE = 0.05

/** How to play a file. Tracks that don't exist count as copied. */
internal data class PlaybackChoice(
    val isDirect: Boolean,
    val copyVideo: Boolean,
    val copyAudio: Boolean,
    /** What the encoded video has to fit into, null when it isn't encoded. */
    val encodeLimit: VideoLimit?,
    /** How the audio is encoded unless it is copied. */
    val audioOutput: AudioOutput,
    /** Why the file isn't played as it is. */
    val reasons: Set<PlaybackReason>,
    /** What the video is encoded to unless it is copied. */
    val videoTarget: VideoTarget = VideoTarget.H264,
)

/**
 * Prefer the original file, then its tracks in a stream, and encode the tracks that can't be played.
 *
 * @param failedMethod only methods after this one are chosen.
 * @param quality less than the original, which isn't played directly then.
 * @param ceiling for the bitrate without a [quality], when the original fits.
 * @param limit for the bitrate of the whole stream, and what encoded video has to fit into because of it.
 * @param allowVideoCopy false when the video can't be cut into segments.
 * @param burnsSubtitle whether a subtitle is drawn into the video, which has to be encoded then.
 * @param audioMode changes the audio, which has to be encoded then.
 * @param streamsSubtitle whether a text subtitle has to be next to the video, which original files don't allow.
 * @param encoders for better codecs than H.264, which is all that is used after something else failed.
 * @param format of the stream.
 */
internal fun choosePlayback(
    info: MediaInfo,
    capabilities: ClientCapabilities,
    failedMethod: PlaybackMethod? = null,
    quality: VideoQuality? = null,
    ceiling: Int? = null,
    limit: VideoQuality? = null,
    allowVideoCopy: Boolean = true,
    burnsSubtitle: Boolean = false,
    audioMode: AudioMode? = null,
    streamsSubtitle: Boolean = false,
    encoders: List<EfficientEncoder> = emptyList(),
    format: StreamFormat = StreamFormat.HLS,
): PlaybackChoice {
    val formats = capabilities.playableIn(format)
    val directMismatches = directMismatches(info, capabilities)
    val changesAudio = audioMode != null && info.audio != null
    val audioOutput = info.audio?.let { audio ->
        chooseAudioOutput(
            audio = audio,
            capabilities = capabilities,
            mode = audioMode,
            maxBitrate = listOfNotNull(quality?.bitrate ?: ceiling, limit?.bitrate).minOrNull(),
            isLastResort = failedMethod != null && failedMethod >= PlaybackMethod.HLS_PARTIAL,
            format = format,
        )
    } ?: AudioOutput()
    val isTooLarge = limit != null && info.exceeds(limit.bitrate)
    val isOriginalWanted = quality == null && !isTooLarge && !burnsSubtitle && !changesAudio && !streamsSubtitle
    if (failedMethod == null && isOriginalWanted && directMismatches?.isEmpty() == true) {
        return PlaybackChoice(
            isDirect = true,
            copyVideo = true,
            copyAudio = true,
            encodeLimit = null,
            audioOutput = audioOutput,
            reasons = emptySet(),
        )
    }

    val canCopy = failedMethod == null || failedMethod < PlaybackMethod.HLS_COPY
    val videoMismatches = info.video?.let { streamMismatches(it, formats, format) }.orEmpty() +
        setOfNotNull(
            PlaybackReason.KEYFRAMES.takeUnless { allowVideoCopy },
            PlaybackReason.SUBTITLES.takeIf { burnsSubtitle },
        )
    val fitsLimit = !isTooLarge || info.fitsWithoutOtherTracks(limit.bitrate, audioOutput)
    val copyVideo = info.video == null || (canCopy && videoMismatches.isEmpty() && info.video.fits(quality) && fitsLimit)
    val encoding = info.video?.takeUnless { copyVideo }?.let { video ->
        val usableEncoders = if (failedMethod == null) encoders else emptyList()
        chooseEncoding(video, formats, quality, limit, usableEncoders, burnsSubtitle, format)
    }
    val videoTarget = encoding?.target ?: VideoTarget.H264
    // Once the video is encoded, large audio would take its bandwidth.
    val audioLimit = quality?.bitrate ?: limit?.bitrate?.takeIf { isTooLarge || !copyVideo }
    val audioMismatches = info.audio
        ?.let { streamMismatches(it, formats, format, info.video.takeIf { copyVideo }, videoTarget) }
        .orEmpty() + setOfNotNull(PlaybackReason.AUDIO_MODE.takeIf { changesAudio })
    return PlaybackChoice(
        isDirect = false,
        copyVideo = copyVideo,
        copyAudio = info.audio == null || (canCopy && audioMismatches.isEmpty() && info.audio.fits(audioLimit, audioOutput)),
        encodeLimit = encoding?.limit,
        audioOutput = audioOutput,
        reasons = directMismatches.orEmpty() + videoMismatches + audioMismatches +
            setOfNotNull(
                quality?.let { PlaybackReason.QUALITY },
                PlaybackReason.BANDWIDTH_LIMIT.takeIf { isTooLarge },
                PlaybackReason.STREAMED_SUBTITLES.takeIf { streamsSubtitle },
                failedMethod?.let { PlaybackReason.PLAYER_FAILED },
            ),
        videoTarget = videoTarget,
    )
}

private fun MediaInfo.VideoTrack.fits(quality: VideoQuality?): Boolean =
    quality == null || (quality.holds(this) && bitrate != null && bitrate <= quality.bitrate)

/** Copying less than [output] needs never uses more bandwidth. */
private fun MediaInfo.AudioTrack.fits(
    maxBitrate: Int?,
    output: AudioOutput,
): Boolean = maxBitrate == null || (bitrate != null && bitrate <= max(output.bitrate, (maxBitrate * COPIED_AUDIO_SHARE).toInt()))

/** Other audio tracks aren't sent, and large audio is encoded. */
private fun MediaInfo.fitsWithoutOtherTracks(
    maxBitrate: Int,
    output: AudioOutput,
): Boolean {
    val audioBitrate = audio?.run { bitrate?.takeIf { fits(maxBitrate, output) } ?: output.bitrate.toLong() } ?: 0
    return video?.bitrate != null && video.bitrate + audioBitrate <= streamBitrate(maxBitrate)
}

/** What is left for the tracks when the whole stream may use [maxBitrate]. */
internal fun streamBitrate(maxBitrate: Int): Int = (maxBitrate * (1 - CONTAINER_SHARE)).toInt()

/** Null when the client doesn't play original files. */
private fun directMismatches(
    info: MediaInfo,
    capabilities: ClientCapabilities,
): Set<PlaybackReason>? {
    val mismatches = capabilities.direct
        .map { format ->
            setOfNotNull(PlaybackReason.CONTAINER.takeIf { info.container !in format.containers }) +
                info.video?.let { format.video.mismatches(it, info.container) }.orEmpty() +
                info.audio?.let { format.audio.mismatches(it) }.orEmpty()
        }.closest() ?: return null
    val playsOtherTrack = !capabilities.selectsAudioTrack && info.audio != null && info.audio.position != 0
    return if (playsOtherTrack) mismatches + PlaybackReason.AUDIO_TRACK else mismatches
}

private fun streamMismatches(
    video: MediaInfo.VideoTrack,
    formats: List<PlayableFormat>,
    format: StreamFormat,
): Set<PlaybackReason> {
    if (video.codec !in format.copyableVideo) return setOf(PlaybackReason.VIDEO_CODEC)
    val container = format.containerOf(video.codec)
    val mismatches = formats
        .filter { container in it.containers }
        .map { it.video.mismatches(video, container) }
        .closest() ?: setOf(PlaybackReason.VIDEO_CODEC)
    // MPEG-TS has no place for the rotation.
    return if (container == "ts" && video.rotation != 0) mismatches + PlaybackReason.VIDEO_ROTATION else mismatches
}

/**
 * @param copiedVideo has to match in the same format.
 * @param target what other video is encoded to.
 */
private fun streamMismatches(
    audio: MediaInfo.AudioTrack,
    formats: List<PlayableFormat>,
    format: StreamFormat,
    copiedVideo: MediaInfo.VideoTrack?,
    target: VideoTarget,
): Set<PlaybackReason> {
    if (audio.codec !in format.copyableAudio) return setOf(PlaybackReason.AUDIO_CODEC)
    val container = format.containerOf(copiedVideo?.codec ?: target.codec)
    return formats
        .filter { container in it.containers }
        .filter { copiedVideo == null || it.video.mismatches(copiedVideo, container).isEmpty() }
        .map { it.audio.mismatches(audio) }
        .closest() ?: setOf(PlaybackReason.AUDIO_CODEC)
}

/** Another codec is further away than any other difference. */
private fun List<Set<PlaybackReason>>.closest(): Set<PlaybackReason>? =
    minWithOrNull(
        compareBy({ (it intersect setOf(PlaybackReason.VIDEO_CODEC, PlaybackReason.AUDIO_CODEC)).size }, { it.size }),
    )

@JvmName("videoMismatches")
private fun List<VideoFormat>.mismatches(
    video: MediaInfo.VideoTrack,
    container: String?,
): Set<PlaybackReason> =
    filter { it.codec == video.codec }
        .map { it.mismatches(video, container) }
        .closest() ?: setOf(PlaybackReason.VIDEO_CODEC)

/** Unknown values don't match, unless noted otherwise. */
private fun VideoFormat.mismatches(
    video: MediaInfo.VideoTrack,
    container: String?,
): Set<PlaybackReason> {
    val checksLevel = maxLevel != null && codec !in CODECS_WITHOUT_LEVEL
    val checksTag = codecTags != null && (container == "mp4" || container == "mov")
    return setOfNotNull(
        PlaybackReason.VIDEO_PROFILE.takeIf { profiles?.contains(video.profile) == false },
        PlaybackReason.VIDEO_LEVEL.takeIf { checksLevel && video.level.exceeds(maxLevel) },
        PlaybackReason.VIDEO_BIT_DEPTH.takeIf { video.bitDepth.exceeds(maxBitDepth) },
        PlaybackReason.VIDEO_SIZE.takeIf { limits?.none { it.fits(video) } == true },
        PlaybackReason.VIDEO_DYNAMIC_RANGE.takeIf { video.dynamicRange !in dynamicRanges },
        PlaybackReason.VIDEO_TAG.takeIf { checksTag && video.codecTag !in codecTags.orEmpty() },
        PlaybackReason.VIDEO_INTERLACED.takeIf { video.isInterlaced && !interlaced },
    )
}

@JvmName("audioMismatches")
private fun List<AudioFormat>.mismatches(audio: MediaInfo.AudioTrack): Set<PlaybackReason> =
    filter { it.codec == audio.codec }
        .map { format ->
            setOfNotNull(
                PlaybackReason.AUDIO_PROFILE.takeIf { format.profiles?.contains(audio.profile) == false },
                PlaybackReason.AUDIO_CHANNELS.takeIf { audio.channels.exceeds(format.maxChannels) },
            )
        }.closest() ?: setOf(PlaybackReason.AUDIO_CODEC)

private fun Int?.exceeds(limit: Int?): Boolean = limit != null && (this == null || this > limit)

private fun VideoLimit.fits(video: MediaInfo.VideoTrack): Boolean =
    video.width != null && video.height != null && scaleFor(video) == 1.0 && !isExceededBy(video.frameRate)

/** An unknown frame rate is not limited. */
internal fun VideoLimit.isExceededBy(frameRate: Double?): Boolean = frameRate != null && frameRate > this.frameRate + FRAME_RATE_TOLERANCE

/** How much [video] has to shrink, 1 when it fits or its size is unknown. */
internal fun VideoLimit.scaleFor(video: MediaInfo.VideoTrack): Double {
    if (video.width == null || video.height == null) return 1.0
    return minOf(
        1.0,
        max(width, height) / max(video.width, video.height).toDouble(),
        min(width, height) / min(video.width, video.height).toDouble(),
    )
}

internal fun VideoQuality.scaleFor(video: MediaInfo.VideoTrack): Double = VideoLimit(width, height, 60).scaleFor(video)

/** The limit that keeps the most of the frame rate, as far as it is visible, then of the size. */
internal fun chooseEncodeLimit(
    video: MediaInfo.VideoTrack,
    formats: List<PlayableFormat>,
    format: StreamFormat,
): VideoLimit =
    formats
        .filter { format.containerOf("h264") in it.containers }
        .flatMap(PlayableFormat::video)
        .filter { it.codec == "h264" }
        .flatMap { it.limits.orEmpty() }
        .ifEmpty { listOf(DEFAULT_ENCODE_LIMIT) }
        .findBest(video)

internal fun List<VideoLimit>.findBest(video: MediaInfo.VideoTrack): VideoLimit =
    maxWith(
        compareBy(
            { minOf(it.frameRate, DEFAULT_ENCODE_LIMIT.frameRate, video.frameRate?.roundToInt() ?: 0) },
            { it.scaleFor(video) },
            { it.width * it.height },
        ),
    )

internal fun VideoLimit.within(quality: VideoQuality?): VideoLimit =
    if (quality == null) {
        this
    } else {
        copy(
            width = min(max(width, height), quality.width),
            height = min(min(width, height), quality.height),
        )
    }
