/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import anystream.client.PlayerTracks
import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.SubtitleCue
import anystream.models.SubtitleTrack
import anystream.models.VideoQuality
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration

interface PlayerHandle {
    enum class State {
        IDLE,
        BUFFERING,
        READY,
        ENDED,
        ERROR,
    }

    data class Qualities(
        /** What can be chosen instead of the original, best first. Empty for older servers. */
        val options: List<VideoQuality> = emptyList(),
        /** One of [options], null for the original. */
        val selected: VideoQuality? = null,
        /** Null when it isn't known. */
        val original: VideoQuality? = null,
    )

    val progressFlow: StateFlow<Duration>
    val durationFlow: StateFlow<Duration>
    val bufferProgressFlow: StateFlow<Duration>
    val progressPercentFlow: StateFlow<Float>
    val bufferProgressPercentFlow: StateFlow<Float>
    val playWhenReadyFlow: StateFlow<Boolean>
    val stateFlow: StateFlow<State>

    /** A short message for the user while in [State.ERROR]. */
    val errorMessageFlow: StateFlow<String?>
    val canSkipForward: StateFlow<Boolean>
    val canSkipBackward: StateFlow<Boolean>

    val tracksFlow: StateFlow<PlayerTracks.State>

    /** The subtitles to draw over the picture. */
    val cuesFlow: StateFlow<List<SubtitleCue>>

    /** Play another audio track from the same position, [index] is an [AudioTrack.index]. */
    fun selectAudioTrack(index: Int)

    /** Show the subtitles with this [SubtitleTrack.id], or none. Images continue from the same position in a new session. */
    fun selectSubtitleTrack(id: String?)

    /** Empty until the server has told how the current media is played. */
    val qualitiesFlow: StateFlow<Qualities>

    /** Continue with at most this quality, or the original. It is used for everything played on this device. */
    fun selectQuality(quality: VideoQuality?)

    fun loadMediaLink(mediaLinkId: MediaLinkId)

    /** Load the current media again, continuing from the last position. */
    fun retry()

    fun play()

    fun pause()

    fun seekTo(position: Duration)

    fun seekToPercent(percent: Float)

    fun skipTime(time: Duration)

    fun skipForward()

    fun skipBackward()

    fun togglePlaying() {
        if (playWhenReadyFlow.value) {
            pause()
        } else {
            play()
        }
    }

    fun dispose()
}
