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
package anystream.music

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import anystream.client.AnyStreamClient
import anystream.client.PlaybackAttempts
import anystream.client.api.PlaybackSessionException
import anystream.client.api.PlaybackSessionHandle
import anystream.libs.VideoJs
import anystream.libs.VjsOptions
import anystream.libs.VjsPlayer
import anystream.libs.toVjsSource
import anystream.models.AudioMode
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.api.AudiobookResponse
import anystream.models.api.MusicTrack
import anystream.playerMediaLinkId
import anystream.presentation.audiobook.AUDIOBOOK_SKIP
import anystream.presentation.audiobook.ChapterSleep
import anystream.presentation.audiobook.nextChapterStart
import anystream.presentation.audiobook.previousChapterStart
import anystream.presentation.audiobook.resumePosition
import anystream.presentation.audiobook.toQueue
import anystream.presentation.music.MusicQueue
import anystream.presentation.music.MusicQueueKeeper
import anystream.presentation.music.NEXT_TRACK_LEAD
import anystream.presentation.music.RepeatMode
import anystream.presentation.music.fade
import anystream.presentation.music.findCrossfade
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.screens.ERROR_DECODE
import anystream.screens.ERROR_NOT_SUPPORTED
import anystream.screens.StoredVolume
import anystream.screens.restoreVolume
import anystream.screens.setSpeed
import anystream.ui.music.visualizer.Timeline
import anystream.util.BrowserMediaSession
import anystream.util.BrowserTitle
import anystream.util.videoJsCapabilities
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.await
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.w3c.dom.HTMLAudioElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLVideoElement
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private const val PLAYBACK_FAILED = "Couldn't play this track"

/** Later, going back starts the current track again. */
private val RESTART_POSITION = 3.seconds

/** After this time the browser can play the file. */
private val CONFIRMATION_TIME = 2.seconds

/** About what browsers need until a prepared track is heard. */
private val START_DELAY = 30.milliseconds

/** Browsers report the position too rarely for less. */
private val START_TIMER_LEAD = 1.seconds

/** A part of the page that plays one track, two of them are needed to play tracks without a gap. */
private class Deck(
    val container: HTMLElement,
    val element: HTMLVideoElement,
    val player: VjsPlayer,
) {
    fun clearListeners() =
        element.run {
            onloadedmetadata = null
            oncanplay = null
            ondurationchange = null
            ontimeupdate = null
            onended = null
            onpause = null
            onplay = null
            onwaiting = null
            onplaying = null
        }

    fun dispose() {
        player.dispose()
        container.remove()
    }
}

/** What plays after the current track, on its own [deck]. */
private class NextTrack(
    var queue: MusicQueue,
    val deck: Deck,
    val crossfade: Duration,
) {
    val attempts = PlaybackAttempts()
    var session: PlaybackSessionHandle? = null
    var job: Job? = null

    /** The browser has enough to start it at any moment. */
    var isReady = false
    var isStarting = false
}

internal val LocalMusicPlayer = staticCompositionLocalOf<MusicPlayer> { error("No music player provided") }

/**
 * Plays music and audiobooks while the user browses. Nothing here is composed, because browsers don't do that
 * in the background, where the next track has to start too.
 */
