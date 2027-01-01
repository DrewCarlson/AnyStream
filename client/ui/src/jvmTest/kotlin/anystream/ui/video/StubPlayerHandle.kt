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

import anystream.client.PlayerTracks
import anystream.client.SeekPreviews
import anystream.client.api.PlaybackFailure
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.SubtitleCue
import anystream.models.SubtitleTrack
import anystream.models.VideoQuality
import anystream.models.api.TvPlayback
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal val PLAYED_LINK = MediaLinkId("2")

/** Plays nothing, but shows what the player screen asked for. */
internal class StubPlayerHandle(
    position: Duration = 10.minutes,
    duration: Duration = 40.minutes,
) : PlayerHandle {
    val calls = mutableListOf<String>()
    val seeks = mutableListOf<Duration>()

    override val mediaLinkIdFlow = MutableStateFlow<MediaLinkId?>(PLAYED_LINK)
    override val channelFlow = MutableStateFlow<TvPlayback?>(null)
    override val progressFlow = MutableStateFlow(position)
    override val durationFlow = MutableStateFlow(duration)
    override val bufferProgressFlow = MutableStateFlow(position)
    override val progressPercentFlow = MutableStateFlow((position / duration).toFloat())
    override val bufferProgressPercentFlow = MutableStateFlow((position / duration).toFloat())
    override val playWhenReadyFlow = MutableStateFlow(true)
    override val isInterruptedFlow = MutableStateFlow(false)
    override val stateFlow = MutableStateFlow(PlayerHandle.State.READY)
    override val errorMessageFlow = MutableStateFlow<String?>(null)
    override var failure = PlaybackFailure.MEDIA
    override val canSkipForward = MutableStateFlow(true)
    override val canSkipBackward = MutableStateFlow(true)
    override val tracksFlow = MutableStateFlow(PlayerTracks.State())
    override val cuesFlow = MutableStateFlow(emptyList<SubtitleCue>())
    override val qualitiesFlow = MutableStateFlow(PlayerHandle.Qualities())
    override val nightModeFlow = MutableStateFlow<Boolean?>(null)
    override val audioDelayFlow = MutableStateFlow<Duration?>(null)
    override val markersFlow = MutableStateFlow(emptyList<MediaMarker>())
    override val previewsFlow = MutableStateFlow<SeekPreviews?>(null)
    override val speedFlow = MutableStateFlow(1f)
    override val isInBackground = MutableStateFlow(false)
    override val isInPictureInPicture = MutableStateFlow(false)
    override var playsWhileHidden = false

    override fun selectAudioTrack(index: Int) {
        calls += "audio $index"
    }

    override fun selectSubtitleTrack(id: String?) {
        calls += "subtitles $id"
    }

    override val sessionToken = "token"

    override fun addSubtitleTrack(
        track: SubtitleTrack,
        token: String?,
    ) {
        calls += "add ${track.id} for $token"
    }

    override fun selectQuality(quality: VideoQuality?) {
        calls += "quality $quality"
    }

    override fun selectAutomaticQuality() {
        calls += "automatic quality"
    }

    override fun setNightMode(isOn: Boolean) {
        calls += "night mode $isOn"
    }

    override fun delaySubtitles(delay: Duration) {
        tracksFlow.value = tracksFlow.value.copy(subtitleDelay = delay)
    }

    override fun delayAudio(delay: Duration) {
        audioDelayFlow.value = delay
    }

    override fun setSpeed(speed: Float) {
        speedFlow.value = speed
    }

    var nowPlaying: PlayerHandle.NowPlaying? = null
        private set

    override fun setNowPlaying(nowPlaying: PlayerHandle.NowPlaying?) {
        this.nowPlaying = nowPlaying
    }

    var loudness = 1f
        private set

    override fun setLoudness(loudness: Float) {
        this.loudness = loudness
    }

    var next: PlayerHandle.Next? = null
        private set

    override fun prepareNext(next: PlayerHandle.Next?) {
        this.next = next
    }

    /** What it does with something new. */
    var loadedState = PlayerHandle.State.READY

    override fun loadMediaLink(
        mediaLinkId: MediaLinkId,
        startAt: Duration?,
    ) {
        calls += "load ${mediaLinkId.value}"
        startAt?.let(::seekTo)
        stateFlow.value = loadedState
        playWhenReadyFlow.value = true
        mediaLinkIdFlow.value = mediaLinkId
    }

    override fun loadChannel(playback: TvPlayback) {
        loadMediaLink(checkNotNull(playback.file), playback.position.milliseconds)
        channelFlow.value = playback
    }

    override fun retry() {
        calls += "retry"
        errorMessageFlow.value = null
    }

    override fun play() {
        playWhenReadyFlow.value = true
    }

    override fun pause() {
        playWhenReadyFlow.value = false
    }

    override fun seekTo(position: Duration) {
        progressFlow.value = position
        progressPercentFlow.value = (position / durationFlow.value).toFloat()
    }

    override val userSeeks = MutableSharedFlow<Duration>(extraBufferCapacity = 8)

    override fun seekByUser(position: Duration) {
        seeks += position
        seekTo(position)
        userSeeks.tryEmit(position)
    }

    override fun seekToPercent(percent: Float) = seekByUser(durationFlow.value * percent.toDouble())

    override fun skipTime(time: Duration) = seekTo((progressFlow.value + time).coerceAtLeast(ZERO))

    override fun skipForward() {
        calls += "forward"
        skipTime(10.seconds)
    }

    override fun skipBackward() {
        calls += "backward"
        skipTime(-10.seconds)
    }

    var isDisposed = false
        private set

    override fun dispose() {
        isDisposed = true
    }
}
