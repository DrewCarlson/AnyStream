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
package anystream.ui.video

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Tracks
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.Loader
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource

/** The audio track that the server chose, null when the player can use any. */
internal fun Tracks.findChosenAudio(source: PlaybackSource): Tracks.Group? =
    source.audioTrack
        ?.takeIf { source.method == PlaybackMethod.DIRECT }
        ?.let { groups.filter { group -> group.type == C.TRACK_TYPE_AUDIO }.getOrNull(it) }

/** Whether everything that [source] contains is played, tracks of unknown formats can be missing. */
internal fun Tracks.canPlay(source: PlaybackSource): Boolean {
    val choosesAudio = source.method == PlaybackMethod.DIRECT && source.audioTrack != null
    val playsAudio = if (choosesAudio) {
        findChosenAudio(source)?.isPlayed == true
    } else {
        isPlayed(C.TRACK_TYPE_AUDIO)
    }
    // Older servers don't send a method, nor which tracks there are.
    val isOldServer = source.method == null
    val needsVideo = if (isOldServer) containsType(C.TRACK_TYPE_VIDEO) else source.hasVideo
    val needsAudio = if (isOldServer) containsType(C.TRACK_TYPE_AUDIO) else source.hasAudio
    // It isn't selected while only the sound plays.
    val canPlayVideo = groups.any { it.type == C.TRACK_TYPE_VIDEO && it.canPlay }
    return (!needsVideo || canPlayVideo) && (!needsAudio || playsAudio)
}

private fun Tracks.isPlayed(type: @C.TrackType Int): Boolean = groups.any { it.type == type && it.isPlayed }

@get:OptIn(UnstableApi::class)
private val Tracks.Group.isPlayed: Boolean
    get() = (0 until length).any { isTrackSelected(it) && canPlay(it) }

private val Tracks.Group.canPlay: Boolean
    get() = (0 until length).any(::canPlay)

@OptIn(UnstableApi::class)
private fun Tracks.Group.canPlay(track: Int): Boolean {
    // Many decoders play more than they list, but not the Dolby Vision profiles they don't know.
    val canExceed = getTrackFormat(track).sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION
    return isTrackSupported(track, canExceed)
}

/** Whether the format is the problem, not the network. */
@get:OptIn(UnstableApi::class)
internal val PlaybackException.isUnplayable: Boolean
    get() = when (errorCode) {
        // Parsing, decoding and audio output
        in 3000..5999 -> true

        // Failed checks inside of the player
        PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK -> true

        else -> when (val cause = cause) {
            // Crashed while parsing
            is Loader.UnexpectedLoaderException -> true

            // Everything is loaded, but a decoder or the audio output hangs
            is StuckPlayerException -> cause.stuckType == StuckPlayerException.STUCK_PLAYING_NO_PROGRESS

            else -> false
        }
    }
