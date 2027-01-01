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
import anystream.client.StartGate
import anystream.client.api.PlaybackFailure
import anystream.client.downloads.AudioDownloadItem
import anystream.client.downloads.Downloads
import anystream.models.Lyrics
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.AudiobookResponse
import anystream.models.api.MusicTrack
import anystream.presentation.audiobook.AUDIOBOOK_SKIP
import anystream.presentation.audiobook.ChapterSleep
import anystream.presentation.audiobook.chapterTitle
import anystream.presentation.audiobook.nextChapterStart
import anystream.presentation.audiobook.previousChapterStart
import anystream.presentation.audiobook.resumePosition
import anystream.presentation.audiobook.toQueue
import anystream.presentation.music.LyricsState
import anystream.presentation.music.MusicQueue
import anystream.presentation.music.MusicQueueKeeper
import anystream.presentation.music.RelatedTracks
import anystream.presentation.music.RepeatMode
import anystream.presentation.music.findCrossfade
import anystream.presentation.music.loadLyrics
import anystream.presentation.music.loadRelatedTracks
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.ui.music.visualizer.VisualPreferences
import anystream.ui.video.BasePlayerHandle
import anystream.ui.video.PlayerHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val ARTWORK_WIDTH = 600

/** Later, going back starts the current track again. */
private val RESTART_POSITION = 3.seconds

/** So many that can't be played one after the other are not the problem of a single file. */
private const val MAX_FAILED_TRACKS = 3

private val NOTICE_TIME = 5.seconds

/** The end of a chapter is closer than the next report of the position. */
private val CHAPTER_END_LEAD = 2.seconds

/** The user can still continue in the notification. A little shorter than Media3 keeps the app running for a paused player. */
private val CLOSED_PAUSE = 9.minutes

/** Without the app, nobody waits longer until something is heard. */
private val CLOSED_START = 1.minutes

/** To read what is on this device. */
private val READING_TIMEOUT = 2.seconds

/** To ask whether a book was heard on another device since. */
private val BOOK_TIMEOUT = 3.seconds

data class MusicPlayerState(
    val queue: MusicQueue,
    /** Then [queue] has its files, null for music. */
    val book: AudiobookResponse? = null,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    /** Tells for a moment what was skipped. */
    val notice: String? = null,
    /** Nothing was played yet, it is only what the user heard before the app was closed. */
    val isRestored: Boolean = false,
) {
    val message: String? get() = errorMessage ?: notice

    /** Tells before the app is closed that this goes on, null when it doesn't. */
    val closeHint: String?
        get() = when {
            !isPlaying -> null
            book == null -> "Your music will keep playing."
            else -> "Your audiobook will keep playing."
        }
}

/** Of the current track or the whole book. */
data class MusicProgress(
    val position: Duration = ZERO,
    val duration: Duration = ZERO,
)

/**
 * Plays music and audiobooks while the user browses, or leaves the app. It exists as long as the app,
 * and has to be used on the main thread.
 *
 * @param createPlayer makes a player for music or a book, which only exists while it is needed.
 */
