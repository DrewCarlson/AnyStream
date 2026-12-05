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
package anystream.service.stream.prepared

import anystream.models.DynamicRange
import anystream.models.VideoQuality
import anystream.service.stream.MediaInfo
import anystream.service.stream.StreamPlan
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.encodedSize
import anystream.service.stream.encoding.fits
import java.nio.file.Path
import kotlin.math.max
import kotlin.math.min

/** Scaled video can differ by a few lines. */
private const val MIN_SIZE = 0.9

/** Twice the bitrate is hardly visible, but converting takes the processor for the whole video. */
private const val MIN_BITRATE = 0.5

private val FULL_HD = VideoQuality(1080, 8_000_000)

/** A file that was converted in advance. */
internal class PreparedCandidate(
    val path: Path,
    val info: MediaInfo,
    /** What was ordered, the file can need less. */
    val quality: VideoQuality,
)

/**
 * Those that look about as good as what the server would convert while playing, the best first.
 *
 * @param live how the original would be converted.
 * @param wanted the most that the user chose.
 * @param acceptsLess for users who can't play the original otherwise.
 */
internal fun findBestPrepared(
    candidates: List<PreparedCandidate>,
    live: StreamPlan,
    wanted: VideoQuality?,
    acceptsLess: Boolean,
): List<PreparedCandidate> {
    val video = live.info.video?.takeIf { it.width != null && it.height != null } ?: return emptyList()
    // Prepared versions are always SDR.
    if (!acceptsLess && live.videoTarget.dynamicRange != DynamicRange.SDR) return emptyList()
    val liveSize = video.encodedSize(live.encodeLimit)
    // Without a choice, Full HD is enough on every screen and larger pictures aren't prepared.
    val scale = when (wanted) {
        null -> minOf(1.0, FULL_HD.width.toDouble() / liveSize.long, FULL_HD.height.toDouble() / liveSize.short)
        else -> 1.0
    }
    val minPixels = MIN_SIZE * scale * scale * liveSize.width * liveSize.height
    val liveBitrate = live.videoTarget.h264BitrateFor(live.maxBitrate ?: 0)
    val minBitrate = MIN_BITRATE * if (wanted == null) minOf(liveBitrate, FULL_HD.bitrate) else liveBitrate
    return candidates
        .filter { wanted == null || it.fits(wanted) }
        .filter { acceptsLess || (it.pixels >= minPixels && it.quality.bitrate >= minBitrate) }
        .sortedWith(compareByDescending(PreparedCandidate::pixels).thenByDescending { it.quality.bitrate })
}

/** What was ordered in the same quality is as large as converting the original now, apart from the other audio tracks. */
private fun PreparedCandidate.fits(wanted: VideoQuality): Boolean =
    info.fits(wanted) || (quality.height <= wanted.height && quality.bitrate <= wanted.bitrate)

private val FrameSize.long: Int get() = max(width, height)
private val FrameSize.short: Int get() = min(width, height)

private val PreparedCandidate.pixels: Int get() = info.video?.run { (width ?: 0) * (height ?: 0) } ?: 0
