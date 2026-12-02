/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.client.together.ConnectedPlayer
import anystream.client.together.PlayerReading
import anystream.models.MediaLinkId
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration

/** Lets other devices of the user and the group they watch with do what the screen of the player can do. */
internal fun PlayerViewModel.asConnectedPlayer(): ConnectedPlayer =
    object : ConnectedPlayer {
        override val mediaLinkId: MediaLinkId? get() = playerHandle.mediaLinkIdFlow.value
        override val title: String? get() = media.item?.contentTitle
        override val subtitle: String?
            get() = media.item
                ?.subtitles
                ?.joinToString(" · ")
                ?.ifEmpty { null }
        override val tracks: PlayerTracks.State get() = playerHandle.tracksFlow.value
        override val volume: Float? get() = playerHandle.volume
        override val speed: Float get() = playerHandle.speedFlow.value
        override val sessionToken: String? get() = playerHandle.sessionToken
        override val playingChanges: Flow<Boolean> get() = playerHandle.playWhenReadyFlow
        override val userSeeks: Flow<Duration> get() = playerHandle.userSeeks

        override fun read() =
            PlayerReading(
                position = playerHandle.position,
                duration = playerHandle.durationFlow.value,
                isPlaying = playerHandle.playWhenReadyFlow.value,
                isReady = playerHandle.isReady,
                hasEnded = playerHandle.stateFlow.value == PlayerHandle.State.ENDED,
            )

        override fun play() = playerHandle.play()

        override fun pause() = playerHandle.pause()

        override fun stop() = onClose()

        override fun seekTo(position: Duration) = playerHandle.seekExactlyTo(position)

        override fun seekByUser(position: Duration) = playerHandle.seekByUser(position)

        override fun setSpeed(speed: Float) = playerHandle.setSpeed(speed)

        override fun adjustSpeed(factor: Float) = playerHandle.adjustSpeed(factor)

        override fun selectAudio(index: Int) = playerHandle.selectAudioTrack(index)

        override fun selectSubtitles(id: String?) = playerHandle.selectSubtitleTrack(id)

        override fun setVolume(volume: Float) = playerHandle.changeVolume(volume)
    }
