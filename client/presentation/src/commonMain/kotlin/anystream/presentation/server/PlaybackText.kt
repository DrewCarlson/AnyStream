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
package anystream.presentation.server

import anystream.client.AnyStreamClient
import anystream.models.DynamicRange
import anystream.models.HardwareStep
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackSession
import anystream.models.StreamDetails
import anystream.models.TranscodeSession
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.PlaybackSessions
import anystream.models.api.TvShowResponse
import anystream.models.audioFormatLabel
import kotlin.math.roundToInt
import kotlin.time.Duration

/** Twice of what the largest poster takes. */
private const val ARTWORK_WIDTH = 320

private val VIDEO_CODECS = mapOf(
    "h264" to "H.264",
    "hevc" to "HEVC",
    "av1" to "AV1",
    "vp9" to "VP9",
    "mpeg2video" to "MPEG-2",
    "vc1" to "VC-1",
)

/** Every stream, the one that started last is first. */
fun PlaybackSessions.toPlaying(client: AnyStreamClient): List<PlayingSession> =
    sessions
        .sortedByDescending { it.startedAt }
        .map { it.toPlaying(this, client) }

private fun PlaybackSession.toPlaying(
    playing: PlaybackSessions,
    client: AnyStreamClient,
): PlayingSession {
    val lookup = playing.mediaLookups[state.metadataId]
    val episode = (lookup as? EpisodeResponse)?.episode
    val title = when {
        audioTitle != null -> audioTitle?.title?.ifEmpty { null } ?: "Unknown title"

        // Older servers only know the titles of videos.
        lookup == null -> "Music or audiobook"

        else -> (lookup as? EpisodeResponse)?.show?.name ?: lookup.title ?: "Unknown title"
    }
    val isConverted = method == PlaybackMethod.HLS_PARTIAL || method == PlaybackMethod.HLS_FULL
    val delivered = output ?: source
    return PlayingSession(
        id = id,
        user = playing.users[state.userId],
        title = title,
        subtitle = episode?.run { "S$seasonNumber E$number · $name" }
            ?: audioTitle?.artist
            ?: (lookup as? MovieResponse)?.movie?.releaseYear,
        spokenTitle = episode?.run { "$title, season $seasonNumber episode $number" } ?: title,
        metadataId = state.metadataId,
        method = methodName,
        isConverted = isConverted,
        quality = when {
            isConverted -> reasonSubject(reasons)?.short ?: delivered?.qualityLabel
            isOptimized -> "Optimized version"
            else -> delivered?.qualityLabel
        },
        reasonTitle = reasonSubject(reasons)?.long,
        reason = listOfNotNull(reasonLabel(reasons), bandwidthLabel).joinToString(" ").ifEmpty { null },
        isOverLimit = PlaybackReason.BANDWIDTH_LIMIT in reasons,
        position = state.position.coerceAtLeast(Duration.ZERO),
        runtime = state.runtime.takeIf { it.isPositive() },
        isPaused = isPaused == true,
        isBuffering = isBuffering == true && isPaused != true,
        device = device ?: this.client,
        app = this.client,
        isRemote = isRemote,
        startedAt = startedAt,
        bandwidth = bandwidth,
        transcoder = transcode?.let(::encoderLabel),
        transcoderSteps = transcode?.hardwareSteps?.let(::hardwareStepsLabel),
        details = details,
        group = group
            .takeIf { it.size > 1 }
            ?.sortedByDescending { it == state.userId }
            ?.mapNotNull { playing.users[it] }
            .orEmpty(),
        canControl = canControl,
        replaces = replaces,
        artworkUrls = lookup?.posterUrls(client)
            ?: listOfNotNull(audioTitle?.coverId?.let { client.images.buildImageUrl("poster", it, ARTWORK_WIDTH) }),
        isCover = lookup == null,
    )
}

private fun MediaLookupResponse.posterUrls(client: AnyStreamClient): List<String> {
    val id = when (this) {
        // The poster of an episode is a scene of it.
        is EpisodeResponse -> show.id

        is MovieResponse -> movie.id

        is TvShowResponse -> tvShow.id

        else -> return emptyList()
    }
    return listOf(client.images.buildImageUrl("poster", id, ARTWORK_WIDTH))
}

/** How it reaches the player. Null when only a newer version knows it. */
val PlaybackSession.methodName: String?
    get() = when (method) {
        PlaybackMethod.DIRECT -> "Direct play"
        PlaybackMethod.HLS_COPY -> "Direct stream"
        PlaybackMethod.HLS_PARTIAL, PlaybackMethod.HLS_FULL -> "Transcoding"
        null -> null
    }

private val StreamDetails.qualityLabel: String?
    get() = if (videoCodec == null) {
        audioLabel
    } else {
        listOfNotNull(height?.let { resolutionLabel(width ?: 0, it) }, dynamicRange?.label).joinToString(" ").ifEmpty { null }
    }

