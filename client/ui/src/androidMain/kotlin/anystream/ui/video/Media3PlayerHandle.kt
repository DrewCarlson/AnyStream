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

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import anystream.client.AnyStreamClient
import anystream.models.PlaybackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val TAG = "PlayerHandle"

@OptIn(UnstableApi::class)
class Media3PlayerHandle(
    context: Context,
    client: AnyStreamClient,
) : BasePlayerHandle(client, Dispatchers.Main) {
    val player = ExoPlayer.Builder(context).build()

    private var updateStateJob: Job? = null

    init {
        player.addListener(PlayerListener())
    }

    private inner class PlayerListener : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            updateStateJob?.cancel()
            if (state == Player.STATE_READY) {
                updateStateJob = scope.launch {
                    while (true) {
                        emitProgress(player.currentPosition.milliseconds)
                        emitBufferProgress(player.bufferedPosition.milliseconds)
                        delay(PLAYER_STATE_UPDATE_INTERVAL)
                    }
                }
            }
            val handleState = when (state) {
                Player.STATE_READY -> PlayerHandle.State.READY
                Player.STATE_BUFFERING -> PlayerHandle.State.BUFFERING
                Player.STATE_IDLE -> PlayerHandle.State.IDLE
                Player.STATE_ENDED -> PlayerHandle.State.ENDED
                else -> error("[Media3PlayerHandle] unhandled player state: $state")
            }
            emitState(handleState)
        }

        override fun onPlayWhenReadyChanged(
            playWhenReady: Boolean,
            reason: Int,
        ) {
            emitPlayWhenReady(playWhenReady)
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Playback failed: ${error.errorCodeName}", error)
            fail()
        }

        override fun onTracksChanged(tracks: Tracks) {
            tracks.groups.forEach { group ->
                repeat(group.length) { i ->
                    if (group.isTrackSelected(i)) {
                        val format = Format.toLogString(group.getTrackFormat(i))
                        Log.i(TAG, "Selected track: $format supported=${group.isTrackSupported(i)}")
                    }
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            Log.i(TAG, "Video size: ${videoSize.width}x${videoSize.height}")
        }

        override fun onRenderedFirstFrame() {
            Log.i(TAG, "Rendered first frame")
        }
    }

    override fun play() {
        emitPlayWhenReady(true)
        player.playWhenReady = true
    }

    override fun pause() {
        emitPlayWhenReady(false)
        player.playWhenReady = false
    }

    override fun skipTime(time: Duration) {
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        val target = (player.currentPosition + time.inWholeMilliseconds).coerceIn(0L, duration)
        seekTo(target.milliseconds)
    }

    override fun seekTo(position: Duration) {
        player.seekTo(position.inWholeMilliseconds)
        emitProgress(position)
    }

    override suspend fun capabilities() = media3Capabilities()

    override suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    ) {
        player.setMediaItem(MediaItem.fromUri(source.url), startPosition.inWholeMilliseconds)
        player.playWhenReady = playWhenReadyFlow.value
        player.prepare()
    }

    override fun stopMedia() {
        updateStateJob?.cancel()
        player.stop()
        player.clearMediaItems()
    }

    override fun dispose() {
        super.dispose()
        player.release()
    }
}
