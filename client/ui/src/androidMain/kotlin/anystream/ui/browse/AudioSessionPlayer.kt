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
package anystream.ui.browse

import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import anystream.models.MetadataId
import anystream.models.api.AudiobookResponse
import anystream.models.api.MAX_AUDIOBOOK_SPEED
import anystream.models.api.MIN_AUDIOBOOK_SPEED
import anystream.models.api.MusicTrack
import anystream.presentation.audiobook.AUDIOBOOK_SKIP
import anystream.presentation.audiobook.authorNames
import anystream.presentation.music.RepeatMode
import anystream.ui.music.MusicPlayer
import anystream.ui.music.MusicPlayerState
import anystream.ui.video.findSeekPosition
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO

/** The position is only told again when it isn't where it would be by itself. */
private const val POSITION_TOLERANCE_MS = 2_000L

/**
 * The [music] player for those who control it from a list. It also exists while nothing plays, unlike the player and the
 * session behind the notification. A book is a single item, whatever files it has.
 *
 * @param onContinue plays what was heard last, once no player is there any more.
 */
@OptIn(UnstableApi::class)
internal class AudioSessionPlayer(
    private val music: MusicPlayer,
    scope: CoroutineScope,
    private val onContinue: () -> Unit,
    private val findCover: (MetadataId) -> Uri,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    /** The player of the app starts what it opens, but needs a moment to tell that it plays. */
    private var isStarting = false

    /** Whether a car or something like it shows the queue, also when it was only restored. */
    var isBrowsed = false
        set(value) {
            field = value
            invalidateState()
        }

    private var shownTracks = emptyList<MusicTrack>()
    private var shownItems = emptyList<MediaItemData>()

    init {
        music.state
            .onEach {
                if (it?.isPlaying == true) isStarting = false
                invalidateState()
            }.launchIn(scope)
        music.progress
            .onEach { if (abs(it.position.inWholeMilliseconds - contentPosition) > POSITION_TOLERANCE_MS) invalidateState() }
            .launchIn(scope)
    }

    /** Has to be called after something was opened, so that the request to play which follows doesn't pause it. */
    fun onOpened() {
        isStarting = music.state.value?.isPlaying == false
        invalidateState()
    }

    override fun getState(): State {
        val state = music.state.value
        val commands = Player.Commands
            .Builder()
            .apply { findAudioCommands(state).forEach(::add) }
            .build()
        val builder = State.Builder().setAvailableCommands(commands)
        if (state == null) return builder.build()
        val book = state.book
        val position = music.progress.value.position.inWholeMilliseconds
        val speed = book?.speed ?: 1f
        val error = state.errorMessage
            ?.takeUnless {
                state.isPlaying
            }?.let { PlaybackException(it, null, PlaybackException.ERROR_CODE_UNSPECIFIED) }
        val moves = state.isPlaying && !state.isLoading
        return builder
            .setPlaylist(if (book == null) findItems(state.queue.playOrder) else listOf(createItem(book)))
            .setCurrentMediaItemIndex(if (book == null) state.queue.position else 0)
            .setContentPositionMs(if (moves) PositionSupplier.getExtrapolating(position, speed) else PositionSupplier.getConstant(position))
            .setPlaybackState(
                when {
                    // Only then the system asks what it can show after a restart.
                    error != null || (state.isRestored && !isBrowsed) -> Player.STATE_IDLE

                    state.isLoading -> Player.STATE_BUFFERING

                    else -> Player.STATE_READY
                },
            ).setPlayerError(error)
            .setPlayWhenReady(state.isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setShuffleModeEnabled(state.queue.isShuffled)
            .setRepeatMode(state.queue.repeat.toPlayer())
            .build()
    }

    /** The same ones as long as the queue doesn't change, it can be long. */
    private fun findItems(tracks: List<MusicTrack>): List<MediaItemData> {
        if (tracks != shownTracks) {
            shownTracks = tracks
            shownItems = tracks.mapIndexed { index, track ->
                val metadata = createMetadata(track.title, track.artist, track.coverId)
                    .setAlbumTitle(track.album)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build()
                // A track can be there twice.
                createItem("$index/${track.mediaLinkId}", metadata, track.duration)
            }
        }
        return shownItems
    }

    private fun createItem(book: AudiobookResponse): MediaItemData {
        val metadata = createMetadata(book.book.title, book.book.authorNames, book.book.coverId)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
            .build()
        return createItem("book/${book.book.id}", metadata, book.book.duration)
    }

    private fun createMetadata(
        title: String,
        artist: String,
        coverId: MetadataId?,
    ) = MediaMetadata
        .Builder()
        .setTitle(title)
        .setArtist(artist)
        .setArtworkUri(coverId?.let(findCover))
        .setIsBrowsable(false)
        .setIsPlayable(true)

    private fun createItem(
        id: String,
        metadata: MediaMetadata,
        duration: Duration,
    ): MediaItemData =
        MediaItemData
            .Builder(id)
            .setMediaItem(
                MediaItem
                    .Builder()
                    .setMediaId(id)
                    .setMediaMetadata(metadata)
                    .build(),
            ).setDurationUs(if (duration > ZERO) duration.inWholeMicroseconds else C.TIME_UNSET)
            .setIsSeekable(true)
            .build()

    /** The service has opened it already. */
    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val isPlaying = music.state.value?.isPlaying == true
        when {
            playWhenReady == isPlaying || (playWhenReady && isStarting) -> Unit
            music.isOpen -> music.togglePlaying()
            playWhenReady -> onContinue()
        }
        isStarting = false
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> = handleSetPlayWhenReady(false)

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        val state = music.state.value ?: return Futures.immediateVoidFuture()
        val isBook = state.book != null
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            -> {
                if (isBook) music.previousChapter() else music.previous()
            }

            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            -> {
                if (isBook) music.nextChapter() else music.next()
            }

            Player.COMMAND_SEEK_BACK -> {
                music.skip(-AUDIOBOOK_SKIP)
            }

            Player.COMMAND_SEEK_FORWARD -> {
                music.skip(AUDIOBOOK_SKIP)
            }

            else -> {
                val isOther = !isBook && mediaItemIndex != C.INDEX_UNSET && mediaItemIndex != state.queue.position
                if (isOther) music.jumpTo(mediaItemIndex) else music.seekTo(findSeekPosition(positionMs))
            }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        music.setShuffled(shuffleModeEnabled)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        music.setRepeat(RepeatMode.entries.first { it.toPlayer() == repeatMode })
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        music.setSpeed(playbackParameters.speed.coerceIn(MIN_AUDIOBOOK_SPEED, MAX_AUDIOBOOK_SPEED))
        return Futures.immediateVoidFuture()
    }
}

