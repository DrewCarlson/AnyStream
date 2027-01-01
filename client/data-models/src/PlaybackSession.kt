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
import kotlin.time.Instant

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
    /** Null when the player doesn't tell. This and everything below is missing for older servers. */
    val isPaused: Boolean? = null,
    /** The name of the device or browser. */
    val device: String? = null,
    /** Like Android or Web. */
    val client: String? = null,
    /** Only for music and audiobooks, which don't have a [MediaLookupResponse][anystream.models.api.MediaLookupResponse]. */
    val audioTitle: AudioTitle? = null,
    /** What the original file contains. */
    val source: StreamDetails? = null,
    /** What is delivered, null for the original file. */
    val output: StreamDetails? = null,
    /** Whether a file that was converted in advance is played instead of the original. */
    val isOptimized: Boolean = false,
    /** Pictures of the video by position, `/{milliseconds}.jpg` has to follow. Null when there are none. */
    val previewsUrl: String? = null,
    /** Whether the player is outside the home network. Null when it isn't known, like everything below. */
    val isRemote: Boolean? = null,
    val channelId: String? = null,
    val isBuffering: Boolean? = null,
    val startedAt: Instant? = null,
    /** What was sent on average in the last half minute, in bits per second. */
    val bandwidth: Long? = null,
    /** Everyone who watches together, with the user of this session. */
    val group: List<UserId> = emptyList(),
    /** Whether it takes a [SessionCommand][anystream.models.api.SessionCommand]. */
    val canControl: Boolean = false,
    /** The session that this one goes on with, for example after the quality was changed. */
    val replaces: PlaybackSessionId? = null,
)

@Serializable
data class AudioTitle(
    val title: String,
    /** The artist or authors. */
    val artist: String? = null,
    /** Whose poster is the cover, if there is one. */
    val coverId: MetadataId? = null,
)

/** Only of the tracks that are played. Codecs have the names of ffprobe, and null is unknown or missing. */
@Serializable
data class StreamDetails(
    /** Of a file, or the [StreamFormat] in lower case. */
    val container: String? = null,
    val videoCodec: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    @Serializable(with = DynamicRangeSerializer::class)
    val dynamicRange: DynamicRange? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    /** In bits per second, the most for what is encoded. */
    val bitrate: Long? = null,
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

internal object DynamicRangeSerializer : TolerantEnumSerializer<DynamicRange>(DynamicRange.entries)

/** Other versions can know more formats. */
internal object StreamFormatSerializer : TolerantEnumSerializer<StreamFormat>(StreamFormat.entries)

/** Newer servers can send reasons that are not known here. */
internal object PlaybackReasonsSerializer : TolerantEnumSetSerializer<PlaybackReason>(PlaybackReason.entries)