@Stable
internal class MusicPlayer(
    private val client: AnyStreamClient,
    private val mediaSession: BrowserMediaSession = BrowserMediaSession(),
    private val scope: CoroutineScope = MainScope(),
) {
    private val keeper = MusicQueueKeeper(client.musicQueue)

    /** Null while there is no music. */
    var queue by mutableStateOf<MusicQueue?>(null)
        private set

    /** Then [queue] has its files, null for music. */
    var book by mutableStateOf<AudiobookResponse?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isLoading by mutableStateOf(false)
        private set

    /** Nothing was played yet, it is only what the user heard before the tab was closed. */
    var isRestored by mutableStateOf(false)
        private set

    /** In the current file. */
    private var position by mutableStateOf(ZERO)

    /** Zero until it is known. */
    private var duration by mutableStateOf(ZERO)

    /** In the current track or the whole book. */
    val shownPosition: Duration get() = partStart + position

    /** The active deck can advance several lines between browser timeupdate events. */
    internal fun lyricsPosition(): Duration {
        val reported = position
        val element = deck?.element ?: return reported
        if (sessionJob == null || element.readyState.toInt() == 0 || element.ended || element.seeking) return reported
        return element.currentTime.seconds
    }

    val shownDuration: Duration get() = book?.book?.duration ?: duration

    /** The last file of a book can be shorter than what the server knows. */
    private val endPosition: Duration get() = if (queue?.following == null) shownDuration - partStart else duration

    /** Only for books, it has to be chosen again for the next one. */
    val sleepTimer = SleepTimer(scope) { pause() }
    private val chapterSleep = ChapterSleep(sleepTimer)
    private var speedJob: Job? = null
    private var openJob: Job? = null

    var errorMessage by mutableStateOf<String?>(null)
        private set

    private var deck: Deck? = null
    internal val spectrum = MusicSpectrum()

    internal fun sample(timeline: Timeline) = spectrum.sample(timeline, deck?.element, next?.deck?.element)

    private val player: VjsPlayer? get() = deck?.player

    /** Until then [deck] still has the track before. */
    private var hasSource = false
    private val hasEnded: Boolean get() = hasSource && deck?.element?.ended == true

    /** Isn't heard, or fades out. */
    private var spareDeck: Deck? = null
    private var fadeJob: Job? = null
    private var next: NextTrack? = null
    private var nextTimer: Int? = null

    /** What couldn't be prepared, it is loaded once its turn has come. */
    private var failedNext: MusicQueue? = null

    /** Some browsers only let the user start a player. */
    private var canStartNext = true

    /** iPhones and iPads leave it to their buttons. */
    val canChangeVolume by lazy {
        val audio = document.createElement("audio").unsafeCast<HTMLAudioElement>()
        audio.volume = 0.5
        audio.volume == 0.5
    }

    /** Of music and videos. How loud the current track is also depends on its own loudness. */
    var volume by mutableStateOf(StoredVolume.load())
        private set

    private var session: PlaybackSessionHandle? = null
    private var sessionJob: Job? = null
    private var attempts = PlaybackAttempts()

    init {
        if (isLocked) {
            // Nothing of the user is known before they entered their PIN.
            scope.launch {
                client.user.startGate.first { !it.isLocked }
                if (queue == null) restore()
            }
        } else {
            restore()
        }
        // The next user of this device must not hear or see it.
        client.user.user
            .map { it?.id }
            .distinctUntilChanged()
            .drop(1)
            .onEach { stop() }
            .launchIn(scope)
        // Both can't be heard at the same time, the user can continue here later.
        playerMediaLinkId.onEach { if (it != null) release() }.launchIn(scope)
        client.music.preferences
            .onEach {
                dropNext()
                if (fadeJob == null) applyLoudness()
            }.launchIn(scope)
    }

    private val isLocked: Boolean get() = client.user.startGate().isLocked

    private fun restore() {
        val (restoredQueue, restoredPosition) = keeper.restore() ?: return
        queue = restoredQueue
        position = restoredPosition
        duration = restoredQueue.current.duration
        isRestored = true
    }

    private val repeat: RepeatMode get() = queue?.repeat ?: RepeatMode.OFF

    fun play(
        tracks: List<MusicTrack>,
        startIndex: Int = 0,
    ) = start(MusicQueue.of(tracks, startIndex).copy(repeat = repeat))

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
        val oldQueue = queue?.takeIf { book == null } ?: return play(tracks)
        val newQueue = extend(oldQueue)
        val isOver = hasEnded && oldQueue.following == null
        newQueue.next?.takeIf { isOver }?.let { return start(it) }
        change(newQueue)
    }

    /** @param index see [MusicQueue.position], like in the functions below. */
    fun jumpTo(index: Int) {
        queue?.startingAt(index)?.let { start(it) }
    }

    fun removeAt(index: Int) {
        queue?.let { change(it.without(index)) }
    }

    fun moveTo(
        from: Int,
        to: Int,
    ) {
        queue?.let { change(it.moved(from, to)) }
    }

    /** The current track goes on. */
    private fun change(newQueue: MusicQueue) {
        show(newQueue)
        prepareNext()
    }

    /** Of the current file in the book. */
    private val partStart: Duration
        get() {
            val mediaLinkId = queue?.current?.mediaLinkId
            return book
                ?.parts
                ?.firstOrNull { it.mediaLinkId == mediaLinkId }
                ?.start ?: ZERO
        }

    /** Loads the book first, because other devices can have changed the position. */
    fun continueBook(
        bookId: MetadataId,
        onFailure: () -> Unit,
    ) {
        if (book?.book?.id == bookId) {
            if (!isPlaying) togglePlaying()
            return
        }
        openJob?.cancel()
        openJob = scope.launch {
            val newBook = try {
                client.audiobooks.getBook(bookId).takeIf { it.parts.isNotEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (newBook == null) onFailure() else playBook(newBook)
        }
    }

    /** @param newPosition in the whole book. */
    fun playBook(
        newBook: AudiobookResponse,
        newPosition: Duration = newBook.resumePosition(),
    ) {
        if (newBook.parts.isEmpty()) return
        val index = newBook.partAt(newPosition)
        // It can have changed since the page was loaded.
        val current = book?.takeIf { it.book.id == newBook.book.id }
        chapterSleep.onSeek()
        start(
            newQueue = newBook.toQueue(index),
            startAt = newPosition - newBook.parts[index].start,
            newBook = if (current == null) newBook else newBook.copy(speed = current.speed),
        )
    }

    private fun start(
        newQueue: MusicQueue,
        startAt: Duration = ZERO,
        newBook: AudiobookResponse? = null,
    ) {
        if (isLocked) return
        openJob?.cancel()
        playerMediaLinkId.value = null
        val isSame = newQueue.current == queue?.current && sessionJob != null
        if (book?.book?.id != newBook?.book?.id) sleepTimer.choose(null)
        book = newBook
        position = startAt
        show(newQueue)
        if (isSame) {
            seekInTrack(startAt)
            resume()
            return
        }
        attempts = PlaybackAttempts()
        duration = newQueue.current.duration
        open(startAt, replaces = null)
        if (newBook == null) updatePreferences()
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

    private fun loudnessOf(track: MusicTrack): Float =
        client.music.preferences.value.loudness
            .volumeOf(track.loudness)

    private fun applyLoudness() {
        val track = queue?.current ?: return
        player?.restoreVolume(loudnessOf(track))
    }

    private fun open(
        startAt: Duration,
        replaces: String?,
    ) {
        endSession()
        val track = queue?.current ?: return
        val deck = deck ?: createDeck().also {
            deck = it
            addMediaButtons()
        }
        val element = deck.element
        val player = deck.player
        volume = StoredVolume.load()
        applyLoudness()
        position = startAt
        errorMessage = null
        isPlaying = true
        isLoading = true
        isRestored = false
        hasSource = false
        player.pause()
        element.setSpeed(speed)
        sessionJob = scope.launch {
            val newSession = openSession(track, attempts, replaces = replaces, startPosition = startAt)
            session = newSession
            launch {
                val failure = newSession.failure.filterNotNull().first()
                fail(failure.message)
            }
            try {
                val source = newSession.source.await()
                if (!attempts.begin(source, startAt)) return@launch fail(PLAYBACK_FAILED)
                element.onloadedmetadata = {
                    if (position > ZERO) element.currentTime = position.toDouble(SECONDS)
                    listen(element, newSession)
                    true
                }
                player.src(source.toVjsSource())
                hasSource = true
                if (isPlaying) player.play()
            } catch (_: PlaybackSessionException) {
                // Reported by the failure flow
            }
            awaitCancellation()
        }
    }

    private fun CoroutineScope.openSession(
        track: MusicTrack,
        attempts: PlaybackAttempts,
        replaces: String? = null,
        follows: String? = null,
        startPosition: Duration? = null,
    ): PlaybackSessionHandle =
        client.stream.playbackSession(
            scope = this,
            mediaLinkId = track.mediaLinkId,
            capabilities = ::videoJsCapabilities,
            replaces = replaces,
            failedMethod = attempts.failedMethod,
            quality = client.playbackPreferences.maxQuality,
            audioMode = AudioMode.NIGHT.takeIf { client.playbackPreferences.isNightModeOn },
            follows = follows,
            startPosition = startPosition,
        )

    /** Has to be called regularly, loads the next track shortly before the end of the current one. */
    private fun prepareNext() {
        // A book only goes on when the sleep timer allows it.
        val queue = queue?.takeIf { book == null } ?: return
        val following = queue.following
        next?.let {
            // What comes after the next track doesn't matter to it.
            if (following != null && following.current == it.queue.current && findCrossfade(queue, following) == it.crossfade) {
                it.queue = following
            } else {
                dropNext()
            }
        }
        if (next != null || following == null || following == failedNext || !canStartNext) return
        // A short track is still faded in, and the other player is needed for that.
        if (fadeJob != null) return
        // The same track starts again without loading it.
        if (following.current == queue.current || duration <= ZERO) return
        val crossfade = findCrossfade(queue, following)
        if (duration - position > NEXT_TRACK_LEAD + crossfade) return
        val token = session?.token ?: return
        endFade()
        val newNext = NextTrack(following, spareDeck ?: createDeck(), crossfade)
        spareDeck = null
        next = newNext
        newNext.job = scope.launch {
            val newSession = openSession(following.current, newNext.attempts, follows = token)
            newNext.session = newSession
            launch {
                val failure = newSession.failure.filterNotNull().first()
                if (next === newNext) failNext() else fail(failure.message)
            }
            try {
                val source = newSession.source.await()
                newNext.attempts.begin(source, ZERO)
                newNext.deck.element.oncanplay = {
                    newNext.isReady = true
                    true
                }
                newNext.deck.player.src(source.toVjsSource())
            } catch (_: PlaybackSessionException) {
                // Reported by the failure flow
            }
            awaitCancellation()
        }
    }

    private fun findCrossfade(
        queue: MusicQueue,
        following: MusicQueue,
    ): Duration {
        val chosenCrossfade = client.music.preferences.value.crossfade
            .takeIf { canChangeVolume } ?: ZERO
        return queue.findCrossfade(following, chosenCrossfade)
    }

    private fun failNext() {
        failedNext = next?.queue
        dropNext()
    }

    private fun dropNext() {
        nextTimer?.let { window.clearTimeout(it) }
        nextTimer = null
        val oldNext = next ?: return
        next = null
        oldNext.session?.close()
        oldNext.job?.cancel()
        oldNext.deck.clearListeners()
        oldNext.deck.player.pause()
        spareDeck = oldNext.deck
    }

    /** Start the next track at the right moment, once that is near. */
    private fun scheduleNext() {
        val next = next?.takeIf { it.isReady && !it.isStarting } ?: return
        val element = deck?.element ?: return
        if (!isPlaying || nextTimer != null) return
        val remaining = duration - element.currentTime.seconds
        val wait = remaining - maxOf(next.crossfade, START_DELAY)
        when {
            wait <= ZERO -> {
                startNext(next)
            }

            wait < START_TIMER_LEAD -> {
                nextTimer = window.setTimeout(
                    {
                        nextTimer = null
                        scheduleNext()
                    },
                    wait.inWholeMilliseconds.toInt() + 1,
                )
            }
        }
    }

    private fun startNext(newNext: NextTrack) {
        newNext.isStarting = true
        val loudness = loudnessOf(newNext.queue.current)
        newNext.deck.player.restoreVolume(if (newNext.crossfade > ZERO) 0f else loudness)
        // Plays at once, not after what else is waiting.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val hasStarted = try {
                newNext.deck.element
                    .play()
                    .await()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
            // It fails when it was dropped meanwhile, too.
            if (next !== newNext) return@launch
            if (hasStarted) {
                advanceTo(newNext)
            } else {
                canStartNext = false
                dropNext()
                if (hasEnded) start(newNext.queue)
            }
        }
    }

    /** It is heard already, together with the end of the current track. */
    private fun advanceTo(newNext: NextTrack) {
        val oldDeck = deck ?: return
        val oldLoudness = queue?.current?.let(::loudnessOf) ?: 1f
        val remaining = duration - oldDeck.element.currentTime.seconds
        val element = newNext.deck.element
        next = null
        endSession()
        deck = newNext.deck
        hasSource = true
        spareDeck = oldDeck
        session = newNext.session
        sessionJob = newNext.job
        attempts = newNext.attempts
        errorMessage = null
        isLoading = false
        isPlaying = true
        position = element.currentTime.seconds
        duration = element.duration.takeIf(Double::isFinite)?.seconds ?: newNext.queue.current.duration
        show(newNext.queue)
        newNext.session?.let { listen(element, it) }
        tellProgress()
        if (newNext.crossfade <= ZERO) return
        fadeJob = scope.launch {
            fade(minOf(newNext.crossfade, remaining)) { outgoing, incoming ->
                oldDeck.player.restoreVolume(oldLoudness * outgoing)
                newNext.deck.player.restoreVolume(loudnessOf(newNext.queue.current) * incoming)
            }
            endFade()
        }
    }

    /** Only the current track is heard from now on. */
    private fun endFade() {
        spareDeck?.player?.pause()
        val job = fadeJob ?: return
        fadeJob = null
        applyLoudness()
        job.cancel()
    }

    /** Only now the element reports what belongs to this track. */
    private fun listen(
        element: HTMLVideoElement,
        session: PlaybackSessionHandle,
    ) {
        element.ondurationchange = {
            element.duration.takeIf(Double::isFinite)?.let { duration = it.seconds }
            true
        }
        element.ontimeupdate = {
            val newPosition = element.currentTime.seconds
            // Some browsers stop a moment before the end.
            position = if (element.ended) endPosition else newPosition
            session.updatePosition(newPosition)
            keepQueue()
            book?.let { chapterSleep.update(it, shownPosition) }
            if (element.played.length > 0 && element.played.end(0) - element.played.start(0) >= CONFIRMATION_TIME.toDouble(SECONDS)) {
                attempts.confirm()
            }
            prepareNext()
            scheduleNext()
            tellProgress()
            true
        }
        element.onended = {
            // Also the end of the last chapter in this file.
            val isAsleep = book != null && sleepTimer.state.value?.time == SleepTime.END
            sleepTimer.onEnded()
            val following = queue?.following
            val prepared = next?.takeIf { it.isReady && it.queue == following }
            when {
                following == null || isAsleep -> {
                    isPlaying = false
                    tellProgress()
                }

                prepared == null -> {
                    start(following, newBook = book)
                }

                !prepared.isStarting -> {
                    startNext(prepared)
                }
            }
            true
        }
        // Also when the browser or the system does it.
        element.onpause = {
            if (!element.ended) isPlaying = false
            keepQueue()
            tellProgress()
            true
        }
        element.onplay = {
            spectrum.resume()
            isPlaying = true
            tellProgress()
            true
        }
        element.onwaiting = {
            isLoading = true
            true
        }
        element.onplaying = {
            isLoading = false
            true
        }
    }

    private fun createDeck(): Deck {
        // Outside of the page, where nothing removes it.
        val newContainer = document.createElement("div") as HTMLElement
        val audio = document.createElement("audio").unsafeCast<HTMLVideoElement>()
        newContainer.hidden = true
        newContainer.appendChild(audio)
        document.body?.appendChild(newContainer)
        val newPlayer = VideoJs.default(
            audio,
            VjsOptions {
                errorDisplay = false
                preload = "auto"
            },
        )
        val newDeck = Deck(newContainer, audio, newPlayer)
        newPlayer.on("error") {
            val code = newPlayer.error()?.code
            println("[music] error $code: ${newPlayer.error()?.message}")
            when (newDeck) {
                deck -> onPlayerError(isUnplayable = code == ERROR_DECODE || code == ERROR_NOT_SUPPORTED)
                next?.deck -> failNext()
            }
        }
        return newDeck
    }

    private fun addMediaButtons() {
        mediaSession.setHandler("play") { if (!isPlaying) togglePlaying() }
        mediaSession.setHandler("pause") { if (isPlaying) togglePlaying() }
        mediaSession.setHandler("stop") { stop() }
        mediaSession.setHandler("seekto") { details -> (details.seekTime as? Double)?.let { seekTo(it.seconds) } }
        queue?.let(::show)
    }

    /** Gives the server a moment to report why the stream ended, then tries another method. */
    private fun onPlayerError(isUnplayable: Boolean) {
        val failedSession = session ?: return
        scope.launch {
            val source = attempts.source?.takeIf { isUnplayable && attempts.hasNext }
            val isReachable = source != null && client.stream.isReachable(source)
            // Nothing is wrong on the server when it still delivers an original file.
            val isIntact = isReachable && source.method == PlaybackMethod.DIRECT
            val reason = if (isIntact) null else failedSession.awaitFailure()?.message
            if (session !== failedSession) return@launch
            val resumeAt = if (isReachable && reason == null) attempts.next(position) else null
            if (resumeAt == null) fail(reason ?: PLAYBACK_FAILED) else open(resumeAt, failedSession.token)
        }
    }

    private fun fail(message: String) {
        errorMessage = message
        isPlaying = false
        isLoading = false
        player?.pause()
        tellProgress()
        endSession()
    }

    private fun endSession() {
        dropNext()
        endFade()
        deck?.clearListeners()
        session?.close()
        session = null
        sessionJob?.cancel()
        sessionJob = null
    }

    private fun show(newQueue: MusicQueue) {
        queue = newQueue
        keepQueue()
        // Shown by the browser once something plays.
        if (deck == null) return
        val track = newQueue.current
        BrowserTitle.playing = "${track.title} · ${track.artist}"
        mediaSession.setMedia(
            title = track.title,
            subtitle = track.artist,
            artworkUrl = client.images.buildImageUrl("poster", track.coverId ?: track.albumId, 300),
        )
        if (book == null) {
            mediaSession.setHandler("previoustrack") { previous() }
            mediaSession.setHandler("nexttrack", if (newQueue.next == null) null else ({ _ -> next() }))
            mediaSession.setHandler("seekbackward", null)
            mediaSession.setHandler("seekforward", null)
        } else {
            listOf("previoustrack", "seekbackward").forEach { action -> mediaSession.setHandler(action) { skip(-AUDIOBOOK_SKIP) } }
            listOf("nexttrack", "seekforward").forEach { action -> mediaSession.setHandler(action) { skip(AUDIOBOOK_SKIP) } }
        }
    }

    private fun keepQueue() = keeper.update(queue.takeIf { book == null }, position, isPlaying)

    private fun tellProgress() = mediaSession.setProgress(shownPosition, shownDuration, speed, isPlaying)

    private val speed: Float get() = book?.speed ?: 1f

    fun togglePlaying() {
        val queue = queue ?: return
        when {
            sessionJob == null -> {
                playerMediaLinkId.value = null
                attempts = PlaybackAttempts()
                open(position, replaces = null)
                if (book == null) updatePreferences()
            }

            hasEnded -> {
                val book = book
                val following = queue.following
                when {
                    book == null -> start(queue.restarted())
                    following == null -> playBook(book, ZERO)
                    else -> start(following, newBook = book)
                }
            }

            isPlaying -> {
                pause()
            }

            else -> {
                resume()
            }
        }
    }

    /** What is still loading starts by itself. */
    private fun resume() {
        spectrum.resume()
        isPlaying = true
        if (hasSource) player?.play()
    }

    private fun pause() {
        isPlaying = false
        // It would be heard after the pause.
        if (next?.isStarting == true) dropNext()
        endFade()
        player?.pause()
    }

    fun next() {
        queue?.next?.let { start(it) }
    }

    fun previous() {
        val queue = queue ?: return
        start(queue.previous?.takeIf { position < RESTART_POSITION } ?: queue)
    }

    /** @param newPosition in the current track or the whole book. */
    fun seekTo(newPosition: Duration) {
        val book = book ?: return seekInTrack(newPosition)
        val target = newPosition.coerceIn(ZERO, book.book.duration)
        val index = book.partAt(target)
        val part = book.parts[index]
        chapterSleep.onSeek()
        if (part.mediaLinkId == queue?.current?.mediaLinkId) return seekInTrack(target - part.start)
        if (isPlaying) return playBook(book, target)
        // Opened once the user continues.
        endSession()
        show(book.toQueue(index))
        position = target - part.start
        duration = part.duration
    }

    /** Only for books, also into the next or previous file. */
    fun skip(time: Duration) = seekTo(shownPosition + time)

    fun nextChapter() {
        book?.nextChapterStart(shownPosition)?.let(::seekTo)
    }

    fun previousChapter() {
        book?.previousChapterStart(shownPosition)?.let(::seekTo)
    }

    /** Only for books, which keep it. */
    fun chooseSpeed(newSpeed: Float) {
        val newBook = book?.copy(speed = newSpeed) ?: return
        book = newBook
        deck?.element?.setSpeed(newSpeed)
        tellProgress()
        // One after the other, so that the server ends with the last one.
        val previousJob = speedJob
        speedJob = scope.launch {
            previousJob?.join()
            try {
                client.audiobooks.setSpeed(newBook.book.id, newSpeed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // It is still used until the player closes.
            }
        }
    }

    private fun seekInTrack(newPosition: Duration) {
        position = newPosition
        attempts.seekTo(newPosition)
        endFade()
        if (sessionJob != null) player?.currentTime(newPosition.toDouble(SECONDS))
    }

    fun setShuffled(isShuffled: Boolean) {
        queue?.let { change(it.withShuffle(isShuffled)) }
    }

    fun changeVolume(newVolume: StoredVolume) {
        volume = newVolume
        newVolume.save()
        // Fading reads it again with every step.
        if (fadeJob == null) applyLoudness()
    }

    fun setRepeat(repeat: RepeatMode) {
        queue?.let { change(it.copy(repeat = repeat)) }
    }

    /** The queue stays, so the user can continue later. */
    private fun release() {
        // A book that is still loading would take over again.
        openJob?.cancel()
        val oldDeck = deck ?: return
        endSession()
        oldDeck.dispose()
        spareDeck?.dispose()
        spectrum.close()
        deck = null
        spareDeck = null
        failedNext = null
        isPlaying = false
        isLoading = false
        if (mediaSession.clear()) BrowserTitle.playing = null
    }

    fun stop() {
        sleepTimer.choose(null)
        release()
        queue = null
        book = null
        position = ZERO
        errorMessage = null
        isRestored = false
        keepQueue()
    }
}
