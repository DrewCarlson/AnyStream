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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import anystream.client.PlayerTracks
import anystream.client.together.ConnectedPlayer
import anystream.client.together.PlayerReading
import anystream.libs.VjsPlayer
import anystream.models.MediaItem
import anystream.models.MediaLinkId
import kotlinx.coroutines.flow.MutableSharedFlow
import org.w3c.dom.HTMLVideoElement
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

/** `HTMLMediaElement.HAVE_FUTURE_DATA`. */
private const val HAVE_FUTURE_DATA: Short = 3

/** The player of one attempt to play something. */
internal class AttachedPlayer(
    val mediaLinkId: MediaLinkId,
    val mediaItem: MediaItem?,
    val player: VjsPlayer?,
    val element: HTMLVideoElement?,
    /** Whether it is at its start position and nothing has failed. */
    val isOpen: Boolean,
    val duration: Duration,
    val tracks: PlayerTracks.State,
    val sessionToken: String?,
    val speed: Float,
    val onSeek: (Duration) -> Unit,
    val onUserSeek: (Duration) -> Unit,
    val onSpeedChange: (Float) -> Unit,
    val onSelectAudio: (index: Int) -> Unit,
    val onSelectSubtitles: (id: String?) -> Unit,
)

/** Stays the same while every attempt and episode has another [attached] player. */
internal class WebConnectedPlayer(
    private val onStop: () -> Unit,
) : ConnectedPlayer {
    var attached: AttachedPlayer? = null

    override val playingChanges = MutableSharedFlow<Boolean>(extraBufferCapacity = 8)
    override val userSeeks = MutableSharedFlow<Duration>(extraBufferCapacity = 8)

    override val mediaLinkId: MediaLinkId? get() = attached?.mediaLinkId
    override val title: String? get() = attached?.mediaItem?.contentTitle
    override val subtitle: String?
        get() = attached
            ?.mediaItem
            ?.run { listOfNotNull(subtitle1, subtitle2) }
            ?.joinToString(" · ")
            ?.ifEmpty { null }
    override val tracks: PlayerTracks.State get() = attached?.tracks ?: PlayerTracks.State()
    override val volume: Float? get() = attached?.player?.run { if (muted()) 0f else volume() }
    override val speed: Float get() = attached?.speed ?: 1f
    override val sessionToken: String? get() = attached?.sessionToken

    override fun read(): PlayerReading {
        val attached = attached
        val element = attached?.element ?: return PlayerReading(ZERO, ZERO, isPlaying = false, isReady = false)
        val isReady = element.readyState >= HAVE_FUTURE_DATA || element.ended
        return PlayerReading(
            position = element.currentTime.seconds,
            duration = attached.duration,
            isPlaying = !element.paused,
            isReady = attached.isOpen && isReady && !element.seeking,
            hasEnded = element.ended,
        )
    }

    override fun play() {
        attached?.player?.play()
    }

    override fun pause() {
        attached?.player?.pause()
    }

    override fun stop() = onStop()

    override fun seekTo(position: Duration) {
        attached?.onSeek(position)
    }

    override fun seekByUser(position: Duration) {
        attached?.onUserSeek(position)
    }

    override fun setSpeed(speed: Float) {
        attached?.onSpeedChange(speed)
    }

    override fun adjustSpeed(factor: Float) {
        attached?.element?.playbackRate = speed.toDouble() * factor
    }

    override fun selectAudio(index: Int) {
        attached?.onSelectAudio(index)
    }

    override fun selectSubtitles(id: String?) {
        attached?.onSelectSubtitles(id)
    }

    override fun setVolume(volume: Float) {
        attached?.player?.run {
            muted(false)
            volume(volume)
        }
    }
}

@Composable
internal fun WebConnectedPlayer.Attach(player: AttachedPlayer) {
    SideEffect { attached = player }
    DisposableEffect(Unit) { onDispose { attached = null } }
}
