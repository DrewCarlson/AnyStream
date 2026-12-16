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

import anystream.models.DynamicRange
import anystream.models.PlayableFormat
import anystream.models.StreamFormat
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.VideoTarget
import anystream.service.stream.encoding.encodedSize

private val FULL_HD = VideoQuality(1080, Int.MAX_VALUE)

/** @param limit what the encoded video has to fit into. */
internal data class EncodingChoice(
    val target: VideoTarget,
    val limit: VideoLimit,
)

/**
 * How to encode [video] for a player that supports [formats]. H.264 is used unless one of the [encoders] is fast
 * enough for a better codec and nothing gets smaller by it.
 *
 * @param quality less than the original.
 * @param limit what the video has to fit into because of its bitrate.
 */
internal fun chooseEncoding(
    video: MediaInfo.VideoTrack,
    formats: List<PlayableFormat>,
    quality: VideoQuality?,
    limit: VideoQuality?,
    encoders: List<EfficientEncoder>,
    burnsSubtitle: Boolean,
    format: StreamFormat = StreamFormat.HLS,
): EncodingChoice {
    fun VideoLimit.reduceFor(target: VideoTarget): VideoLimit {
        // Colors are converted by the processor, which is too slow for larger video on most servers.
        val most = quality ?: FULL_HD.takeIf { video.dynamicRange != target.dynamicRange }
        return within(most).within(limit)
    }

    val h264 = EncodingChoice(VideoTarget.H264, chooseEncodeLimit(video, formats, format).reduceFor(VideoTarget.H264))
    // It isn't known whether hardware is fast enough for a size that isn't known.
    if (video.width == null || video.height == null) return h264
    return efficientTargets(video, burnsSubtitle).firstNotNullOfOrNull { target ->
        val usable = encoders.filter { it.target == target }.ifEmpty { return@firstNotNullOfOrNull null }
        findLimit(video, formats, target) { it.reduceFor(target) }
            ?.takeIf { best ->
                video.isKeptBy(best, h264.limit) &&
                    usable.any { it.isFastEnough(video.encodedSize(best), video.encodedFrameRate(best)) }
            }?.let { EncodingChoice(target, it) }
    } ?: h264
}

/** Best first. More devices have hardware that decodes HEVC, AV1 is mostly for browsers. */
private fun efficientTargets(
    video: MediaInfo.VideoTrack,
    burnsSubtitle: Boolean,
): List<VideoTarget> =
    listOfNotNull(
        // Subtitles are drawn with SDR colors, which would be far too bright.
        VideoTarget.HEVC_HDR10.takeIf { video.dynamicRange == DynamicRange.HDR10 && !burnsSubtitle },
        VideoTarget.HEVC,
        VideoTarget.AV1,
    )

/** The best size in which the player supports [target], null when it doesn't. */
private fun findLimit(
    video: MediaInfo.VideoTrack,
    formats: List<PlayableFormat>,
    target: VideoTarget,
    reduce: (VideoLimit) -> VideoLimit,
): VideoLimit? =
    formats
        .filter { "fmp4" in it.containers }
        .flatMap(PlayableFormat::video)
        .filter { it.plays(target) }
        .mapNotNull { format ->
            val limits = format.limits.orEmpty().ifEmpty { listOf(DEFAULT_ENCODE_LIMIT) }
            reduce(limits.findBest(video)).takeIf { limit ->
                val level = target.findLevel(video.encodedSize(limit), video.encodedFrameRate(limit))
                format.maxLevel?.let { level <= it } != false
            }
        }.ifEmpty { null }
        ?.findBest(video)

private fun VideoFormat.plays(target: VideoTarget): Boolean =
    codec == target.codec &&
        profiles?.contains(target.profile) != false &&
        maxBitDepth?.let { target.bitDepth <= it } != false &&
        target.dynamicRange in dynamicRanges

private fun MediaInfo.VideoTrack.isKeptBy(
    limit: VideoLimit,
    other: VideoLimit,
): Boolean = limit.scaleFor(this) >= other.scaleFor(this) && encodedFrameRate(limit) >= encodedFrameRate(other)

/** The most there can be when nothing is known about it. */
internal fun MediaInfo.VideoTrack.encodedFrameRate(limit: VideoLimit?): Double =
    minOf(frameRate ?: Double.MAX_VALUE, limit?.frameRate?.toDouble() ?: Double.MAX_VALUE)
