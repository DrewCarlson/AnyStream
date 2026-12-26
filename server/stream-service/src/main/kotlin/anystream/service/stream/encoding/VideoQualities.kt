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
package anystream.service.stream.encoding

import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.MediaInfo
import anystream.service.stream.scaleFor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val SIZE_TOLERANCE = 1.05
private const val BITRATE_TOLERANCE = 1.1
private const val MIN_BITRATE = 500_000

/** Best quality first. */
private val QUALITIES = listOf(
    VideoQuality(2160, 40_000_000),
    VideoQuality(2160, 20_000_000),
    VideoQuality(1080, 12_000_000),
    VideoQuality(1080, 8_000_000),
    VideoQuality(1080, 5_000_000),
    VideoQuality(720, 3_000_000),
    VideoQuality(480, 1_500_000),
    VideoQuality(360, 700_000),
)

/** What can be prepared, larger pictures take too long to convert and play as they are on what shows them. */
val PREPARED_QUALITIES: List<VideoQuality> = QUALITIES.filter { it.height <= 1080 }

/** H.264 needs more data than newer formats for the same picture. */
private fun codecEfficiency(codec: String): Double {
    return when (codec) {
        "hevc", "vp9" -> 1.6
        "av1" -> 2.0
        "mpeg2video" -> 0.6
        else -> 1.0
    }
}

/**
 * The qualities a user can choose for a video, next to the original. None is larger than
 * the video or uses more bandwidth than is useful.
 */
fun availableQualities(
    width: Int,
    height: Int,
    codec: String,
    bitrate: Long?,
): List<VideoQuality> {
    val long = maxOf(width, height)
    val short = minOf(width, height)
    val usefulBitrate = bitrate?.let { it * codecEfficiency(codec) } ?: Double.MAX_VALUE
    return QUALITIES.filter { quality ->
        // Wide films are shorter than their box, an exact comparison would drop their own size.
        val isLarger = quality.width > long * SIZE_TOLERANCE && quality.height > short * SIZE_TOLERANCE
        !isLarger && quality.bitrate < usefulBitrate
    }
}

/** The bandwidth that is enough for most content, used when nobody chose a quality. */
fun defaultBitrate(
    width: Int,
    height: Int,
    frameRate: Double?,
): Int {
    // 8 Mbps for 1080p at 24 fps. Neither larger pictures nor higher frame rates need proportionally more.
    val sizeFactor = Math.pow(width.toDouble() * height / (1920 * 1080), 0.75)
    val rateFactor = Math.pow((frameRate ?: 24.0).coerceIn(10.0, 120.0) / 24, 0.5)
    return (8_000_000 * sizeFactor * rateFactor).toInt().coerceIn(MIN_BITRATE, 60_000_000)
}

/**
 * The most encoded [video] needs when nobody chose a quality, more can't bring back what the file has lost.
 * Twice its average, as busy scenes need more.
 *
 * @param subtitle drawn into the video, which can make it larger.
 */
internal fun usefulBitrate(
    video: MediaInfo.VideoTrack,
    limit: VideoLimit,
    subtitle: ImageSubtitle? = null,
): Int {
    val scale = limit.scaleFor(video)
    val size = subtitle?.let { video.overlaySize(it, limit) }
    val enough = defaultBitrate(
        width = size?.width ?: ((video.width ?: limit.width) * scale).roundToInt(),
        height = size?.height ?: ((video.height ?: limit.height) * scale).roundToInt(),
        frameRate = video.frameRate?.coerceAtMost(limit.frameRate.toDouble()),
    )
    val useful = video.bitrate?.let { it * codecEfficiency(video.codec) } ?: return enough
    return min(enough.toDouble(), useful * 2).toInt().coerceAtLeast(MIN_BITRATE)
}

/** Whether [video] has about the size of this quality or less, false when its size is unknown. */
internal fun VideoQuality.holds(video: MediaInfo.VideoTrack): Boolean {
    if (video.width == null || video.height == null) return false
    return max(video.width, video.height) <= width * SIZE_TOLERANCE && min(video.width, video.height) <= height * SIZE_TOLERANCE
}

