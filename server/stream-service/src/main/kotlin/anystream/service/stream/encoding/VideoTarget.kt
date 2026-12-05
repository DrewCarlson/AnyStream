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

import anystream.models.DynamicRange

private const val DEFAULT_FRAME_RATE = 30.0

/** @param number as ffprobe reports it, with the most pixels in a picture and in a second. */
private class Level(
    val number: Int,
    val pictureSize: Int,
    val pixelRate: Int,
)

private val HEVC_LEVELS = listOf(
    Level(90, 552_960, 16_588_800),
    Level(93, 983_040, 33_177_600),
    Level(120, 2_228_224, 66_846_720),
    Level(123, 2_228_224, 133_693_440),
    Level(150, 8_912_896, 267_386_880),
    Level(153, 8_912_896, 534_773_760),
    Level(156, 8_912_896, 1_069_547_520),
)

private val AV1_LEVELS = listOf(
    Level(4, 665_856, 19_975_680),
    Level(5, 1_065_024, 31_950_720),
    Level(8, 2_359_296, 70_778_880),
    Level(9, 2_359_296, 141_557_760),
    Level(12, 8_912_896, 267_386_880),
    Level(13, 8_912_896, 534_773_760),
    Level(14, 8_912_896, 1_069_547_520),
)

/** What video is encoded to. The names of codecs and profiles are the ones that ffprobe and the players use. */
enum class VideoTarget(
    val codec: String,
    internal val profile: String,
    /** How much more H.264 needs for the same picture. Less than what slow encoders reach, as these have to be fast. */
    private val efficiency: Double,
    internal val bitDepth: Int = 8,
    internal val dynamicRange: DynamicRange = DynamicRange.SDR,
) {
    H264("h264", "Main", efficiency = 1.0),
    HEVC("hevc", "Main", efficiency = 1.4),
    HEVC_HDR10("hevc", "Main 10", efficiency = 1.4, bitDepth = 10, dynamicRange = DynamicRange.HDR10),
    AV1("av1", "Main", efficiency = 1.6),
    ;

    /** Of the HLS segments. */
    internal val container: String get() = if (this == H264) "ts" else "fmp4"

    /** What is needed for a picture that needs [bitrate] in H.264. */
    internal fun bitrateFor(bitrate: Int): Int = (bitrate / efficiency).toInt()

    /** What H.264 needs for a picture that needs [bitrate] here. */
    internal fun h264BitrateFor(bitrate: Int): Int = (bitrate * efficiency).toInt()

    /** The lowest level for this [size], only for the efficient codecs. */
    internal fun findLevel(
        size: FrameSize,
        frameRate: Double?,
    ): Int {
        val levels = if (this == AV1) AV1_LEVELS else HEVC_LEVELS
        val pixels = size.width * size.height
        val pixelRate = pixels * (frameRate ?: DEFAULT_FRAME_RATE)
        return (levels.find { pixels <= it.pictureSize && pixelRate <= it.pixelRate } ?: levels.last()).number
    }

    /** The name in playlists as in RFC 6381, null for H.264, which players recognize by themselves. */
    internal fun codecString(
        size: FrameSize,
        frameRate: Double?,
    ): String? =
        when (this) {
            H264 -> null
            HEVC -> "hvc1.1.6.L${findLevel(size, frameRate)}.B0"
            HEVC_HDR10 -> "hvc1.2.4.L${findLevel(size, frameRate)}.B0"
            AV1 -> "av01.0.${findLevel(size, frameRate).toString().padStart(2, '0')}M.08"
        }
}