/** Both numbers, when the original needs more than the user may have. */
private val PlaybackSession.bandwidthLabel: String?
    get() {
        if (PlaybackReason.BANDWIDTH_LIMIT !in reasons) return null
        val original = source?.bitrate ?: return null
        val sent = output?.bitrate ?: return null
        return "The original needs ${mbpsLabel(original)}, up to ${mbpsLabel(sent)} is sent."
    }

/** Null when the video isn't encoded. */
fun encoderLabel(transcode: TranscodeSession): String? {
    val encoder = transcode.videoEncoder ?: return null
    if (!transcode.isHardwareEncoded) return "CPU"
    val name = when (val suffix = encoder.substringAfterLast('_')) {
        "qsv" -> "Quick Sync"
        "videotoolbox" -> "VideoToolbox"
        "rkmpp" -> "Rockchip"
        "vulkan" -> "Vulkan"
        "v4l2m2m" -> "Video4Linux"
        else -> suffix.uppercase()
    }
    return "Hardware ($name)"
}

/** Null when the hardware does nothing. */
fun hardwareStepsLabel(steps: Set<HardwareStep>): String? =
    steps
        .sorted()
        .joinToString { it.label.lowercase() }
        .replaceFirstChar(Char::uppercase)
        .ifEmpty { null }

val HardwareStep.label: String
    get() = when (this) {
        HardwareStep.DECODE -> "Decoding"
        HardwareStep.DEINTERLACE -> "Deinterlacing"
        HardwareStep.SCALE -> "Scaling"
        HardwareStep.TONE_MAP -> "Tone mapping"
        HardwareStep.OVERLAY -> "Subtitles"
        HardwareStep.ENCODE -> "Encoding"
    }

/** What the most important reason is about, the first one counts. */
private enum class ReasonSubject(
    /** For the cards. */
    val short: String,
    val long: String = short,
) {
    BANDWIDTH("Bandwidth limit"),
    QUALITY("Lower quality", "Lower quality chosen"),
    IMAGE_SUBTITLES("Subtitles", "Image-based subtitles"),
    STREAMED_SUBTITLES("Subtitles"),
    VIDEO("Video", "Video not supported"),
    AUDIO("Audio", "Audio not supported"),
    NIGHT_MODE("Night mode"),
    FORMAT("File format"),
    PLAYER("Player", "Couldn't play the original"),
}

private fun reasonSubject(reasons: Set<PlaybackReason>): ReasonSubject? = reasons.minOfOrNull { it.subject }

private val PlaybackReason.subject: ReasonSubject
    get() = when (this) {
        PlaybackReason.BANDWIDTH_LIMIT -> ReasonSubject.BANDWIDTH

        PlaybackReason.QUALITY -> ReasonSubject.QUALITY

        PlaybackReason.SUBTITLES -> ReasonSubject.IMAGE_SUBTITLES

        PlaybackReason.STREAMED_SUBTITLES -> ReasonSubject.STREAMED_SUBTITLES

        PlaybackReason.VIDEO_CODEC,
        PlaybackReason.VIDEO_PROFILE,
        PlaybackReason.VIDEO_LEVEL,
        PlaybackReason.VIDEO_BIT_DEPTH,
        PlaybackReason.VIDEO_SIZE,
        PlaybackReason.VIDEO_DYNAMIC_RANGE,
        PlaybackReason.VIDEO_TAG,
        PlaybackReason.VIDEO_INTERLACED,
        PlaybackReason.VIDEO_ROTATION,
        PlaybackReason.KEYFRAMES,
        -> ReasonSubject.VIDEO

        PlaybackReason.AUDIO_CODEC,
        PlaybackReason.AUDIO_PROFILE,
        PlaybackReason.AUDIO_CHANNELS,
        PlaybackReason.AUDIO_TRACK,
        -> ReasonSubject.AUDIO

        PlaybackReason.AUDIO_MODE -> ReasonSubject.NIGHT_MODE

        PlaybackReason.CONTAINER -> ReasonSubject.FORMAT

        PlaybackReason.PLAYER_FAILED -> ReasonSubject.PLAYER
    }

/** Why the original file isn't played, or null. */
fun reasonLabel(reasons: Set<PlaybackReason>): String? {
    val unsupported = reasons.mapNotNull { it.unsupportedPart }
    val support = when (unsupported.size) {
        0 -> null
        1 -> unsupported.single()
        else -> unsupported.dropLast(1).joinToString() + " or " + unsupported.last()
    }
    val others = reasons.mapNotNull { reason ->
        when (reason) {
            PlaybackReason.VIDEO_INTERLACED -> "The player doesn't support interlaced video"
            PlaybackReason.VIDEO_ROTATION -> "The player doesn't support rotated video"
            PlaybackReason.AUDIO_TRACK -> "The player can't switch audio tracks"
            PlaybackReason.AUDIO_MODE -> "Night mode is on"
            PlaybackReason.KEYFRAMES -> "The video has too few keyframes"
            PlaybackReason.QUALITY -> "The quality isn't set to Original"
            PlaybackReason.BANDWIDTH_LIMIT -> "It's over the bandwidth limit"
            PlaybackReason.SUBTITLES -> "Image-based subtitles are burned into the video"
            PlaybackReason.STREAMED_SUBTITLES -> "The player needs subtitles in the stream"
            PlaybackReason.PLAYER_FAILED -> "The player couldn't play the original"
            else -> null
        }
    }
    return (listOfNotNull(support?.let { "The player doesn't support this $it" }) + others)
        .joinToString(separator = " ") { "$it." }
        .ifEmpty { null }
}

