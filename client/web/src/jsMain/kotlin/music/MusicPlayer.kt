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
import anystream.models.PlaybackMethod
import anystream.models.api.MusicTrack
import anystream.playerMediaLinkId
import anystream.presentation.music.MusicQueue
import anystream.presentation.music.NEXT_TRACK_LEAD
import anystream.presentation.music.RepeatMode
import anystream.presentation.music.fade
import anystream.presentation.music.findCrossfade
import anystream.screens.ERROR_DECODE
import anystream.screens.ERROR_NOT_SUPPORTED
import anystream.screens.restoreVolume
import anystream.util.BrowserMediaSession
import anystream.util.videoJsCapabilities
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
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

private const val PLAYBACK_FAILED = "This track could not be played"

private const val APP_TITLE = "AnyStream"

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
    val queue: MusicQueue,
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
 * Plays music while the user browses. Nothing here is composed, because browsers don't do that
 * in the background, where the next track has to start too.
 */
@Stable
internal class MusicPlayer(
    private val client: AnyStreamClient,
    private val mediaSession: BrowserMediaSession = BrowserMediaSession(),
    private val scope: CoroutineScope = MainScope(),
) {
    /** Null while there is no music. */
    var queue by mutableStateOf<MusicQueue?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isLoading by mutableStateOf(false)
        private set
    var position by mutableStateOf(ZERO)
        private set

    /** Zero until it is known. */
    var duration by mutableStateOf(ZERO)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set

    private var deck: Deck? = null
    private val player: VjsPlayer? get() = deck?.player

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
    private val canChangeVolume by lazy {
        val audio = document.createElement("audio").unsafeCast<HTMLAudioElement>()
        audio.volume = 0.5
        audio.volume == 0.5
    }

    private var session: PlaybackSessionHandle? = null
    private var sessionJob: Job? = null
    private var attempts = PlaybackAttempts()

    init {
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

    private val repeat: RepeatMode get() = queue?.repeat ?: RepeatMode.OFF

    fun play(
        tracks: List<MusicTrack>,
        startIndex: Int = 0,
    ) = start(MusicQueue.of(tracks, startIndex).copy(repeat = repeat))

    fun shuffle(tracks: List<MusicTrack>) = start(MusicQueue.shuffled(tracks).copy(repeat = repeat))

    private fun start(
        newQueue: MusicQueue,
        startAt: Duration = ZERO,
    ) {
        playerMediaLinkId.value = null
        val isSame = newQueue.current == queue?.current && sessionJob != null
        show(newQueue)
        if (isSame) {
            seekTo(startAt)
            isPlaying = true
            player?.play()
            return
        }
        attempts = PlaybackAttempts()
        duration = newQueue.current.duration
        open(startAt, replaces = null)
        updatePreferences()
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
        applyLoudness()
        position = startAt
        errorMessage = null
        isPlaying = true
        isLoading = true
        player.pause()
        sessionJob = scope.launch {
            val newSession = openSession(track, attempts, replaces = replaces)
            session = newSession
            launch {
                val failure = newSession.failure.filterNotNull().first()
                fail(failure.message ?: PLAYBACK_FAILED)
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
        )

    /** Has to be called regularly, loads the next track shortly before the end of the current one. */
    private fun prepareNext() {
        val queue = queue ?: return
        val following = queue.following
        if (next?.queue != following) dropNext()
        if (next != null || following == null || following == failedNext || !canStartNext) return
        // A short track is still faded in, and the other player is needed for that.
        if (fadeJob != null) return
        // The same track starts again without loading it.
        if (following.current == queue.current || duration <= ZERO) return
        val chosenCrossfade = client.music.preferences.value.crossfade
            .takeIf { canChangeVolume } ?: ZERO
        val crossfade = queue.findCrossfade(following, chosenCrossfade)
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
                if (next === newNext) failNext() else fail(failure.message ?: PLAYBACK_FAILED)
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
        newNext.deck.element.play().then(
            onFulfilled = { if (next === newNext) advanceTo(newNext) },
            onRejected = {
                // Also happens when it was dropped meanwhile.
                if (next === newNext) {
                    canStartNext = false
                    dropNext()
                    if (deck?.element?.ended == true) start(newNext.queue)
                }
            },
        )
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
            position = element.currentTime.seconds
            session.updatePosition(position)
            if (element.played.length > 0 && element.played.end(0) - element.played.start(0) >= CONFIRMATION_TIME.toDouble(SECONDS)) {
                attempts.confirm()
            }
            prepareNext()
            scheduleNext()
            tellProgress()
            true
        }
        element.onended = {
            val following = queue?.following
            val prepared = next?.takeIf { it.isReady && it.queue == following }
            when {
                following == null -> {
                    isPlaying = false
                    tellProgress()
                }

                prepared == null -> {
                    start(following)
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
            tellProgress()
            true
        }
        element.onplay = {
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
        mediaSession.setHandler("previoustrack") { previous() }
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
            val isIntact = isReachable && source?.method == PlaybackMethod.DIRECT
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
        val track = newQueue.current
        document.title = "${track.title} · ${track.artist} · $APP_TITLE"
        mediaSession.setMedia(
            title = track.title,
            subtitle = track.artist,
            artworkUrl = client.images.buildImageUrl("poster", track.coverId ?: track.albumId, 300),
        )
        mediaSession.setHandler("nexttrack", if (newQueue.next == null) null else ({ _ -> next() }))
    }

    private fun tellProgress() = mediaSession.setProgress(position, duration, 1f, isPlaying)

    fun togglePlaying() {
        val queue = queue ?: return
        when {
            sessionJob == null -> {
                playerMediaLinkId.value = null
                attempts = PlaybackAttempts()
                open(position, replaces = null)
            }

            deck?.element?.ended == true -> {
                start(queue.restarted())
            }

            isPlaying -> {
                isPlaying = false
                // It would be heard after the pause.
                if (next?.isStarting == true) dropNext()
                endFade()
                player?.pause()
            }

            else -> {
                isPlaying = true
                player?.play()
            }
        }
    }

    fun next() {
        queue?.next?.let(::start)
    }

    fun previous() {
        val queue = queue ?: return
        start(queue.previous?.takeIf { position < RESTART_POSITION } ?: queue)
    }

    fun seekTo(newPosition: Duration) {
        position = newPosition
        attempts.seekTo(newPosition)
        endFade()
        if (sessionJob != null) player?.currentTime(newPosition.toDouble(SECONDS))
    }

    fun setShuffled(isShuffled: Boolean) {
        queue?.let { show(it.withShuffle(isShuffled)) }
    }

    fun setRepeat(repeat: RepeatMode) {
        queue?.let { show(it.copy(repeat = repeat)) }
    }

    /** The queue stays, so the user can continue later. */
    private fun release() {
        val oldDeck = deck ?: return
        endSession()
        oldDeck.dispose()
        spareDeck?.dispose()
        deck = null
        spareDeck = null
        failedNext = null
        isPlaying = false
        isLoading = false
        mediaSession.clear()
        document.title = APP_TITLE
    }

    fun stop() {
        release()
        queue = null
        position = ZERO
        errorMessage = null
    }
}
