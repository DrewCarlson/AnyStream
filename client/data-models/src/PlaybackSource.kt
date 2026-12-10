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

const val DASH_MIME_TYPE = "application/dash+xml"

/** What to play, sent as an extra `source` key next to the first [PlaybackState]. */
@Serializable
data class PlaybackSource(
    /** Relative to the server when it is sent. */
    val url: String,
    val mimeType: String,
    /** Null when it isn't known, there is no other method to try then. */
    @Serializable(with = PlaybackMethodSerializer::class)
    val method: PlaybackMethod? = null,
    val hasVideo: Boolean = true,
    val hasAudio: Boolean = true,
    /** The position among the audio tracks of the original file. Streams only contain this track. */
    val audioTrack: Int? = null,
    /** All tracks of the original file, empty for older servers. */
    val audioTracks: List<AudioTrack> = emptyList(),
    /** Also those in files next to the video. */
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    /** The [SubtitleTrack.id] to show, null for none. */
    val subtitleTrack: String? = null,
    /** Whether the user may look for more subtitles at online providers. False for older servers. */
    val canFindSubtitles: Boolean = false,
    /** Whether image subtitles can be chosen, which starts a new session. False for older servers. */
    val canBurnSubtitles: Boolean = false,
    /** The subtitle that is part of the picture, players must not load or draw it. */
    val burnedSubtitle: String? = null,
    /**
     * The same HLS stream with the text subtitles of [subtitleTracks] in their order, for players that can't draw them
     * over the picture. Null without any, for original files and older servers.
     */
    val masterUrl: String? = null,
    /** What can be chosen instead of the original, best first. Empty for older servers and without video. */
    val qualities: List<VideoQuality> = emptyList(),
    /** One of [qualities], null when the original wasn't reduced. The first one is the best that [limits] allow. */
    val quality: VideoQuality? = null,
    /** Null when the size or bandwidth of the file isn't known. */
    val originalQuality: VideoQuality? = null,
    /** Null when nothing of this file is limited for the user, and for older servers. */
    val limits: PlaybackLimits? = null,
    /** Whether the player can choose between several qualities by itself. False for older servers. */
    val canAdaptQuality: Boolean = false,
    /** Whether [url] contains several qualities, [quality] is the most then. */
    val adaptsQuality: Boolean = false,
    /** What can be chosen instead of the original sound, empty for older servers and without audio. */
    @Serializable(with = AudioModesSerializer::class)
    val audioModes: Set<AudioMode> = emptySet(),
    /** One of [audioModes], null for the original sound. */
    @Serializable(with = AudioModeSerializer::class)
    val audioMode: AudioMode? = null,
    /** Pictures for seeking in the BIF format, null when there are none. */
    val previewsUrl: String? = null,
    /** In the order of their start, empty for older servers. */
    @Serializable(with = MediaMarkersSerializer::class)
    val markers: List<MediaMarker> = emptyList(),
    /** Of the video at [url], in frames per second. Null when it isn't known, as for older servers. */
    val frameRate: Double? = null,
) {
    /** Whether [url] is a DASH manifest, streams are HLS otherwise. */
    val isDash: Boolean get() = mimeType == DASH_MIME_TYPE

    /** Null when it can't be changed. */
    val isNightModeOn: Boolean? get() = if (AudioMode.NIGHT in audioModes) audioMode == AudioMode.NIGHT else null
}
