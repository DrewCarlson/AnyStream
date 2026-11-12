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

import anystream.client.AnyStreamClient
import anystream.models.PlaybackSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.media.MediaRef
import uk.co.caprica.vlcj.media.TrackType
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventListener
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit.SECONDS

// Same as MediaPlayerComponentDefaults.EMBEDDED_MEDIA_PLAYER_ARGS
private val PLAYER_ARGS = listOf(
    "--video-title=vlcj video output",
    "--no-snapshot-preview",
    "--quiet",
    "--intf=dummy",
)

class VlcjPlayerHandle(
    client: AnyStreamClient,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) : BasePlayerHandle(client, dispatcher) {
    private val mediaPlayerFactory = MediaPlayerFactory(PLAYER_ARGS)
    val mediaPlayer = mediaPlayerFactory
        .mediaPlayers()
        .newEmbeddedMediaPlayer()

    init {
        mediaPlayer.events().addMediaPlayerEventListener(VlcjEventHandler())
    }

    override fun play() {
        emitPlayWhenReady(true)
        mediaPlayer.controls().play()
    }

    override fun pause() {
        emitPlayWhenReady(false)
        mediaPlayer.controls().pause()
    }

    override fun seekTo(position: Duration) {
        mediaPlayer.controls().setTime(position.inWholeMilliseconds)
        emitProgress(position)
    }

    override fun skipTime(time: Duration) {
        mediaPlayer.controls().skipTime(time.inWholeMilliseconds)
        emitProgress(mediaPlayer.status().time().milliseconds)
    }

    override suspend fun capabilities() = vlcjCapabilities()

    override suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    ) {
        if (startPosition == ZERO) {
            check(mediaPlayer.media().prepare(source.url))
        } else {
            check(mediaPlayer.media().prepare(source.url, ":start-time=${startPosition.toDouble(SECONDS)}"))
        }
        if (playWhenReadyFlow.value) {
            mediaPlayer.controls().play()
        } else {
            emitState(PlayerHandle.State.READY)
        }
    }

    override fun stopMedia() {
        mediaPlayer.controls().stop()
    }

    override fun dispose() {
        super.dispose()
        // Runs after any player call that is still in progress.
        CoroutineScope(dispatcher).launch {
            mediaPlayer.release()
            mediaPlayerFactory.release()
        }
    }

    private inner class VlcjEventHandler : MediaPlayerEventListener {
        override fun playing(mediaPlayer: MediaPlayer?) {
            emitState(PlayerHandle.State.READY)
            emitPlayWhenReady(true)
        }

        override fun paused(mediaPlayer: MediaPlayer?) {
            emitState(PlayerHandle.State.READY)
            emitPlayWhenReady(false)
        }

        override fun buffering(
            mediaPlayer: MediaPlayer,
            newCache: Float,
        ) {
            if (newCache >= 100f) {
                emitState(PlayerHandle.State.READY)
            } else {
                emitState(PlayerHandle.State.BUFFERING)
            }
        }

        override fun finished(mediaPlayer: MediaPlayer?) {
            emitState(PlayerHandle.State.ENDED)
        }

        override fun timeChanged(
            mediaPlayer: MediaPlayer,
            newTime: Long,
        ) {
            // Zero is reported before the start position is applied.
            if (newTime > 0) emitProgress(newTime.milliseconds)
        }

        override fun lengthChanged(
            mediaPlayer: MediaPlayer?,
            newLength: Long,
        ) {
            if (newLength > 0) emitDuration(newLength.milliseconds)
        }

        override fun mediaChanged(
            mediaPlayer: MediaPlayer?,
            media: MediaRef?,
        ) {
        }

        override fun opening(mediaPlayer: MediaPlayer?) {
        }

        override fun stopped(mediaPlayer: MediaPlayer?) {
        }

        override fun forward(mediaPlayer: MediaPlayer?) {
        }

        override fun backward(mediaPlayer: MediaPlayer?) {
        }

        override fun positionChanged(
            mediaPlayer: MediaPlayer?,
            newPosition: Float,
        ) {
        }

        override fun seekableChanged(
            mediaPlayer: MediaPlayer?,
            newSeekable: Int,
        ) {
        }

        override fun pausableChanged(
            mediaPlayer: MediaPlayer?,
            newPausable: Int,
        ) {
        }

        override fun titleChanged(
            mediaPlayer: MediaPlayer?,
            newTitle: Int,
        ) {
        }

        override fun snapshotTaken(
            mediaPlayer: MediaPlayer?,
            filename: String?,
        ) {
        }

        override fun videoOutput(
            mediaPlayer: MediaPlayer?,
            newCount: Int,
        ) {
        }

        override fun scrambledChanged(
            mediaPlayer: MediaPlayer?,
            newScrambled: Int,
        ) {
        }

        override fun elementaryStreamAdded(
            mediaPlayer: MediaPlayer?,
            type: TrackType?,
            id: Int,
        ) {
        }

        override fun elementaryStreamDeleted(
            mediaPlayer: MediaPlayer?,
            type: TrackType?,
            id: Int,
        ) {
        }

        override fun elementaryStreamSelected(
            mediaPlayer: MediaPlayer?,
            type: TrackType?,
            id: Int,
        ) {
        }

        override fun corked(
            mediaPlayer: MediaPlayer?,
            corked: Boolean,
        ) {
        }

        override fun muted(
            mediaPlayer: MediaPlayer?,
            muted: Boolean,
        ) {
        }

        override fun volumeChanged(
            mediaPlayer: MediaPlayer?,
            volume: Float,
        ) {
        }

        override fun audioDeviceChanged(
            mediaPlayer: MediaPlayer?,
            audioDevice: String?,
        ) {
        }

        override fun chapterChanged(
            mediaPlayer: MediaPlayer?,
            newChapter: Int,
        ) {
        }

        override fun error(mediaPlayer: MediaPlayer?) {
            fail()
        }

        override fun mediaPlayerReady(mediaPlayer: MediaPlayer?) {
        }
    }
}
