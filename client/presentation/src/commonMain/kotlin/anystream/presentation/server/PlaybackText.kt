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
import anystream.models.TranscodeDecision
import anystream.models.TranscodeSession
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.PlaybackSessions
import anystream.models.audioFormatLabel
import anystream.models.completedPercent
import anystream.util.formatted
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Another picture is only loaded this often. */
private val FRAME_INTERVAL = 10.seconds
private const val ARTWORK_WIDTH = 640

private val VIDEO_CODECS = mapOf(
    "h264" to "H.264",
    "hevc" to "HEVC",
    "av1" to "AV1",
    "vp9" to "VP9",
    "mpeg2video" to "MPEG-2",
    "vc1" to "VC-1",
)

fun PlaybackSessions.toPlaying(client: AnyStreamClient): List<PlayingSession> =
    sessions.map { session ->
        val lookup = mediaLookups[session.state.metadataId]
        val audio = session.audioTitle
        val episode = (lookup as? EpisodeResponse)?.episode
        val position = session.state.position.coerceAtLeast(Duration.ZERO)
        val runtime = session.state.runtime.takeIf { it.isPositive() }
        PlayingSession(
            id = session.id,
            user = users[session.state.userId],
            title = when {
                audio != null -> audio.title.ifEmpty { "Unknown title" }

                // Older servers only know the titles of videos.
                lookup == null -> "Music or audiobook"

                else -> (lookup as? EpisodeResponse)?.show?.name ?: lookup.title ?: "Unknown title"
            },
            subtitle = episode?.run { "S$seasonNumber E$number · $name" } ?: audio?.artist,
            method = session.methodLabel,
            isConverted = session.method == PlaybackMethod.HLS_PARTIAL || session.method == PlaybackMethod.HLS_FULL,
            progress = session.state.takeIf { runtime != null }?.completedPercent,
            device = listOfNotNull(session.device, session.client).distinct().joinToString(" · ").ifEmpty { null },
            time = if (runtime == null) position.formatted() else "${position.formatted()} of ${runtime.formatted()}",
            timeLeft = runtime?.let { timeLeftLabel(it - position) },
            isPaused = session.isPaused == true,
            details = session.details,
            reason = reasonLabel(session.reasons),
            frameUrl = session.previewsUrl?.let { url ->
                val shown = FRAME_INTERVAL * (position / FRAME_INTERVAL).toInt()
                "${client.core.serverUrl}$url/${shown.inWholeMilliseconds}.jpg"
            },
            artworkUrls = lookup?.artworkUrls(client)
                ?: listOfNotNull(audio?.coverId?.let { client.images.buildImageUrl("poster", it, ARTWORK_WIDTH) }),
            isCover = lookup == null,
        )
    }

private fun timeLeftLabel(left: Duration): String {
    if (left < 1.minutes) return "Less than a minute left"
    val hours = left.inWholeHours
    val minutes = left.inWholeMinutes % 60
    return listOfNotNull("$hours hr".takeIf { hours > 0 }, "$minutes min".takeIf { minutes > 0 }).joinToString(" ") + " left"
}

/** What looks like the video comes first. */
private fun MediaLookupResponse.artworkUrls(client: AnyStreamClient): List<String> {
    val images = when (this) {
        // The poster of an episode is a scene of it.
        is EpisodeResponse -> listOf("poster" to episode.id, "backdrop" to show.id, "poster" to show.id)

        is MovieResponse -> listOf("backdrop" to movie.id, "poster" to movie.id)

        else -> emptyList()
    }
    return images.map { (type, id) -> client.images.buildImageUrl(type, id, ARTWORK_WIDTH) }
}

/** How it reaches the player, like "Transcoding video · Hardware (NVENC)". Null when only a newer version knows it. */
val PlaybackSession.methodLabel: String?
    get() {
        val label = when (method) {
            PlaybackMethod.DIRECT -> "Direct play"
            PlaybackMethod.HLS_COPY -> "Direct stream"
            PlaybackMethod.HLS_PARTIAL, PlaybackMethod.HLS_FULL -> transcodingLabel
            null -> return null
        }
        return if (isOptimized) "$label · Optimized version" else label
    }

/** Everything can be encoded with both methods. */
private val PlaybackSession.transcodingLabel: String
    get() {
        val decision = transcode?.transcodeDecision
        val hasVideo = source?.let { it.videoCodec != null } ?: true
        val what = when {
            !hasVideo || method == PlaybackMethod.HLS_FULL || decision == TranscodeDecision.FULL -> "Transcoding"
            decision?.shouldTranscodeVideo == true -> "Transcoding video"
            else -> "Transcoding audio"
        }
        return listOfNotNull(what, transcode?.let(::encoderLabel)).joinToString(" · ")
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
            PlaybackReason.QUALITY -> "The user chose a lower quality"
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
        return listOfNotNull(
            detail("Video", source?.videoLabel, output?.videoLabel),
            detail("Audio", source?.audioLabel, output?.audioLabel),
            detail(
                label = "Bitrate",
                from = source?.bitrate?.let(::bitrateLabel),
                to = output?.bitrate?.let { if (isEncoded) "up to ${bitrateLabel(it)}" else bitrateLabel(it) },
            ),
            detail("Format", source?.container?.uppercase(), output?.container?.uppercase()),
            transcode?.hardwareSteps?.let(::hardwareStepsLabel)?.let { PlayingDetail("Hardware", it) },
        )
    }

private fun detail(
    label: String,
    from: String?,
    to: String?,
): PlayingDetail? = listOfNotNull(from, to).distinct().takeIf { it.isNotEmpty() }?.let { PlayingDetail(label, it.joinToString(" → ")) }

private val StreamDetails.videoLabel: String?
    get() = videoCodec?.let { codec ->
        val range = when (dynamicRange) {
            DynamicRange.HDR10 -> "HDR10"
            DynamicRange.HLG -> "HLG"
            DynamicRange.DOLBY_VISION -> "Dolby Vision"
            DynamicRange.SDR, null -> null
        }
        listOfNotNull(videoCodecLabel(codec), height?.let { resolutionLabel(width ?: 0, it) }, range).joinToString(" ")
    }

private val StreamDetails.audioLabel: String? get() = audioCodec?.let { audioFormatLabel(it, audioChannels) }

/** @param codec the name that ffmpeg has for it. */
fun videoCodecLabel(codec: String): String = VIDEO_CODECS[codec] ?: codec.uppercase()

/** The bars of wide movies are often cut off, so the height alone doesn't tell. */
internal fun resolutionLabel(
    width: Int,
    height: Int,
): String =
    when {
        width >= 3200 || height >= 1800 -> "4K"
        width >= 1600 || height >= 900 -> "1080p"
        width >= 1100 || height >= 650 -> "720p"
        else -> "${height}p"
    }

private fun bitrateLabel(bitsPerSecond: Long): String {
    if (bitsPerSecond < 1_000_000) return "${(bitsPerSecond / 1e3).roundToInt()} kbps"
    val tenths = (bitsPerSecond / 1e5).roundToInt()
    return if (tenths % 10 == 0 || tenths >= 100) "${(tenths / 10.0).roundToInt()} Mbps" else "${tenths / 10}.${tenths % 10} Mbps"
}