@Stable
class MusicPlayer(
    private val client: AnyStreamClient,
    dispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val downloads: Downloads? = null,
    private val createPlayer: (isBook: Boolean) -> PlayerHandle,
) {
    internal val visuals by lazy { VisualPreferences(client.playbackPreferences) }
    internal val audioFeed get() = (player as? BasePlayerHandle)?.audioFeed

    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val keeper = MusicQueueKeeper(client.musicQueue)

    private val _state = MutableStateFlow<MusicPlayerState?>(null)

    /** Null while there is no music. */
    val state: StateFlow<MusicPlayerState?> = _state.asStateFlow()

    private val _progress = MutableStateFlow(MusicProgress())
    val progress: StateFlow<MusicProgress> = _progress.asStateFlow()

    private var player: PlayerHandle? = null
    private var playerScope: CoroutineScope? = null

    /** Only for books, it has to be chosen again for the next one. */
    val sleepTimer = SleepTimer(scope, ::sleep)
    private val chapterSleep = ChapterSleep(sleepTimer)
    private var speedJob: Job? = null
    private var openJob: Job? = null
    private var noticeJob: Job? = null
    private var chapterEndJob: Job? = null

    /** Runs while the app is closed and this still plays. */
    private var closedJob: Job? = null

    /** One after the other. */
    private var failedTracks = 0

    /** What the system shows, -1 without chapters. */
    private var shownChapter = -1

    /** What [player] was asked to play, it reports the previous track for a moment. */
    private var loadedId: MediaLinkId? = null

    /** What [player] continues with by itself. */
    private var preparedQueue: MusicQueue? = null

    init {
        if (isLocked) {
            // Nothing of the user is known before they entered their PIN.
            scope.launch {
                client.user.startGate.first { !it.isLocked }
                if (_state.value == null) restore()
            }
        } else {
            restore()
        }
        client.user.startGate
            .filter { it.isLocked }
            .onEach { release() }
            .launchIn(scope)
        combine(_state, _progress) { state, progress ->
            keeper.update(
                queue = state?.takeIf { it.book == null }?.queue,
                position = progress.position,
                isPlaying = state?.isPlaying == true,
                book = state?.book,
            )
        }.launchIn(scope)
        // The next user of this device must not hear or see it.
        client.user.user
            .map { it?.id }
            .distinctUntilChanged()
            .drop(1)
            .onEach {
                stop()
                keeper.clear()
            }.launchIn(scope)
        client.music.preferences
            .onEach {
                applyLoudness()
                prepareNext()
            }.launchIn(scope)
    }

    private val isLocked: Boolean get() = client.user.startGate().isLocked

    private fun restore() {
        val (queue, position) = keeper.restore() ?: return
        _state.value = MusicPlayerState(queue, isRestored = true)
        _progress.value = MusicProgress(position, queue.current.duration)
    }

    fun play(
        tracks: List<MusicTrack>,
        startIndex: Int = 0,
    ) = start(MusicQueue.of(tracks, startIndex).copy(repeat = repeat))

    /** The tracks that are on this device, or the book where the user is. */
    fun playDownload(item: AudioDownloadItem) {
        val book = item.download.book ?: return play(item.playableTracks)
        continueBook(book.book.id, onFailure = { playBook(book) })
    }

    fun shuffle(tracks: List<MusicTrack>) = start(MusicQueue.shuffled(tracks).copy(repeat = repeat))

    /** After the current track, or at once when no music is there. */
    fun playNext(tracks: List<MusicTrack>) = add(tracks) { it.playNext(tracks) }

    /** At the end of the queue, or at once when no music is there. */
    fun addToQueue(tracks: List<MusicTrack>) = add(tracks) { it.append(tracks) }

    private fun add(
        tracks: List<MusicTrack>,
        extend: (MusicQueue) -> MusicQueue,
    ) {
        if (tracks.isEmpty()) return
        val queue = _state.value?.takeIf { it.book == null }?.queue ?: return play(tracks)
        val newQueue = extend(queue)
        val isOver = player?.stateFlow?.value == PlayerHandle.State.ENDED && queue.following == null
        newQueue.next?.takeIf { isOver }?.let { return start(it) }
        change(newQueue)
    }

    /** @param index see [MusicQueue.position], like in the functions below. */
    fun jumpTo(index: Int) {
        _state.value
            ?.queue
            ?.startingAt(index)
            ?.let { start(it) }
    }

    fun removeAt(index: Int) {
        _state.value?.queue?.let { change(it.without(index)) }
    }

    fun moveTo(
        from: Int,
        to: Int,
    ) {
        _state.value?.queue?.let { change(it.moved(from, to)) }
    }

    /** The current track goes on. */
    private fun change(queue: MusicQueue) {
        show(queue)
        prepareNext()
    }

    private val repeat: RepeatMode get() = _state.value?.queue?.repeat ?: RepeatMode.OFF

    /** Loads the book first, because other devices can have changed the position. */
    fun continueBook(
        bookId: MetadataId,
        onFailure: () -> Unit,
    ) {
        if (_state.value
                ?.book
                ?.book
                ?.id == bookId
        ) {
            return resume()
        }
        openJob?.cancel()
        openJob = scope.launch {
            val book = findBook(bookId)
            if (book == null) onFailure() else playBook(book)
        }
    }

    private suspend fun findBook(bookId: MetadataId): AudiobookResponse? =
        try {
            (downloads?.openBook(bookId) ?: client.audiobooks.getBook(bookId)).takeIf { it.parts.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    /** @param position in the whole book. */
    fun playBook(
        book: AudiobookResponse,
        position: Duration = book.resumePosition(),
    ) {
        if (book.parts.isEmpty()) return
        val index = book.partAt(position)
        // It can have changed since the page was loaded.
        val current = _state.value?.book?.takeIf { it.book.id == book.book.id }
        chapterSleep.onSeek()
        start(book.toQueue(index), position - book.parts[index].start, if (current == null) book else book.copy(speed = current.speed))
    }

    private fun start(
        queue: MusicQueue,
        startAt: Duration = ZERO,
        book: AudiobookResponse? = null,
        isAfterFailure: Boolean = false,
    ) {
        if (isLocked) return
        openJob?.cancel()
        if (!isAfterFailure) {
            failedTracks = 0
            showNotice(null)
        }
        val shown = _state.value
        if (shown != null && shown.book?.book?.id != book?.book?.id) {
            sleepTimer.choose(null)
            // The system has other controls for books.
            if (shown.book == null || book == null) release()
        }
        _state.update { it?.copy(queue = queue, book = book, isRestored = false) ?: MusicPlayerState(queue, book, isLoading = true) }
        val player = player ?: createPlayer(book != null).also(::observe)
        val speed = book?.speed ?: 1f
        if (player.speedFlow.value != speed) player.setSpeed(speed)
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
            showProgress(startAt, queue.current.duration)
            player.loadMediaLink(mediaLinkId, startAt)
            applyLoudness()
            if (book == null) updatePreferences()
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
        val state = _state.value ?: return
        val queue = state.queue
        // The same track starts again without loading it. A book only goes on when the sleep timer allows it.
        preparedQueue = queue.following?.takeIf { state.book == null && it.current.mediaLinkId != loadedId }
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
        failedTracks = 0
        _progress.value = MusicProgress(duration = queue.current.duration)
        show(queue)
        prepareNext()
    }

    /** Read the active decoder between progress reports, never the previous track during handoff. */
    internal fun lyricsPosition(reported: Duration): Duration {
        val active = player ?: return reported
        return if (active.mediaLinkIdFlow.value == loadedId && active.isReady) active.position else reported
    }

    /** Null when the track isn't on this device. */
    suspend fun findStoredLyrics(mediaLinkId: MediaLinkId): Lyrics? = downloads?.findLyrics(mediaLinkId)

    suspend fun findLyrics(mediaLinkId: MediaLinkId): LyricsState = loadLyrics(client.music, mediaLinkId, ::findStoredLyrics)

    suspend fun findRelated(trackId: MetadataId): RelatedTracks = loadRelatedTracks(client.musicListens, trackId)

    private fun show(queue: MusicQueue) {
        _state.update { it?.copy(queue = queue) }
        val book = _state.value?.book
        val isBook = book != null
        val track = queue.current
        shownChapter = book?.chapterAt(_progress.value.position) ?: -1
        player?.setNowPlaying(
            PlayerHandle.NowPlaying(
                title = if (book != null && shownChapter >= 0) book.chapterTitle(shownChapter) else track.title,
                subtitle = track.artist,
                artworkUrl = track.coverId?.let {
                    downloads?.findArtworkUrl("poster", it) ?: client.images.buildImageUrl("poster", it, ARTWORK_WIDTH)
                },
                album = if (isBook) track.title.takeIf { shownChapter >= 0 } else track.album.ifBlank { null },
                queueIndex = queue.position.takeUnless { isBook },
                queueSize = queue.tracks.size.takeUnless { isBook },
                onPrevious = if (isBook) ({ skip(-AUDIOBOOK_SKIP) }) else ::previous,
                onNext = when {
                    isBook -> ({ skip(AUDIOBOOK_SKIP) })
                    queue.next == null -> null
                    else -> ::next
                },
                // The next file follows when the sleep timer has stopped at the end of one.
                onPlayAtEnd = if (isBook) ::togglePlaying else null,
                onSpeed = if (isBook) ::setSpeed else null,
            ),
        )
    }

    private fun showProgress(
        position: Duration,
        duration: Duration,
    ) {
        val state = _state.value
        val book = state?.book
        if (book == null) {
            _progress.value = MusicProgress(position, duration)
            return
        }
        val part = book.parts.first { it.mediaLinkId == state.queue.current.mediaLinkId }
        val positionInBook = part.start + position
        _progress.value = MusicProgress(positionInBook, book.book.duration)
        chapterSleep.update(book, positionInBook)
        if (book.chapterAt(positionInBook) != shownChapter) show(state.queue)
        awaitChapterEnd(book, positionInBook)
    }

    /** The position isn't reported often enough to pause exactly there. */
    private fun awaitChapterEnd(
        book: AudiobookResponse,
        position: Duration,
    ) {
        chapterEndJob?.cancel()
        val player = player?.takeIf { it.playWhenReadyFlow.value && it.stateFlow.value == PlayerHandle.State.READY } ?: return
        val end = chapterSleep.findEnd(book, position) ?: return
        val timeLeft = (end - position) / player.speedFlow.value.toDouble()
        if (timeLeft > CHAPTER_END_LEAD) return
        chapterEndJob = scope.launch {
            delay(timeLeft)
            if (player.stateFlow.value == PlayerHandle.State.READY) chapterSleep.update(book, end)
        }
    }

    private fun showNotice(text: String?) {
        noticeJob?.cancel()
        _state.update { if (it?.notice == text) it else it?.copy(notice = text) }
        if (text == null) return
        noticeJob = scope.launch {
            delay(NOTICE_TIME)
            showNotice(null)
        }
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
        combine(
            newPlayer.mediaLinkIdFlow,
            newPlayer.progressFlow,
            newPlayer.durationFlow,
            // Nothing is timed while it is paused.
            newPlayer.playWhenReadyFlow,
        ) { mediaLinkId, position, duration, _ ->
            if (mediaLinkId == loadedId && duration > ZERO) showProgress(position, duration)
        }.launchIn(newScope)
        newPlayer.mediaLinkIdFlow
            .onEach { id -> preparedQueue?.takeIf { id != loadedId && it.current.mediaLinkId == id }?.let(::onAdvanced) }
            .launchIn(newScope)
        combine(newPlayer.stateFlow, newPlayer.mediaLinkIdFlow) { state, mediaLinkId ->
            state == PlayerHandle.State.ENDED && mediaLinkId == loadedId
        }.distinctUntilChanged()
            .filter { it }
            .onEach { onEnded() }
            .launchIn(newScope)
        combine(newPlayer.stateFlow, newPlayer.mediaLinkIdFlow) { state, mediaLinkId ->
            mediaLinkId.takeIf { state == PlayerHandle.State.ERROR }
        }.distinctUntilChanged()
            // The state can still be the one of the track before.
            .filter { it != null && it == loadedId && newPlayer.stateFlow.value == PlayerHandle.State.ERROR }
            .onEach { onFailed(newPlayer.failure) }
            .launchIn(newScope)
    }

    /** The player has tried it again already. */
    private fun onFailed(failure: PlaybackFailure) {
        val state = _state.value ?: return
        failedTracks++
        val next = findNextAfter(failure, state)
        if (next == null) {
            // Nobody sees what is wrong then.
            if (isAppClosed) release()
            return
        }
        showNotice("Couldn't play ${state.queue.current.title}")
        start(next, isAfterFailure = true)
    }

    /** A book stops, as a part of it would be missing. */
    private fun findNextAfter(
        failure: PlaybackFailure,
        state: MusicPlayerState,
    ): MusicQueue? {
        if (state.book != null || state.queue.repeat == RepeatMode.ONE) return null
        if (failure != PlaybackFailure.MEDIA || failedTracks >= MAX_FAILED_TRACKS) return null
        return state.queue.next?.takeIf { it.current.mediaLinkId != loadedId && player?.playWhenReadyFlow?.value == true }
    }

    private fun onEnded() {
        val state = _state.value ?: return
        // Also the end of its last chapter.
        val isAsleep = state.book != null && sleepTimer.state.value?.time == SleepTime.END
        sleepTimer.onEnded()
        val following = state.queue.following
        when {
            following == null -> if (isAppClosed) releaseAtEnd(state)
            !isAsleep -> start(following, book = state.book)
        }
    }

    private fun sleep() {
        player?.pause()
        if (isAppClosed) release()
    }

    private suspend fun endUnlessHeard(starting: PlayerHandle) {
        val state = withTimeoutOrNull(CLOSED_START) { starting.stateFlow.first { it == PlayerHandle.State.READY } }
        if (state == null && starting === player) release()
    }

    private val isAppClosed: Boolean get() = closedJob?.isActive == true

    /**
     * Has to be called when the user closes the app, not when they only leave it. What plays goes on until it ends or is
     * paused for a while, anything else ends at once.
     */
    fun onAppClosed() {
        closedJob?.cancel()
        // Nobody expects it to start then.
        openJob?.cancel()
        if (_state.value?.isPlaying != true) return release()
        watchWhileClosed()
    }

    /** @param starting ends when nothing is heard from it for a while. */
    private fun watchWhileClosed(starting: PlayerHandle? = null) {
        closedJob?.cancel()
        closedJob = scope.launch {
            starting?.let { launch { endUnlessHeard(it) } }
            state.map { it?.isPlaying == true }.distinctUntilChanged().collectLatest { isPlaying ->
                if (isPlaying) return@collectLatest
                delay(CLOSED_PAUSE)
                release()
            }
        }
    }

    /** Has to be called whenever the user sees the app again. */
    fun onAppOpened() {
        closedJob?.cancel()
    }

    /** The user starts from the beginning later, as with a player that is still there. */
    private fun releaseAtEnd(state: MusicPlayerState) {
        release()
        val queue = state.book?.toQueue(0) ?: state.queue.restarted()
        _state.update { it?.copy(queue = queue) }
        _progress.value = MusicProgress(duration = state.book?.book?.duration ?: queue.current.duration)
    }

    /** Whether there is a player, which can also be paused. */
    val isOpen: Boolean get() = player != null

    /**
     * What [continueLast] plays, also when it was heard before the app ended. Null when there is nothing, and until the user has
     * entered the PIN that is asked at the start.
     */
    fun findLast(): Pair<MusicPlayerState, MusicProgress>? {
        if (isLocked) return null
        _state.value?.let { return it to _progress.value }
        val (last, position) = keeper.findLast() ?: return null
        val duration = last.book?.book?.duration ?: last.queue.current.duration
        return MusicPlayerState(last.queue, last.book, isRestored = true) to MusicProgress(position, duration)
    }

    /** Whether [continueLast] is worth a try. Only the server can tell whether there is a PIN when this device doesn't know it. */
    val canContinue: Boolean
        get() = isOpen || findLast() != null || (client.user.startGate() == StartGate.UNKNOWN && keeper.findLast() != null)

    /**
     * Plays what was heard last from where the user stopped, for the controls of the system.
     *
     * @param isAppClosed then it also ends by itself, like after [onAppClosed].
     * @return once there is a player, false when there is nothing to play.
     */
    suspend fun continueLast(isAppClosed: () -> Boolean): Boolean {
        client.household.findGate()
        val (last, progress) = findLast() ?: return false
        if (isOpen) {
            resume()
            return true
        }
        openJob?.cancel()
        val job = scope.launch {
            withTimeoutOrNull(READING_TIMEOUT) {
                client.core.serverUrlFlow.first { it != null }
                downloads?.items?.first { it != null }
            }
            if (last.book == null) {
                start(last.queue, progress.position)
            } else {
                val book = withTimeoutOrNull(BOOK_TIMEOUT) { findBook(last.book.book.id) }
                if (book == null) playBook(last.book, progress.position) else playBook(book)
            }
            if (isAppClosed()) watchWhileClosed(starting = player)
        }
        openJob = job
        job.join()
        return isOpen
    }

    private fun resume() {
        if (_state.value?.isPlaying == false) togglePlaying()
    }

    fun togglePlaying() {
        val state = _state.value ?: return
        if (state.book != null) return toggleBook(state.book)
        val queue = state.queue
        val player = player ?: return start(queue, _progress.value.position)
        when (player.stateFlow.value) {
            PlayerHandle.State.ERROR -> player.retry()
            PlayerHandle.State.ENDED -> start(queue.restarted())
            else -> player.togglePlaying()
        }
    }

    private fun toggleBook(book: AudiobookResponse) {
        val player = player ?: return playBook(book, _progress.value.position)
        when (player.stateFlow.value) {
            PlayerHandle.State.ERROR -> {
                player.retry()
            }

            PlayerHandle.State.ENDED -> {
                val following = _state.value?.queue?.following
                if (following == null) playBook(book, ZERO) else start(following, book = book)
            }

            else -> {
                player.togglePlaying()
            }
        }
    }

    fun next() {
        _state.value
            ?.queue
            ?.next
            ?.let { start(it) }
    }

    fun previous() {
        val queue = _state.value?.queue ?: return
        start(queue.previous?.takeIf { _progress.value.position < RESTART_POSITION } ?: queue)
    }

    /** @param position in the current track or the whole book. */
    fun seekTo(position: Duration) {
        val state = _state.value
        if (state?.book != null) return seekInBook(state, state.book, position)
        _progress.update { it.copy(position = position) }
        player?.seekByUser(position)
    }

    private fun seekInBook(
        state: MusicPlayerState,
        book: AudiobookResponse,
        position: Duration,
    ) {
        val target = position.coerceIn(ZERO, book.book.duration)
        val part = book.parts[book.partAt(target)]
        chapterSleep.onSeek()
        _progress.update { it.copy(position = target) }
        val player = player
        when {
            // Continues there later.
            player == null -> {}

            part.mediaLinkId == state.queue.current.mediaLinkId -> {
                player.seekByUser(target - part.start)
            }

            state.isPlaying -> {
                playBook(book, target)
            }

            // Players start what they load, so it is loaded once the user continues.
            else -> {
                release()
                _state.update { it?.copy(queue = book.toQueue(book.parts.indexOf(part))) }
            }
        }
    }

    /** Only for books, also into the next or previous file. */
    fun skip(time: Duration) = seekTo(_progress.value.position + time)

    fun nextChapter() {
        _state.value
            ?.book
            ?.nextChapterStart(_progress.value.position)
            ?.let(::seekTo)
    }

    fun previousChapter() {
        _state.value
            ?.book
            ?.previousChapterStart(_progress.value.position)
            ?.let(::seekTo)
    }

    /** Only for books, which keep it. */
    fun setSpeed(speed: Float) {
        val book = _state.value?.book ?: return
        _state.update { it?.copy(book = book.copy(speed = speed)) }
        player?.setSpeed(speed)
        // One after the other, so that the server ends with the last one.
        val previousJob = speedJob
        speedJob = scope.launch {
            previousJob?.join()
            try {
                client.audiobooks.setSpeed(book.book.id, speed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // It is still used until the player closes.
            }
        }
    }

    fun setShuffled(isShuffled: Boolean) {
        _state.value?.queue?.let { change(it.withShuffle(isShuffled)) }
    }

    fun setRepeat(repeat: RepeatMode) {
        _state.value?.queue?.let { change(it.copy(repeat = repeat)) }
    }

    /** Another player needs the sound and the controls of the system. The user can continue here later. */
    fun release() {
        val oldPlayer = player ?: return
        playerScope?.cancel()
        chapterEndJob?.cancel()
        player = null
        loadedId = null
        preparedQueue = null
        oldPlayer.dispose()
        _state.update { it?.copy(isPlaying = false, isLoading = false, errorMessage = null, notice = null) }
    }

    fun stop() {
        openJob?.cancel()
        sleepTimer.choose(null)
        release()
        keeper.close()
        _state.value = null
        _progress.value = MusicProgress()
    }
}
