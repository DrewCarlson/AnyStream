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
package anystream.ui.video

import android.content.Context
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.PlayableFormat
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Largest first, a size is only asked when no larger one is supported at the same frame rate. */
private val VIDEO_LIMITS = listOf(120, 60, 30).flatMap { frameRate ->
    listOf(
        VideoLimit(4096, 2160, frameRate),
        VideoLimit(3840, 2160, frameRate),
        VideoLimit(2560, 1440, frameRate),
        VideoLimit(1920, 1080, frameRate),
        VideoLimit(1280, 720, frameRate),
    )
}

private val CHANNEL_COUNTS = listOf(8, 6, 2)

private val SDR = setOf(DynamicRange.SDR)
private val SDR_AND_HDR = setOf(DynamicRange.SDR, DynamicRange.HDR10, DynamicRange.HLG)
private val DOLBY_VISION = setOf(DynamicRange.DOLBY_VISION)

private val H264_LEVELS = listOf(10, 11, 12, 13, 20, 21, 22, 30, 31, 32, 40, 41, 42, 50, 51, 52)
private val HEVC_LEVELS = listOf(30, 60, 63, 90, 93, 120, 123, 150, 153, 156, 180, 183, 186)
private val AV1_LEVELS = (0..19).toList()

/** Dolby Vision levels by the pixels per second they allow. */
private val DOLBY_VISION_LEVELS = listOf(
    1280L * 720 * 30 to "02",
    1920L * 1080 * 30 to "04",
    1920L * 1080 * 60 to "05",
    3840L * 2160 * 30 to "07",
    3840L * 2160 * 60 to "09",
    3840L * 2160 * 120 to "10",
    7680L * 4320 * 60 to "12",
)

/** A question to the player, [codecs] is formatted like in RFC 6381. */
internal data class VideoQuery(
    val mimeType: String,
    val codecs: String?,
    val limit: VideoLimit,
    val isPq: Boolean = false,
)

private class VideoProfile(
    val codec: String,
    val mimeType: String,
    val names: Set<String>? = null,
    val bitDepth: Int = 8,
    val dynamicRanges: Set<DynamicRange> = SDR,
    /** Lowest first, null when the level is not reported. */
    val levels: List<Int?> = listOf(null),
    /** Without it, media3 assumes that every profile and level is supported. */
    val codecs: (level: Int?, limit: VideoLimit) -> String? = { _, _ -> null },
)

@OptIn(UnstableApi::class)
private val VIDEO_PROFILES = listOf(
    h264Profile(66, setOf("Constrained Baseline", "Baseline")),
    h264Profile(77, setOf("Main")),
    h264Profile(100, setOf("High")),
    h264Profile(110, setOf("High 10"), bitDepth = 10),
    VideoProfile("hevc", MimeTypes.VIDEO_H265, setOf("Main"), levels = HEVC_LEVELS) { level, _ ->
        "hvc1.1.6.L$level.B0"
    },
    VideoProfile("hevc", MimeTypes.VIDEO_H265, setOf("Main 10"), 10, SDR_AND_HDR, HEVC_LEVELS) { level, _ ->
        "hvc1.2.4.L$level.B0"
    },
    VideoProfile("hevc", MimeTypes.VIDEO_DOLBY_VISION, setOf("Main 10"), 10, DOLBY_VISION) { _, limit ->
        val pixelRate = limit.width.toLong() * limit.height * limit.frameRate
        "dvhe.05.${DOLBY_VISION_LEVELS.first { (maxPixelRate) -> pixelRate <= maxPixelRate }.second}"
    },
    VideoProfile("av1", MimeTypes.VIDEO_AV1, setOf("Main"), levels = AV1_LEVELS) { level, _ ->
        "av01.0.${level.toString().padStart(2, '0')}M.08"
    },
    VideoProfile("av1", MimeTypes.VIDEO_AV1, setOf("Main"), 10, SDR_AND_HDR, AV1_LEVELS) { level, _ ->
        "av01.0.${level.toString().padStart(2, '0')}M.10"
    },
    VideoProfile("vp9", MimeTypes.VIDEO_VP9, setOf("Profile 0")) { _, _ -> "vp09.00.10.08" },
    VideoProfile("vp9", MimeTypes.VIDEO_VP9, setOf("Profile 2"), 10, SDR_AND_HDR) { _, _ -> "vp09.02.10.10" },
    VideoProfile("vp8", MimeTypes.VIDEO_VP8),
    // Media3 can't check the profiles of these, others are often not supported.
    VideoProfile("mpeg2video", MimeTypes.VIDEO_MPEG2, setOf("Simple", "Main")),
    VideoProfile("mpeg4", MimeTypes.VIDEO_MP4V, setOf("Simple Profile")),
)

