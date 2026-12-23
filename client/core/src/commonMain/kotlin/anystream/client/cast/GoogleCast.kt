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
package anystream.client.cast

import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.PlayableFormat
import anystream.models.PlaybackSource
import anystream.models.SubtitleTrack
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import io.ktor.http.Url

const val CAST_LABEL = "Play on a TV"

const val CAST_UNREACHABLE =
    "The TV can't reach the server at this address. Connect with its address in your network instead of \"localhost\""

const val CAST_CONNECTION_LOST = "The connection to the TV was lost"

/** Of devices that play 4K, HEVC and HDR. All others are treated like the oldest Chromecast. */
private val LARGE_MODELS = setOf("Chromecast Ultra", "Google TV Streamer")

private val FULL_HD = VideoLimit(1920, 1080, 30)

private fun h264(
    maxLevel: Int,
    vararg limits: VideoLimit,
) = VideoFormat(
    codec = "h264",
    profiles = setOf("Constrained Baseline", "Baseline", "Main", "High"),
    maxLevel = maxLevel,
    maxBitDepth = 8,
    limits = limits.asList(),
    interlaced = false,
)

private val HEVC = VideoFormat(
    codec = "hevc",
    profiles = setOf("Main", "Main 10"),
    maxLevel = 153,
    maxBitDepth = 10,
    limits = listOf(VideoLimit(3840, 2160, 60)),
    dynamicRanges = setOf(DynamicRange.SDR, DynamicRange.HDR10, DynamicRange.HLG),
    interlaced = false,
)

/**
 * What the default receiver of Google plays, always as a stream because it can't choose the audio track of a file.
 *
 * @param modelName null when it isn't known.
 */
fun castCapabilities(modelName: String?): ClientCapabilities {
    val isLarge = modelName in LARGE_MODELS
    val video = if (isLarge) h264(42, VideoLimit(1920, 1080, 60)) else h264(41, FULL_HD, VideoLimit(1280, 720, 60))
    // Whether the TV plays surround sound isn't known.
    val audio = listOf(AudioFormat("aac", maxChannels = 2))
    return ClientCapabilities(
        hls = listOf(PlayableFormat(setOf("ts"), listOf(video), audio)),
        // In HLS the receiver has to be told about fmp4 segments, a manifest does that itself.
        dash = listOf(PlayableFormat(setOf("fmp4"), listOfNotNull(video, HEVC.takeIf { isLarge }), audio)),
    )
}

/** False for addresses that only lead to the server on this device. */
fun canCastFrom(url: String): Boolean {
    val host = Url(url).host.trim('[', ']').lowercase()
    return host != "localhost" && !host.endsWith(".localhost") && host != "::1" && host != "0.0.0.0" && !host.startsWith("127.")
}

/** The receiver only knows one of the names for HLS. */
val PlaybackSource.castMimeType: String get() = if (isDash) mimeType else "application/x-mpegURL"

/** A subtitle that the TV loads next to the stream. */
data class CastSubtitle(
    val trackId: Int,
    val track: SubtitleTrack,
    val url: String,
)

/** Images are already part of the picture. */
val PlaybackSource.castSubtitles: List<CastSubtitle>
    get() = subtitleTracks.mapIndexedNotNull { index, track ->
        track.url?.let { CastSubtitle(index + 1, track, "$it&format=vtt") }
    }
