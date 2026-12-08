/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.ui.music

import androidx.compose.runtime.Stable
import anystream.client.AnyStreamClient
import anystream.models.MediaLinkId
import anystream.models.api.MusicTrack
import anystream.presentation.music.MusicQueue
import anystream.presentation.music.RepeatMode
import anystream.presentation.music.findCrossfade
import anystream.ui.video.PlayerHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private const val ARTWORK_WIDTH = 600

/** Later, going back starts the current track again. */
private val RESTART_POSITION = 3.seconds

data class MusicPlayerState(
    val queue: MusicQueue,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

data class MusicProgress(
    val position: Duration = ZERO,
    val duration: Duration = ZERO,
)

/**
 * Plays music while the user browses, or leaves the app. It exists as long as the app,
 * and has to be used on the main thread.
 *
 * @param createPlayer makes a player for sound, which only exists while it is needed.
 */
@Stable
class MusicPlayer(
    private val client: AnyStreamClient,
    dispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val createPlayer: () -> PlayerHandle,
) {
    private val scope = CoroutineScope(dispatcher + SupervisorJob())

    private val _state = MutableStateFlow<MusicPlayerState?>(null)

    /** Null while there is no music. */
    val state: StateFlow<MusicPlayerState?> = _state.asStateFlow()

    private val _progress = MutableStateFlow(MusicProgress())
    val progress: StateFlow<MusicProgress> = _progress.asStateFlow()

    private var player: PlayerHandle? = null
    private var playerScope: CoroutineScope? = null

    /** What [player] was asked to play, it reports the previous track for a moment. */
    private var loadedId: MediaLinkId? = null

    /** What [player] continues with by itself. */
    private var preparedQueue: MusicQueue? = null

    init {
        // The next user of this device must not hear or see it.
        client.user.user
            .map { it?.id }
            .distinctUntilChanged()
            .drop(1)
            .onEach { stop() }
            .launchIn(scope)
        client.music.preferences
            .onEach {
                applyLoudness()
                prepareNext()
            }.launchIn(scope)
    }

    fun play(
        tracks: List<MusicTrack>,
        startIndex: Int = 0,
    ) = start(MusicQueue.of(tracks, startIndex).copy(repeat = repeat))

    fun shuffle(tracks: List<MusicTrack>) = start(MusicQueue.shuffled(tracks).copy(repeat = repeat))

    private val repeat: RepeatMode get() = _state.value?.queue?.repeat ?: RepeatMode.OFF

    private fun start(
        queue: MusicQueue,
        startAt: Duration = ZERO,
    ) {
        val player = player ?: createPlayer().also(::observe)
        val mediaLinkId = queue.current.mediaLinkId
        val isSame = mediaLinkId == loadedId && player.stateFlow.value != PlayerHandle.State.ERROR
        show(queue)
        if (isSame) {
            player.seekByUser(startAt)
            player.play()
        } else if (mediaLinkId == loadedId) {
            player.retry()
        } else {
            loadedId = mediaLinkId
            _progress.value = MusicProgress(startAt, queue.current.duration)
            player.loadMediaLink(mediaLinkId, startAt)
            applyLoudness()
            updatePreferences()
        }
        prepareNext()
    }

    /** They can have been changed on another device. */
    private fun updatePreferences() {
        scope.launch {
            try {
                client.music.getPreferences()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Older servers don't have any.
            }
        }
    }

    private fun applyLoudness() {
        val queue = _state.value?.queue ?: return
        player?.setLoudness(findLoudness(queue.current))
    }

    private fun findLoudness(track: MusicTrack): Float =
        client.music.preferences.value.loudness
            .volumeOf(track.loudness)

    /** Has to be called when something changes about the track after the current one. */
    private fun prepareNext() {
        val queue = _state.value?.queue ?: return
        // The same track starts again without loading it.
        preparedQueue = queue.following?.takeIf { it.current.mediaLinkId != loadedId }
        val next = preparedQueue?.let {
            PlayerHandle.Next(
                mediaLinkId = it.current.mediaLinkId,
                loudness = findLoudness(it.current),
                crossfade = queue.findCrossfade(it, client.music.preferences.value.crossfade),
            )
        }
        player?.prepareNext(next)
    }

    /** The player went on without being asked. */
    private fun onAdvanced(queue: MusicQueue) {
        loadedId = queue.current.mediaLinkId
        _progress.value = MusicProgress(duration = queue.current.duration)
        show(queue)
        prepareNext()
    }

    private fun show(queue: MusicQueue) {
        _state.update { it?.copy(queue = queue) ?: MusicPlayerState(queue, isLoading = true) }
        val track = queue.current
        player?.setNowPlaying(
            PlayerHandle.NowPlaying(
                title = track.title,
                subtitle = track.artist,
                artworkUrl = track.coverId?.let { client.images.buildImageUrl("poster", it, ARTWORK_WIDTH) },
                onPrevious = ::previous,
                onNext = if (queue.next == null) null else ::next,
            ),
        )
    }

    private fun observe(newPlayer: PlayerHandle) {
        val newScope = CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext.job))
        player = newPlayer
        playerScope = newScope
        combine(
            newPlayer.stateFlow,
            newPlayer.playWhenReadyFlow,
            newPlayer.errorMessageFlow,
        ) { state, playWhenReady, errorMessage ->
            _state.update {
                it?.copy(
                    isPlaying = playWhenReady && state != PlayerHandle.State.ENDED && state != PlayerHandle.State.ERROR,
                    isLoading = playWhenReady && state == PlayerHandle.State.BUFFERING,
                    errorMessage = errorMessage,
                )
            }
        }.launchIn(newScope)
        combine(newPlayer.mediaLinkIdFlow, newPlayer.progressFlow, newPlayer.durationFlow) { mediaLinkId, position, duration ->
            if (mediaLinkId == loadedId && duration > ZERO) _progress.value = MusicProgress(position, duration)
        }.launchIn(newScope)
        newPlayer.mediaLinkIdFlow
            .onEach { id -> preparedQueue?.takeIf { id != loadedId && it.current.mediaLinkId == id }?.let(::onAdvanced) }
            .launchIn(newScope)
        combine(newPlayer.stateFlow, newPlayer.mediaLinkIdFlow) { state, mediaLinkId ->
            state == PlayerHandle.State.ENDED && mediaLinkId == loadedId
        }.distinctUntilChanged()
            .filter { it }
            .onEach {
                _state.value
                    ?.queue
                    ?.following
                    ?.let(::start)
            }.launchIn(newScope)
    }

    fun togglePlaying() {
        val queue = _state.value?.queue ?: return
        val player = player ?: return start(queue, _progress.value.position)
        when (player.stateFlow.value) {
            PlayerHandle.State.ERROR -> player.retry()
            PlayerHandle.State.ENDED -> start(queue.restarted())
            else -> player.togglePlaying()
        }
    }

    fun next() {
        _state.value
            ?.queue
            ?.next
            ?.let(::start)
    }

    fun previous() {
        val queue = _state.value?.queue ?: return
        start(queue.previous?.takeIf { _progress.value.position < RESTART_POSITION } ?: queue)
    }

    fun seekTo(position: Duration) {
        _progress.update { it.copy(position = position) }
        player?.seekByUser(position)
    }

    fun setShuffled(isShuffled: Boolean) {
        _state.value?.queue?.let { show(it.withShuffle(isShuffled)) }
        prepareNext()
    }

    fun setRepeat(repeat: RepeatMode) {
        _state.value?.queue?.let { show(it.copy(repeat = repeat)) }
        prepareNext()
    }

    /** Another player needs the sound and the controls of the system. The user can continue here later. */
    fun release() {
        val oldPlayer = player ?: return
        playerScope?.cancel()
        player = null
        loadedId = null
        preparedQueue = null
        oldPlayer.dispose()
        _state.update { it?.copy(isPlaying = false, isLoading = false, errorMessage = null) }
    }

    fun stop() {
        release()
        _state.value = null
        _progress.value = MusicProgress()
    }
}
