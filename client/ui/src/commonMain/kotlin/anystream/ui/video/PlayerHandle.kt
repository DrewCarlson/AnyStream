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

import anystream.client.AutomaticQuality
import anystream.client.PlayerTracks
import anystream.client.SeekPreviews
import anystream.client.api.PlaybackFailure
import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.PlaybackLimits
import anystream.models.SubtitleCue
import anystream.models.SubtitleTrack
import anystream.models.VideoQuality
import anystream.models.api.TvPlayback
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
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
        /** Null when nothing is limited. */
        val limits: PlaybackLimits? = null,
        /** Null when the player can't choose. */
        val automatic: AutomaticQuality? = null,
    )

    /** What the system shows about the current media, for example on the lock screen. */
    data class NowPlaying(
        val title: String,
        val subtitle: String? = null,
        val artworkUrl: String? = null,
        val album: String? = null,
        /** The place in what is played one after the other, null when there is only this one. */
        val queueIndex: Int? = null,
        val queueSize: Int? = null,
        val onPrevious: (() -> Unit)? = null,
        val onNext: (() -> Unit)? = null,
        /** What the play buttons of the system do once the media has ended, null to play it again. */
        val onPlayAtEnd: (() -> Unit)? = null,
        /** Null when the system shouldn't offer other speeds. */
        val onSpeed: ((Float) -> Unit)? = null,
    )

    /** What plays after the current media, without the user noticing that it is another file. */
    data class Next(
        val mediaLinkId: MediaLinkId,
        /** See [setLoudness]. */
        val loudness: Float = 1f,
        /** How long both are heard together, zero to play one directly after the other. */
        val crossfade: Duration = Duration.ZERO,
    )

    /** What the other values belong to. It changes a moment after [loadMediaLink], or when what was prepared starts. */
    val mediaLinkIdFlow: StateFlow<MediaLinkId?>

    /** What is on, and what the other values belong to, while a channel is played. It changes a moment after [loadChannel]. */
    val channelFlow: StateFlow<TvPlayback?>
    val progressFlow: StateFlow<Duration>
    val durationFlow: StateFlow<Duration>
    val bufferProgressFlow: StateFlow<Duration>
    val progressPercentFlow: StateFlow<Float>
    val bufferProgressPercentFlow: StateFlow<Float>
    val playWhenReadyFlow: StateFlow<Boolean>

    /** While it is true, nothing plays although [playWhenReadyFlow] stays true, for example during a call. */
    val isInterruptedFlow: StateFlow<Boolean>
    val stateFlow: StateFlow<State>

    /** A short message for the user while in [State.ERROR]. */
    val errorMessageFlow: StateFlow<String?>

    /** Why it is in [State.ERROR]. */
    val failure: PlaybackFailure get() = PlaybackFailure.MEDIA
    val canSkipForward: StateFlow<Boolean>
    val canSkipBackward: StateFlow<Boolean>

    val tracksFlow: StateFlow<PlayerTracks.State>

    /** The subtitles to draw over the picture. */
    val cuesFlow: StateFlow<List<SubtitleCue>>

    /** Play another audio track from the same position, [index] is an [AudioTrack.index]. */
    fun selectAudioTrack(index: Int)

    /** Show the subtitles with this [SubtitleTrack.id], or none. Images continue from the same position in a new session. */
    fun selectSubtitleTrack(id: String?)

    /** Of the session at the server, null while there is none. */
    val sessionToken: String?

    /** Show a [track] that the server has just stored for the current media and the session with this [token]. */
    fun addSubtitleTrack(
        track: SubtitleTrack,
        token: String?,
    )

    /** Show text subtitles later or earlier by [PlayerTracks.State.subtitleDelay], which is kept for this file. */
    fun delaySubtitles(delay: Duration)

    /** How much later than the picture the sound is, null for players that can't move it. */
    val audioDelayFlow: StateFlow<Duration?>

    /** Play the sound later or earlier, which is kept for this file. */
    fun delayAudio(delay: Duration)

    /** Empty until the server has told how the current media is played. */
    val qualitiesFlow: StateFlow<Qualities>

    /** Continue with at most this quality, or the original. It is used for everything played on this device. */
    fun selectQuality(quality: VideoQuality?)

    /** Continue with the quality that the connection allows, up to the one that was chosen before. */
    fun selectAutomaticQuality()

    /** Whether quiet speech is louder and loud effects are quieter. Null when it can't be changed. */
    val nightModeFlow: StateFlow<Boolean?>

    /** Continue with changed or original sound. It is used for everything played on this device. */
    fun setNightMode(isOn: Boolean)

    /** 1 is normal. */
    val speedFlow: StateFlow<Float>

    /** It is kept for everything that this player plays. Some outputs can only play at the normal speed, which is reported then. */
    fun setSpeed(speed: Float)

    /** Parts of the current media, in the order of their start. */
    val markersFlow: StateFlow<List<MediaMarker>>

    /** Null while there are no pictures for seeking. */
    val previewsFlow: StateFlow<SeekPreviews?>

    /** Only the picture and subtitles are drawn while it is true. */
    val isInPictureInPicture: StateFlow<Boolean>

    /** It keeps playing for an app that isn't visible, where the UI may not be updated. */
    val isInBackground: StateFlow<Boolean>

    /** Whether nothing stops it while the app can't be seen, for example in a minimized window. */
    val playsWhileHidden: Boolean get() = false

    fun setNowPlaying(nowPlaying: NowPlaying?)

    /** @param startAt where to start instead of the last position. */
    fun loadMediaLink(
        mediaLinkId: MediaLinkId,
        startAt: Duration? = null,
    )

    /** Load what is on a channel, from its position. The same file can follow itself there. */
    fun loadChannel(playback: TvPlayback)

    /** Load the current media again, continuing from the last position. */
    fun retry()

    fun play()

    fun pause()

    fun seekTo(position: Duration)

    /** Unlike [seekTo], another attempt to play continues at [position] too. */
    fun seekByUser(position: Duration)

    fun seekToPercent(percent: Float)

    fun skipTime(time: Duration)

    fun skipForward()

    fun skipBackward()

    /** What users with a limited viewing time have to know, see [anystream.client.viewingTimeHints]. */
    val viewingTimeHints: Flow<String> get() = emptyFlow()

    /** Where the user goes to, also with the buttons of the system. */
    val userSeeks: Flow<Duration> get() = emptyFlow()

    /** Whether the video would move on now, if [playWhenReadyFlow] wants it. */
    val isReady: Boolean get() = stateFlow.value == State.READY || stateFlow.value == State.ENDED

    /** Like [progressFlow], but as exact as the player knows it. */
    val position: Duration get() = progressFlow.value

    /** Like [seekTo], also by players that would show a picture nearby because that is faster. */
    fun seekExactlyTo(position: Duration) = seekTo(position)

    /** Play a little faster or slower than [speedFlow], which doesn't change. 1 ends it. */
    fun adjustSpeed(factor: Float) = Unit

    /** From 0 to 1, null when the app can't change it. */
    val volume: Float? get() = null

    fun changeVolume(volume: Float) = Unit

    /** Play the sound with this part of its samples, from 0 to 1. Unlike [volume] it isn't shown to the user. */
    fun setLoudness(loudness: Float) = Unit

    /**
     * Continue with [next] at the end of the current media, null for nothing. When that isn't possible in time
     * the player ends as usual. It has to be called again for every media.
     */
    fun prepareNext(next: Next?) = Unit

    fun togglePlaying() {
        if (playWhenReadyFlow.value) {
            pause()
        } else {
            play()
        }
    }

    fun dispose()
}