private val PlaybackReason.unsupportedPart: String?
    get() = when (this) {
        PlaybackReason.CONTAINER -> "file format"

        PlaybackReason.VIDEO_CODEC -> "video codec"

        PlaybackReason.VIDEO_PROFILE -> "video profile"

        PlaybackReason.VIDEO_LEVEL -> "video level"

        PlaybackReason.VIDEO_BIT_DEPTH -> "color depth"

        PlaybackReason.VIDEO_SIZE -> "resolution or frame rate"

        PlaybackReason.VIDEO_DYNAMIC_RANGE -> "HDR format"

        PlaybackReason.VIDEO_TAG -> "codec tag"

        PlaybackReason.AUDIO_CODEC -> "audio codec"

        PlaybackReason.AUDIO_PROFILE -> "audio profile"

        PlaybackReason.AUDIO_CHANNELS -> "number of audio channels"

        PlaybackReason.VIDEO_INTERLACED,
        PlaybackReason.VIDEO_ROTATION,
        PlaybackReason.AUDIO_TRACK,
        PlaybackReason.AUDIO_MODE,
        PlaybackReason.KEYFRAMES,
        PlaybackReason.QUALITY,
        PlaybackReason.BANDWIDTH_LIMIT,
        PlaybackReason.SUBTITLES,
        PlaybackReason.STREAMED_SUBTITLES,
        PlaybackReason.PLAYER_FAILED,
        -> null
    }

private val PlaybackSession.details: List<PlayingDetail>
    get() {
        val isEncoded = method == PlaybackMethod.HLS_PARTIAL || method == PlaybackMethod.HLS_FULL
        // Without it the original is sent.
        val sent = output ?: source
        return listOfNotNull(
            detail("Video", source?.videoLabel, sent?.videoLabel),
            detail("Audio", source?.audioLabel, sent?.audioLabel),
            if (PlaybackReason.SUBTITLES in reasons) PlayingDetail("Subtitles", "Image-based", "Part of the video") else null,
            detail("Format", source?.container?.uppercase(), sent?.container?.uppercase()),
            detail(
                label = "Bitrate",
                original = source?.bitrate?.let(::mbpsLabel),
                sent = sent?.bitrate?.let { if (isEncoded) "Up to ${mbpsLabel(it)}" else mbpsLabel(it) },
            ),
        )
    }

private fun detail(
    label: String,
    original: String?,
    sent: String?,
): PlayingDetail? = if (original == null && sent == null) null else PlayingDetail(label, original, sent)

private val DynamicRange.label: String?
    get() = when (this) {
        DynamicRange.HDR10 -> "HDR10"
        DynamicRange.HLG -> "HLG"
        DynamicRange.DOLBY_VISION -> "Dolby Vision"
        DynamicRange.SDR -> null
    }

private val StreamDetails.videoLabel: String?
    get() = videoCodec?.let { codec -> listOfNotNull(videoCodecLabel(codec), qualityLabel).joinToString(" ") }

private val StreamDetails.audioLabel: String? get() = audioCodec?.let { audioFormatLabel(it, audioChannels) }

/** @param codec the name that ffmpeg has for it. */
fun videoCodecLabel(codec: String): String = VIDEO_CODECS[codec] ?: codec.uppercase()

/** The bars of wide movies are often cut off, so the height alone doesn't tell. */
fun resolutionLabel(
    width: Int,
    height: Int,
): String {
    // Upright videos have the same names.
    val longSide = maxOf(width, height)
    val shortSide = minOf(width, height).takeIf { it > 0 } ?: longSide
    return when {
        longSide >= 3200 || shortSide >= 1800 -> "4K"
        longSide >= 1600 || shortSide >= 900 -> "1080p"
        longSide >= 1100 || shortSide >= 650 -> "720p"
        else -> "${shortSide}p"
    }
}

/** Always in Mbps, so that all of them can be compared. */
fun mbpsLabel(bitsPerSecond: Long): String {
    val tenths = (bitsPerSecond / 1e5).roundToInt()
    return when {
        tenths == 0 && bitsPerSecond > 0 -> "Less than 0.1 Mbps"
        tenths % 10 == 0 || tenths >= 100 -> "${(tenths / 10.0).roundToInt()} Mbps"
        else -> "${tenths / 10}.${tenths % 10} Mbps"
    }
}
