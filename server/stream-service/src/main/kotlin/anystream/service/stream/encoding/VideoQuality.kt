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

/** A 16:9 box the video has to fit in, and the most bandwidth it may use. */
data class VideoQuality(
    val height: Int,
    val bitrate: Int,
) {
    val width: Int get() = (height * 16 + 8) / 9
}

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
        val isLarger = quality.width > long * 1.05 && quality.height > short * 1.05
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
    return (8_000_000 * sizeFactor * rateFactor).toInt().coerceIn(500_000, 60_000_000)
}
