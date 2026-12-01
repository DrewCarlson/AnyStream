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
import anystream.presentation.music.RepeatMode
import anystream.screens.ERROR_DECODE
import anystream.screens.ERROR_NOT_SUPPORTED
import anystream.screens.restoreVolume
import anystream.util.BrowserMediaSession
import anystream.util.videoJsCapabilities
import kotlinx.browser.document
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
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLVideoElement
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private const val PLAYBACK_FAILED = "This track could not be played"

private const val APP_TITLE = "AnyStream"

/** Later, going back starts the current track again. */
private val RESTART_POSITION = 3.seconds

/** After this time the browser can play the file. */
private val CONFIRMATION_TIME = 2.seconds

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

    private var container: HTMLElement? = null
    private var element: HTMLVideoElement? = null
    private var player: VjsPlayer? = null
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
    }

    private fun open(
        startAt: Duration,
        replaces: String?,
    ) {
        endSession()
        val track = queue?.current ?: return
        val player = player ?: createPlayer()
        val element = element ?: return
        position = startAt
        errorMessage = null
        isPlaying = true
        isLoading = true
        element.onloadedmetadata = null
        player.pause()
        sessionJob = scope.launch {
            val newSession = client.stream.playbackSession(
                scope = this,
                mediaLinkId = track.mediaLinkId,
                capabilities = ::videoJsCapabilities,
                replaces = replaces,
                failedMethod = attempts.failedMethod,
                quality = client.playbackPreferences.maxQuality,
                audioMode = AudioMode.NIGHT.takeIf { client.playbackPreferences.isNightModeOn },
            )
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
            tellProgress()
            true
        }
        element.onended = {
            val following = queue?.following
            if (following == null) {
                isPlaying = false
                tellProgress()
            } else {
                start(following)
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

    private fun createPlayer(): VjsPlayer {
        // Outside of the page, where nothing removes it.
        val newContainer = document.createElement("div") as HTMLElement
        val audio = document.createElement("audio").unsafeCast<HTMLVideoElement>()
        newContainer.hidden = true
        newContainer.appendChild(audio)
        document.body?.appendChild(newContainer)
        val newPlayer = VideoJs.default(audio, VjsOptions { errorDisplay = false })
        newPlayer.restoreVolume()
        newPlayer.on("error") {
            val code = newPlayer.error()?.code
            println("[music] error $code: ${newPlayer.error()?.message}")
            onPlayerError(isUnplayable = code == ERROR_DECODE || code == ERROR_NOT_SUPPORTED)
        }
        container = newContainer
        element = audio
        player = newPlayer
        mediaSession.setHandler("play") { if (!isPlaying) togglePlaying() }
        mediaSession.setHandler("pause") { if (isPlaying) togglePlaying() }
        mediaSession.setHandler("stop") { stop() }
        mediaSession.setHandler("previoustrack") { previous() }
        mediaSession.setHandler("seekto") { details -> (details.seekTime as? Double)?.let { seekTo(it.seconds) } }
        queue?.let(::show)
        return newPlayer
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
        element?.apply {
            onloadedmetadata = null
            ondurationchange = null
            ontimeupdate = null
            onended = null
            onpause = null
            onplay = null
            onwaiting = null
            onplaying = null
        }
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

            element?.ended == true -> {
                start(queue.restarted())
            }

            isPlaying -> {
                isPlaying = false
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
        val oldPlayer = player ?: return
        endSession()
        oldPlayer.dispose()
        container?.remove()
        container = null
        player = null
        element = null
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