private fun h264Profile(
    id: Int,
    names: Set<String>,
    bitDepth: Int = 8,
) = VideoProfile("h264", MimeTypes.VIDEO_H264, names, bitDepth, levels = H264_LEVELS) { level, _ ->
    "avc1.${id.toString(16)}00${level!!.toString(16).padStart(2, '0')}"
}

private class AudioType(
    val codec: String,
    val mimeType: String,
    val profiles: Set<String>? = null,
)

@OptIn(UnstableApi::class)
private val AUDIO_TYPES = listOf(
    AudioType("aac", MimeTypes.AUDIO_AAC),
    AudioType("mp3", MimeTypes.AUDIO_MPEG),
    AudioType("mp2", MimeTypes.AUDIO_MPEG_L2),
    AudioType("ac3", MimeTypes.AUDIO_AC3),
    AudioType("eac3", MimeTypes.AUDIO_E_AC3),
    AudioType("eac3_joc", MimeTypes.AUDIO_E_AC3_JOC),
    AudioType("dts", MimeTypes.AUDIO_DTS, setOf("DTS", "DTS-ES", "DTS 96/24")),
    AudioType(
        codec = "dts",
        mimeType = MimeTypes.AUDIO_DTS_HD,
        profiles = setOf("DTS-HD HRA", "DTS-HD MA", "DTS-HD MA + DTS:X", "DTS-HD MA + DTS:X IMAX"),
    ),
    AudioType("truehd", MimeTypes.AUDIO_TRUEHD),
    AudioType("opus", MimeTypes.AUDIO_OPUS),
    AudioType("vorbis", MimeTypes.AUDIO_VORBIS),
    AudioType("flac", MimeTypes.AUDIO_FLAC),
    AudioType("alac", MimeTypes.AUDIO_ALAC),
)

private val FMP4_CODECS = setOf("hevc", "av1")
private val HLS_AUDIO_CODECS = setOf("aac", "ac3", "eac3", "eac3_joc")
private val DASH_CODECS = FMP4_CODECS + setOf("h264", "vp9")
private val DASH_AUDIO_CODECS = HLS_AUDIO_CODECS + "opus"

/** What ExoPlayer can play right now, it depends on the connected display and audio device. */
@OptIn(UnstableApi::class)
internal suspend fun findMedia3Capabilities(context: Context): ClientCapabilities =
    withContext(Dispatchers.Default) {
        val audioCapabilities = AudioCapabilities.getCapabilities(context, AudioAttributes.DEFAULT, null, emptyList())
        createMedia3Capabilities(
            isVideoSupported = { isVideoSupported(context, it) },
            isAudioSupported = { mimeType, channels ->
                isAudioSupported(context, audioCapabilities, mimeType, channels)
            },
        ).copy(
            // Some devices fail to tell, which must not hide what they can play.
            outputChannels = runCatching { findOutputChannels(context) }.getOrNull(),
        )
    }

internal fun createMedia3Capabilities(
    isVideoSupported: (VideoQuery) -> Boolean,
    isAudioSupported: (mimeType: String, channels: Int) -> Boolean,
): ClientCapabilities {
    val video = VIDEO_PROFILES.flatMap { it.findFormats(isVideoSupported) }.mergeProfiles()
    val audio = AUDIO_TYPES.mapNotNull { type ->
        CHANNEL_COUNTS
            .firstOrNull { isAudioSupported(type.mimeType, it) }
            ?.let { AudioFormat(type.codec, it, type.profiles) }
    }
    // PCM is played without a decoder.
    val allAudio = audio + AudioFormat("pcm", CHANNEL_COUNTS.first())
    val hlsAudio = audio.filter { it.codec in HLS_AUDIO_CODECS }
    return ClientCapabilities(
        direct = listOf(
            PlayableFormat(setOf("mp4", "mov", "mkv", "webm"), video, allAudio),
            // Seeking is inaccurate in AAC files.
            PlayableFormat(setOf("mp3", "flac", "ogg", "wav"), audio = allAudio),
        ),
        hls = listOf(
            PlayableFormat(setOf("ts"), video.filter { it.codec == "h264" }, hlsAudio),
            // The segments lose the metadata that Dolby Vision without a base layer needs.
            PlayableFormat(
                containers = setOf("fmp4"),
                video = video.filter { it.codec in FMP4_CODECS && it.dynamicRanges != DOLBY_VISION },
                audio = hlsAudio,
            ),
        ),
        selectsAudioTrack = true,
        dash = listOf(
            PlayableFormat(
                containers = setOf("fmp4"),
                video = video.filter { it.codec in DASH_CODECS && it.dynamicRanges != DOLBY_VISION },
                audio = audio.filter { it.codec in DASH_AUDIO_CODECS },
            ),
        ),
    )
}

