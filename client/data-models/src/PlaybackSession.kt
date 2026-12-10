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

/** One player that is streaming a file, a user can have several for the same file. */
@Serializable
data class PlaybackSession(
    val id: PlaybackSessionId,
    val state: PlaybackState,
    /** Null when this version doesn't know the method. */
    @Serializable(with = PlaybackMethodSerializer::class)
    val method: PlaybackMethod? = null,
    /** Why the file isn't played as it is. */
    @Serializable(with = PlaybackReasonsSerializer::class)
    val reasons: Set<PlaybackReason> = emptySet(),
    val transcode: TranscodeSession? = null,
)

/** The order matters, each method is a fallback for those before it. The names stand for every [StreamFormat]. */
enum class PlaybackMethod {
    /** The original file. */
    DIRECT,

    /** HLS with the original tracks. */
    HLS_COPY,

    /** HLS with either the video or the audio encoded. */
    HLS_PARTIAL,

    /** HLS with everything encoded. */
    HLS_FULL,
}

enum class PlaybackReason {
    CONTAINER,
    VIDEO_CODEC,
    VIDEO_PROFILE,
    VIDEO_LEVEL,
    VIDEO_BIT_DEPTH,

    /** The resolution or the frame rate. */
    VIDEO_SIZE,
    VIDEO_DYNAMIC_RANGE,
    VIDEO_TAG,
    VIDEO_INTERLACED,
    VIDEO_ROTATION,
    AUDIO_CODEC,
    AUDIO_PROFILE,
    AUDIO_CHANNELS,

    /** The player would pick another audio track. */
    AUDIO_TRACK,

    /** The user chose an [AudioMode], which changes the sound. */
    AUDIO_MODE,

    /** The video can't be cut into segments without encoding it. */
    KEYFRAMES,

    /** The user chose less than the original. */
    QUALITY,

    /** The original needs more bandwidth than the user may use. */
    BANDWIDTH_LIMIT,

    /** Image subtitles are drawn into the video. */
    SUBTITLES,

    /** The picture is on another device, which only shows text subtitles that are part of an HLS stream. */
    STREAMED_SUBTITLES,

    /** The player couldn't play a previous method. */
    PLAYER_FAILED,
}

/** How a player finds the segments of a stream. */
enum class StreamFormat {
    HLS,

    /** MPEG-DASH, with separate segments for video and audio. */
    DASH,
}

/** Newer servers can send methods that are not known here. */
internal object PlaybackMethodSerializer : TolerantEnumSerializer<PlaybackMethod>(PlaybackMethod.entries)

/** Other versions can know more formats. */
internal object StreamFormatSerializer : TolerantEnumSerializer<StreamFormat>(StreamFormat.entries)

/** Newer servers can send reasons that are not known here. */
internal object PlaybackReasonsSerializer : TolerantEnumSetSerializer<PlaybackReason>(PlaybackReason.entries)
