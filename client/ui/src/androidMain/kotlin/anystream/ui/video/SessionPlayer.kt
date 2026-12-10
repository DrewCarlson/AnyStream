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
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds

/** The player that headphones, picture-in-picture and other system controls see. */
@OptIn(UnstableApi::class)
internal class SessionPlayer(
    private val handle: Media3PlayerHandle,
) : ForwardingSimpleBasePlayer(handle.player) {
    var nowPlaying: PlayerHandle.NowPlaying? = null
        set(value) {
            field = value
            invalidateState()
        }

    /** Nothing can be controlled while it is false. */
    var isEnabled = false
        set(value) {
            field = value
            invalidateState()
        }

    /** Null while [handle] can play by itself. */
    private val onPlayAtEnd: (() -> Unit)?
        get() = nowPlaying?.onPlayAtEnd.takeIf { handle.stateFlow.value == PlayerHandle.State.ENDED }

    /** Has to be called when the state of [handle] changes, only changes of its player are noticed. */
    fun update() = invalidateState()

    override fun getState(): State {
        val state = super.getState().let { if (isLoadingFirstMedia()) it.withPlaceholder() else it }
        val allowed = findSessionCommands(isEnabled, nowPlaying)
        val commands = Player.Commands
            .Builder()
            .apply { allowed.filter { state.availableCommands.contains(it) || it in EPISODE_COMMANDS }.forEach(::add) }
            .build()
        return state.buildUpon().setAvailableCommands(commands).build()
    }

    private fun isLoadingFirstMedia() = handle.stateFlow.value == PlayerHandle.State.BUFFERING && handle.player.mediaItemCount == 0

    /** The service can only move to the foreground with something to play, and only while the app is visible. */
    private fun State.withPlaceholder(): State {
        val item = MediaItem.Builder().setMediaMetadata(handle.metadata).build()
        return buildUpon()
            .setPlaylist(
                listOf(
                    MediaItemData
                        .Builder("loading")
                        .setMediaItem(item)
                        .setIsPlaceholder(true)
                        .build(),
                ),
            ).setPlaybackState(Player.STATE_BUFFERING)
            .setPlayWhenReady(handle.playWhenReadyFlow.value, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            // Of the previous attempt
            .setPlayerError(null)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val onPlayAtEnd = onPlayAtEnd
        when {
            !playWhenReady -> handle.pause()
            onPlayAtEnd != null -> onPlayAtEnd()
            else -> handle.play()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        when {
            seekCommand == Player.COMMAND_SEEK_TO_PREVIOUS -> nowPlaying?.onPrevious?.invoke()

            seekCommand == Player.COMMAND_SEEK_TO_NEXT -> nowPlaying?.onNext?.invoke()

            // The target can be in another file.
            handle.isBook && seekCommand == Player.COMMAND_SEEK_BACK -> nowPlaying?.onPrevious?.invoke()

            handle.isBook && seekCommand == Player.COMMAND_SEEK_FORWARD -> nowPlaying?.onNext?.invoke()

            // The session does this before it plays media that has ended, which would start the same file again.
            seekCommand == Player.COMMAND_SEEK_TO_DEFAULT_POSITION && onPlayAtEnd != null -> Unit

            else -> handle.seekByUser(findSeekPosition(positionMs))
        }
        return Futures.immediateVoidFuture()
    }
}

/** The media of the player never changes for them. */
private val EPISODE_COMMANDS = setOf(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT)

private val READ_COMMANDS = setOf(
    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
    Player.COMMAND_GET_TIMELINE,
    Player.COMMAND_GET_METADATA,
)

private val CONTROL_COMMANDS = setOf(
    Player.COMMAND_PLAY_PAUSE,
    Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
    Player.COMMAND_SEEK_BACK,
    Player.COMMAND_SEEK_FORWARD,
)

/** Other apps can use the session too, so it can't open or change media. */
internal fun findSessionCommands(
    isEnabled: Boolean,
    nowPlaying: PlayerHandle.NowPlaying?,
): Set<@Player.Command Int> =
    buildSet {
        addAll(READ_COMMANDS)
        if (!isEnabled) return@buildSet
        addAll(CONTROL_COMMANDS)
        if (nowPlaying?.onPrevious != null) add(Player.COMMAND_SEEK_TO_PREVIOUS)
        if (nowPlaying?.onNext != null) add(Player.COMMAND_SEEK_TO_NEXT)
    }

/** The start has no position. */
internal fun findSeekPosition(positionMs: Long): Duration = if (positionMs == C.TIME_UNSET) ZERO else positionMs.milliseconds
