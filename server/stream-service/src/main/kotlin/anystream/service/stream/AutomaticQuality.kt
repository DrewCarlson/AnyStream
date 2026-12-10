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

import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.StreamFormat
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.atMost
import anystream.service.stream.encoding.boxHeight
import anystream.service.stream.encoding.chooseAudioOutput
import anystream.service.stream.encoding.usefulBitrate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.Duration

/** Larger video is only used when the user allows it, most servers are too slow to encode it. */
private val DEFAULT_CEILING = VideoQuality(1080, 8_000_000)

/** What slower connections get, best first. */
private val LOWER_SIZES = listOf(
    DEFAULT_CEILING,
    VideoQuality(1080, 5_000_000),
    VideoQuality(720, 3_000_000),
    VideoQuality(480, 1_500_000),
    VideoQuality(360, 700_000),
)

/** Closer ones aren't worth another encoder. */
private const val MAX_STEP = 0.7

/** When the player doesn't know its bandwidth yet, enough for 720p. */
private const val DEFAULT_BANDWIDTH = 4_000_000

/** Segments of MPEG-TS and busy scenes need a bit more than the encoder was told. */
private const val BANDWIDTH_MARGIN = 1.1

/**
 * The sizes of a video that a player can change between by itself, best first. Empty when there would be
 * less than two.
 *
 * @param ceiling the most the user allows on this device.
 * @param limit for the bitrate of the whole stream, which no size exceeds.
 */
internal fun chooseSizes(
    info: MediaInfo,
    capabilities: ClientCapabilities,
    ceiling: VideoQuality?,
    limit: VideoQuality? = null,
    format: StreamFormat = StreamFormat.HLS,
): List<VideoQuality> {
    val video = info.video ?: return emptyList()
    val height = video.boxHeight ?: return emptyList()
    val allowed = (ceiling ?: DEFAULT_CEILING).atMost(limit)
    val most = if (limit == null) allowed else allowed.atMost(limit.withoutAudio(info, capabilities, allowed.bitrate, format))
    val box = chooseEncodeLimit(video, capabilities.playableIn(format), format).within(most)
    val best = VideoQuality(
        height = minOf(height, most.height, box.boxHeight),
        bitrate = min(most.bitrate, usefulBitrate(video, box)),
    )
    val lower = LOWER_SIZES.filter { it.height <= best.height && it.bitrate <= best.bitrate * MAX_STEP }
    return if (lower.isEmpty()) emptyList() else listOf(best) + lower
}

/** What is left for the picture, so that [StreamPlan.bandwidth] stays within this. */
private fun VideoQuality.withoutAudio(
    info: MediaInfo,
    capabilities: ClientCapabilities,
    maxBitrate: Int,
    format: StreamFormat,
): VideoQuality {
    // Only audio that needs less than this is copied.
    val audio = info.audio?.let {
        chooseAudioOutput(it, capabilities, mode = null, maxBitrate, isLastResort = false, format).bitrate
    } ?: 0
    return copy(bitrate = (bitrate / BANDWIDTH_MARGIN).toInt() - audio)
}

private val VideoLimit.boxHeight: Int get() = min(min(width, height), (max(width, height) * 9 / 16.0).roundToInt())

/**
 * How to convert a video to each of the [sizes] of [chooseSizes]. Their segments start at the same times and have the
 * same audio, so that a player can go on with another size after every segment.
 */
internal fun createSizePlans(
    info: MediaInfo,
    capabilities: ClientCapabilities,
    sizes: List<VideoQuality>,
    segmentDuration: Duration,
    failedMethod: PlaybackMethod?,
    subtitle: ImageSubtitle?,
    audioMode: AudioMode?,
    limit: VideoQuality? = null,
    format: StreamFormat = StreamFormat.HLS,
): List<StreamPlan> {
    // Keyframes of copied video are elsewhere, so it can't be one of the sizes.
    val choice = choosePlayback(
        info = info,
        capabilities = capabilities,
        failedMethod = failedMethod,
        quality = sizes.first(),
        limit = limit,
        allowVideoCopy = false,
        burnsSubtitle = subtitle != null,
        audioMode = audioMode,
        format = format,
    )
    val audioBitrate = info.audio?.bitrate
    val fitsAllSizes = info.audio == null || (audioBitrate != null && audioBitrate <= choice.audioOutput.bitrate)
    val plan = StreamPlan(
        info = info,
        copyVideo = false,
        // The smallest size needs most of its bandwidth for the picture.
        copyAudio = choice.copyAudio && fitsAllSizes && !(format == StreamFormat.DASH && info.audio?.codec in LATE_HEADER_AUDIO),
        segmentStarts = planSegments(info, segmentDuration),
        reasons = choice.reasons - PlaybackReason.KEYFRAMES,
        subtitle = subtitle,
        audioOutput = choice.audioOutput,
        format = format,
    )
    return sizes.map { size -> plan.copy(encodeLimit = choice.encodeLimit?.within(size), maxBitrate = size.bitrate) }
}

/** The best that fits into the [bandwidth] of the player, where it probably starts by itself. */
internal fun List<StreamPlan>.findStart(bandwidth: Int?): StreamPlan =
    firstOrNull { it.bandwidth <= (bandwidth ?: DEFAULT_BANDWIDTH) } ?: last()

/** What encoded segments need at most, in bits per second. */
internal val StreamPlan.bandwidth: Int
    get() = (((maxBitrate ?: 0) + audioBitrate) * BANDWIDTH_MARGIN).roundToInt()

/** Of the audio in the segments, 0 without any. */
internal val StreamPlan.audioBitrate: Long
    get() = info.audio?.let { audio -> audio.bitrate?.takeIf { copyAudio } ?: audioOutput.bitrate.toLong() } ?: 0
