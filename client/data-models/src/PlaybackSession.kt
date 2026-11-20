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

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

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

/** The order matters, each method is a fallback for those before it. */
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

    /** The video can't be cut into segments without encoding it. */
    KEYFRAMES,

    /** The user chose less than the original. */
    QUALITY,

    /** Image subtitles are drawn into the video. */
    SUBTITLES,

    /** The player couldn't play a previous method. */
    PLAYER_FAILED,
}

/** Newer servers can send methods that are not known here. */
internal object PlaybackMethodSerializer : KSerializer<PlaybackMethod?> {
    private val delegate = String.serializer().nullable
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(
        encoder: Encoder,
        value: PlaybackMethod?,
    ) = delegate.serialize(encoder, value?.name)

    override fun deserialize(decoder: Decoder): PlaybackMethod? {
        val name = delegate.deserialize(decoder)
        return PlaybackMethod.entries.firstOrNull { it.name == name }
    }
}

/** Newer servers can send reasons that are not known here. */
internal object PlaybackReasonsSerializer : KSerializer<Set<PlaybackReason>> {
    private val delegate = SetSerializer(String.serializer())
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(
        encoder: Encoder,
        value: Set<PlaybackReason>,
    ) = delegate.serialize(encoder, value.mapTo(mutableSetOf(), PlaybackReason::name))

    override fun deserialize(decoder: Decoder): Set<PlaybackReason> {
        val names = delegate.deserialize(decoder)
        return PlaybackReason.entries.filterTo(mutableSetOf()) { it.name in names }
    }
}
