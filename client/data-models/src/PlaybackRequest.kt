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
import kotlin.time.Duration

/** The first message of a player after it is authorized. */
@Serializable
data class PlaybackRequest(
    /** Codec names for older servers, newer ones only use them without [capabilities]. */
    val supportedVideoCodecs: List<String> = emptyList(),
    val supportedAudioCodecs: List<String> = emptyList(),
    val capabilities: ClientCapabilities? = null,
    /** The token of the previous session of this player, which the server ends first. */
    val replaces: String? = null,
    /**
     * The token of the session after which this one plays, for music without a gap. Both count as one stream,
     * older servers ignore it.
     */
    val follows: String? = null,
    /** What the player couldn't play, only later methods are chosen. */
    @Serializable(with = PlaybackMethodSerializer::class)
    val failedMethod: PlaybackMethod? = null,
    /** Remembered for other files of the same title. */
    val tracks: TrackChoice? = null,
    /** The most the video may use, null for the original quality. */
    val quality: VideoQuality? = null,
    /** Whether the player chooses the quality by itself, up to [quality]. Older servers ignore it. */
    val adaptsQuality: Boolean = false,
    /** What the stream should need at most when it starts with [adaptsQuality], in bits per second. Null when it isn't known. */
    val bandwidth: Int? = null,
    /** Whether the player understands [PlaybackSource.burnedSubtitle], servers don't draw image subtitles for others. */
    val burnsSubtitles: Boolean = false,
    /**
     * Whether a text subtitle has to be part of the stream, because the picture is shown by another device.
     * Older servers can still choose the original file.
     */
    val streamsSubtitles: Boolean = false,
    /** Null for the original sound. */
    @Serializable(with = AudioModeSerializer::class)
    val audioMode: AudioMode? = null,
    /**
     * Null when the server may choose. DASH is only used for video and by players that support it, otherwise
     * the stream is HLS. Older servers ignore it.
     */
    @Serializable(with = StreamFormatSerializer::class)
    val streamFormat: StreamFormat? = null,
    /**
     * Where the player starts when it doesn't continue at the stored position. Only tells what to convert first,
     * older servers ignore it.
     */
    val startPosition: Duration? = null,
    val channelId: String? = null,
    val airingStart: Long? = null,
)