/**
 * The qualities of one file for a user who wants at most [wanted], null for the original.
 *
 * @param maxBitrate that is allowed for the whole stream.
 * @param allowsEncoding whether the video may be converted, nothing can be chosen otherwise.
 */
class SessionQualities internal constructor(
    info: MediaInfo,
    wanted: VideoQuality?,
    maxBitrate: Int? = null,
    internal val allowsEncoding: Boolean = true,
) {
    /** What encoded video has to fit into because of the allowed bitrate. */
    internal val limit: VideoQuality? = maxBitrate?.takeIf { info.video != null }?.let { bitrate ->
        VideoQuality(QUALITIES.firstOrNull { it.bitrate <= bitrate }?.height ?: QUALITIES.last().height, bitrate)
    }

    val isOriginalTooLarge: Boolean = limit != null && info.exceeds(limit.bitrate)

    /** All of them differ from the original. */
    private val offered: List<VideoQuality> = info.video
        ?.run { if (width == null || height == null) null else availableQualities(width, height, codec, info.bitrate) }
        .orEmpty()
        .filterNot { info.fits(it) || (limit != null && it.bitrate > limit.bitrate) }

    /** What the user wants, null when the original fits it. */
    internal val chosen: VideoQuality? = wanted
        ?.takeUnless { !allowsEncoding || info.fits(it) }
        ?.let { most ->
            val lowest = offered.lastOrNull() ?: return@let null
            val best = info.reduceTo(most.atMost(limit))
            if (best.height < lowest.height || best.bitrate < lowest.bitrate) lowest else best
        }

    /** The one that comes closest to an original that is too large. */
    private val best: VideoQuality? = limit?.takeIf { isOriginalTooLarge && allowsEncoding }?.let(info::reduceTo)

    /** One of [available], null when the original isn't reduced. */
    val current: VideoQuality? = chosen ?: best

    /** Empty when the video can't be reduced, because its size isn't known or the user may not convert it. */
    val available: List<VideoQuality> = (offered.takeIf { allowsEncoding }.orEmpty() + listOfNotNull(chosen, best))
        .distinct()
        .sortedWith(compareByDescending(VideoQuality::height).thenByDescending(VideoQuality::bitrate))

    /** Null when the size or bitrate isn't known. */
    val original: VideoQuality? = info.video?.boxHeight?.let { height ->
        info.bitrate?.let { VideoQuality(height, it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
    }
}

internal fun VideoQuality.atMost(other: VideoQuality?): VideoQuality =
    if (other == null) this else VideoQuality(min(height, other.height), min(bitrate, other.bitrate))

/** An unknown bitrate counts as too high. */
internal fun MediaInfo.exceeds(maxBitrate: Int): Boolean = video != null && (bitrate == null || bitrate > maxBitrate)

/** A file between two of the usual qualities would lose more than necessary with the lower one. */
private fun MediaInfo.reduceTo(most: VideoQuality) =
    VideoQuality(
        height = min(most.height, video?.boxHeight ?: most.height),
        bitrate = min(most.bitrate.toDouble(), usefulBitrate).toInt(),
    )

/** What H.264 needs for the same picture. */
private val MediaInfo.usefulBitrate: Double
    get() = bitrate?.let { it * codecEfficiency(video?.codec.orEmpty()) } ?: Double.MAX_VALUE

/** An unknown bitrate counts as the usual one for the size. */
internal fun MediaInfo.fits(quality: VideoQuality): Boolean {
    if (video?.width == null || video.height == null) return true
    val bitrate = bitrate ?: defaultBitrate(video.width, video.height, video.frameRate).toLong()
    return quality.holds(video) && bitrate <= quality.bitrate * BITRATE_TOLERANCE
}

/** The height of the 16:9 box around the video, 1080 for a film with 1920x800. */
internal val MediaInfo.VideoTrack.boxHeight: Int?
    get() {
        if (width == null || height == null) return null
        val exact = max(min(width, height), (max(width, height) * 9 / 16.0).roundToInt())
        return QUALITIES.map(VideoQuality::height).firstOrNull { max(it, exact) <= min(it, exact) * SIZE_TOLERANCE } ?: exact
    }
