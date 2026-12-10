/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.models

import kotlinx.serialization.Serializable

/** What a player can play, separately for original files and the formats of streams. */
@Serializable
data class ClientCapabilities(
    val direct: List<PlayableFormat> = emptyList(),
    val hls: List<PlayableFormat> = emptyList(),
    /** Whether the player plays [PlaybackSource.audioTrack] of an original file, instead of picking one itself. */
    val selectsAudioTrack: Boolean = false,
    /** How many channels can be heard on the connected speakers or headphones, null counts as stereo. */
    val outputChannels: Int? = null,
    /** Always in fmp4. Empty when the player doesn't support DASH, older servers ignore it. */
    val dash: List<PlayableFormat> = emptyList(),
)

/** The container, video and audio have to match within the same entry. */
@Serializable
data class PlayableFormat(
    /** direct: mp4, mov, mkv, webm, avi. hls: ts, fmp4. dash: fmp4. */
    val containers: Set<String>,
    val video: List<VideoFormat> = emptyList(),
    val audio: List<AudioFormat> = emptyList(),
)

/** Names and levels are the ones ffprobe uses, a null limit is not checked. */
@Serializable
data class VideoFormat(
    val codec: String,
    /** Like "High", "Main 10" or "Profile 0". */
    val profiles: Set<String>? = null,
    /** 5.1 is 51 for h264, 153 for hevc and 13 for av1. Never known for vp8 and vp9. */
    val maxLevel: Int? = null,
    val maxBitDepth: Int? = null,
    /** One of them has to fit. */
    val limits: List<VideoLimit>? = null,
    /** What the player accepts, whatever the display can show. */
    val dynamicRanges: Set<DynamicRange> = setOf(DynamicRange.SDR),
    /** Only checked for mp4 and mov files. */
    val codecTags: Set<String>? = null,
    val interlaced: Boolean = true,
)

/** The sides are interchangeable, for portrait video. */
@Serializable
data class VideoLimit(
    val width: Int,
    val height: Int,
    val frameRate: Int,
)

@Serializable
data class AudioFormat(
    /** eac3 with Atmos is "eac3_joc" and all kinds of PCM are "pcm". */
    val codec: String,
    val maxChannels: Int? = null,
    val profiles: Set<String>? = null,
)

/** Older servers can't read new values, add an optional field to [VideoFormat] instead. */
@Serializable
enum class DynamicRange {
    SDR,

    /** Also HDR10+. */
    HDR10,

    HLG,

    /** Without a base layer that other decoders can show. */
    DOLBY_VISION,
}