private fun VideoProfile.findFormats(isSupported: (VideoQuery) -> Boolean): List<VideoFormat> {
    fun find(
        ranges: Set<DynamicRange>,
        isPq: Boolean = false,
    ) = findLevelLimits(levels) { level, limit ->
        isSupported(VideoQuery(mimeType, codecs(level, limit), limit, isPq))
    }.map { (level, limits) -> VideoFormat(codec, names, level, bitDepth, limits, ranges) }

    // Many decoders for 10 bits play PQ without listing the profile for it, few list only that one.
    return find(dynamicRanges).ifEmpty {
        if (DynamicRange.HDR10 in dynamicRanges) find(setOf(DynamicRange.HDR10), isPq = true) else emptyList()
    }
}

/**
 * The highest level first, followed by lower levels that allow larger sizes or frame rates.
 * They come from different decoders, like software with a high level but without 4K.
 */
internal fun <T> findLevelLimits(
    levels: List<T>,
    isSupported: (level: T, limit: VideoLimit) -> Boolean,
): List<Pair<T, List<VideoLimit>>> {
    fun findLimits(level: T) =
        VIDEO_LIMITS.fold(emptyList<VideoLimit>()) { found, limit ->
            if (found.cover(limit) || !isSupported(level, limit)) found else found + limit
        }

    val allLimits = findLimits(levels.first())
    val result = mutableListOf<Pair<T, List<VideoLimit>>>()
    val found = mutableListOf<VideoLimit>()
    for (level in levels.asReversed()) {
        if (allLimits.all(found::cover)) break
        val limits = findLimits(level)
        if (!limits.all(found::cover)) {
            result += level to limits
            found += limits
        }
    }
    return result
}

private fun List<VideoLimit>.cover(limit: VideoLimit): Boolean =
    any { it.width >= limit.width && it.height >= limit.height && it.frameRate >= limit.frameRate }

private fun List<VideoFormat>.mergeProfiles(): List<VideoFormat> =
    groupBy { it.copy(profiles = null) }.map { (format, equalFormats) ->
        format.copy(profiles = equalFormats.flatMap { it.profiles.orEmpty() }.toSet().ifEmpty { null })
    }

@OptIn(UnstableApi::class)
private fun isVideoSupported(
    context: Context,
    query: VideoQuery,
): Boolean {
    // On older versions media3 doesn't check the display.
    if (query.mimeType == MimeTypes.VIDEO_DOLBY_VISION && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    val pqColor = ColorInfo
        .Builder()
        .setColorSpace(C.COLOR_SPACE_BT2020)
        .setColorTransfer(C.COLOR_TRANSFER_ST2084)
        .setColorRange(C.COLOR_RANGE_LIMITED)
        .build()
    val format = Format
        .Builder()
        .setSampleMimeType(query.mimeType)
        .setCodecs(query.codecs)
        .setWidth(query.limit.width)
        .setHeight(query.limit.height)
        .setFrameRate(query.limit.frameRate.toFloat())
        .setColorInfo(pqColor.takeIf { query.isPq })
        .build()
    return try {
        val support = MediaCodecVideoRenderer.supportsFormat(context, MediaCodecSelector.DEFAULT, format)
        RendererCapabilities.getFormatSupport(support) == C.FORMAT_HANDLED &&
            // The display doesn't support Dolby Vision.
            RendererCapabilities.getDecoderSupport(support) != RendererCapabilities.DECODER_SUPPORT_FALLBACK_MIMETYPE
    } catch (_: MediaCodecUtil.DecoderQueryException) {
        false
    }
}

/** The same checks as in MediaCodecAudioRenderer: passthrough first, then decoders. */
@OptIn(UnstableApi::class)
private fun isAudioSupported(
    context: Context,
    capabilities: AudioCapabilities,
    mimeType: String,
    channels: Int,
): Boolean {
    val format = Format
        .Builder()
        .setSampleMimeType(mimeType)
        .setChannelCount(channels)
        .setSampleRate(48_000)
        .build()
    if (capabilities.isPassthroughPlaybackSupported(format, AudioAttributes.DEFAULT)) return true
    return try {
        MediaCodecUtil
            .getDecoderInfosSoftMatch(MediaCodecSelector.DEFAULT, format, false, false)
            .any { it.isFormatSupported(context, format) }
    } catch (_: MediaCodecUtil.DecoderQueryException) {
        false
    }
}
