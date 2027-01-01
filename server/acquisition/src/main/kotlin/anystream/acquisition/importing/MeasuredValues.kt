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
package anystream.acquisition.importing

import anystream.acquisition.files.MediaValues
import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.Resolution
import anystream.library.files.MeasuredFile
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingType
import anystream.models.VideoResolution
import anystream.models.languageTag

private val CHANNEL_LAYOUT = Regex("""^\d\.\d""")

/** At the end of `yuv420p10le`, `p010le`, `p210le` and `gray10le`, but not of `yuv410p`. */
private val BIT_DEPTH = Regex("""(?:p[024]?|gray)(9|10|12|14|16)(?:le|be)?$""")
private val VIDEO_CODECS = mapOf(
    "h264" to "x264",
    "hevc" to "x265",
    "av1" to "AV1",
    "vp9" to "VP9",
    "vc1" to "VC1",
    "mpeg2video" to "MPEG2",
    "mpeg4" to "XviD",
)
private val AUDIO_CODECS = mapOf(
    "aac" to "AAC",
    "ac3" to "AC3",
    "eac3" to "EAC3",
    "truehd" to "TrueHD",
    "dts" to "DTS",
    "flac" to "FLAC",
    "mp3" to "MP3",
    "opus" to "Opus",
    "vorbis" to "Vorbis",
)

internal val MeasuredFile.videos: List<StreamEncoding> get() = streams.videos
internal val MeasuredFile.sounds: List<StreamEncoding> get() = streams.filter { it.type == StreamEncodingType.AUDIO }

internal val MeasuredFile.mainVideo: StreamEncoding? get() = streams.mainVideo

/** Null when the size of the picture isn't known. */
internal val MeasuredFile.resolution: Resolution? get() = streams.resolution

private val List<StreamEncoding>.videos: List<StreamEncoding> get() = filter { it.type == StreamEncodingType.VIDEO }

/** Of the largest picture, as a cover can be a video stream too. */
internal val List<StreamEncoding>.mainVideo: StreamEncoding? get() = videos.maxByOrNull { (it.width ?: 0).toLong() * (it.height ?: 0) }

/** See [MeasuredFile.resolution]. */
internal val List<StreamEncoding>.resolution: Resolution?
    get() {
        val width = mainVideo?.width?.takeIf { it > 0 } ?: return null
        val height = mainVideo?.height?.takeIf { it > 0 } ?: return null
        return when (VideoResolution.of(width, height)) {
            VideoResolution.UHD -> Resolution.P2160
            VideoResolution.FULL_HD -> Resolution.P1080
            VideoResolution.HD -> Resolution.P720
            VideoResolution.SD -> if (minOf(width, height) > Resolution.P480.height) Resolution.P576 else Resolution.P480
        }
    }

/** What was measured counts, whatever the name says. The cut picture of a DVD doesn't tell its kind. */
internal fun Quality.measuredBy(file: MeasuredFile): Quality = withMeasured(file.resolution)

/** @param measured null when nobody knows it. */
internal fun Quality.withMeasured(measured: Resolution?): Quality {
    if (measured == null) return this
    return if (measured.isSd && resolution?.isSd == true) this else copy(resolution = measured)
}

internal fun ReleaseName.measuredBy(file: MeasuredFile?): ReleaseName = if (file == null) this else copy(quality = quality.measuredBy(file))

internal fun MeasuredFile.toMediaValues(release: ReleaseName): MediaValues {
    val video = mainVideo
    val sound = sounds.firstOrNull { it.default } ?: sounds.firstOrNull()
    val range = when (video?.colorTransfer) {
        "smpte2084" -> if (HdrKind.HDR10_PLUS in release.hdr) "HDR10Plus" else "HDR10"
        "arib-std-b67" -> "HLG"
        else -> null
    }
    // It isn't part of what is measured.
    val dolbyVision = "DV".takeIf { HdrKind.DOLBY_VISION in release.hdr }
    return MediaValues(
        videoCodec = video?.codecName?.let { VIDEO_CODECS[it] ?: it.uppercase() },
        bitDepth = video?.pixFmt?.let(::findBitDepth),
        dynamicRange = "HDR".takeIf { range != null || dolbyVision != null },
        dynamicRangeType = listOfNotNull(dolbyVision, range).joinToString(" ").ifEmpty { null },
        is3d = release.is3d,
        audioCodec = sound?.let(::nameSound),
        audioChannels = sound?.let(::nameChannels),
        audioLanguages = sounds.mapNotNull { languageTag(it.language) }.distinct(),
        subtitleLanguages = streams
            .filter { it.type == StreamEncodingType.SUBTITLE }
            .mapNotNull { languageTag(it.language) }
            .distinct(),
    )
}

/** Of formats like `yuv420p10le`. Those with 8 bits don't say it. */
internal fun findBitDepth(format: String): Int =
    BIT_DEPTH
        .find(format)
        ?.groupValues
        ?.get(1)
        ?.toInt() ?: 8

internal fun nameSound(sound: StreamEncoding): String {
    val profile = sound.profile.orEmpty()
    val codec = when {
        sound.codecName.startsWith("pcm") -> "PCM"
        sound.codecName == "dts" && "DTS-HD MA" in profile -> "DTS-HD MA"
        sound.codecName == "dts" && "DTS-HD" in profile -> "DTS-HD HRA"
        else -> AUDIO_CODECS[sound.codecName] ?: sound.codecName.uppercase()
    }
    return if ("Atmos" in profile) "$codec Atmos" else codec
}

internal fun nameChannels(sound: StreamEncoding): String? =
    CHANNEL_LAYOUT.find(sound.channelLayout.orEmpty())?.value
        ?: when (val channels = sound.channels ?: 0) {
            0 -> null
            6 -> "5.1"
            8 -> "7.1"
            else -> "$channels.0"
        }