private fun RepeatMode.toPlayer(): @Player.RepeatMode Int =
    when (this) {
        RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    }

private val OPEN_COMMANDS = setOf(
    Player.COMMAND_SET_MEDIA_ITEM,
    Player.COMMAND_PREPARE,
    Player.COMMAND_PLAY_PAUSE,
    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
    Player.COMMAND_GET_TIMELINE,
    Player.COMMAND_GET_METADATA,
)

private val PLAYING_COMMANDS = setOf(
    Player.COMMAND_STOP,
    Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS,
)

/** @param state null while nothing is there, then something can still be opened. */
internal fun findAudioCommands(state: MusicPlayerState?): Set<@Player.Command Int> =
    buildSet {
        addAll(OPEN_COMMANDS)
        if (state == null) return@buildSet
        addAll(PLAYING_COMMANDS)
        if (state.book == null) {
            add(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
            add(Player.COMMAND_SET_SHUFFLE_MODE)
            add(Player.COMMAND_SET_REPEAT_MODE)
            if (state.queue.next != null) add(Player.COMMAND_SEEK_TO_NEXT)
        } else {
            add(Player.COMMAND_SEEK_BACK)
            add(Player.COMMAND_SEEK_FORWARD)
            add(Player.COMMAND_SET_SPEED_AND_PITCH)
            if (state.book.chapters.isNotEmpty()) add(Player.COMMAND_SEEK_TO_NEXT)
        }
    }
