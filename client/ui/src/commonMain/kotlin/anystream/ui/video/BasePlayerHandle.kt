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
import anystream.client.api.PlaybackSessionException
import anystream.client.api.PlaybackSessionHandle
import anystream.models.MediaLinkId
import anystream.models.PlaybackSource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val FAILURE_REASON_TIMEOUT = 3.seconds

@Suppress("MemberVisibilityCanBePrivate")
abstract class BasePlayerHandle(
    private val client: AnyStreamClient,
    // Must run one task at a time, it guards the current session.
    dispatcher: CoroutineDispatcher,
) : PlayerHandle {
    private val skipInterval = 10.seconds

    protected val scope = CoroutineScope(dispatcher + SupervisorJob() + CoroutineName("PlayerHandle"))

    private var currentMediaLinkId: MediaLinkId? = null
    private var session: PlaybackSessionHandle? = null
    private var sessionJob: Job? = null

    /** Of the last session for the current media that was started. */
    private var lastToken: String? = null

    private val _progressFlow = MutableStateFlow(0.seconds)
    private val _durationFlow = MutableStateFlow(0.seconds)
    private val _bufferProgressFlow = MutableStateFlow(0.seconds)
    private val _playWhenReadyFlow = MutableStateFlow(true)
    private val _stateFlow = MutableStateFlow(PlayerHandle.State.IDLE)
    private val _errorMessageFlow = MutableStateFlow<String?>(null)

    final override val progressFlow: StateFlow<Duration> = _progressFlow.asStateFlow()
    final override val durationFlow: StateFlow<Duration> = _durationFlow.asStateFlow()
    final override val bufferProgressFlow: StateFlow<Duration> = _bufferProgressFlow.asStateFlow()
    final override val playWhenReadyFlow: StateFlow<Boolean> = _playWhenReadyFlow.asStateFlow()
    final override val stateFlow: StateFlow<PlayerHandle.State> = _stateFlow.asStateFlow()
    final override val errorMessageFlow: StateFlow<String?> = _errorMessageFlow.asStateFlow()

    final override val progressPercentFlow: StateFlow<Float> =
        combine(progressFlow, durationFlow) { progress, duration ->
            if (progress == ZERO || duration == ZERO) {
                0f
            } else {
                (progress / duration).toFloat()
            }
        }.stateIn(scope, SharingStarted.Eagerly, 0f)

    final override val bufferProgressPercentFlow: StateFlow<Float> =
        combine(bufferProgressFlow, durationFlow) { progress, duration ->
            if (progress == ZERO || duration == ZERO) {
                0f
            } else {
                (progress / duration).toFloat()
            }
        }.stateIn(scope, SharingStarted.Eagerly, 0f)

    override val canSkipBackward: StateFlow<Boolean> =
        _progressFlow
            .map { it > ZERO }
            .stateIn(scope, SharingStarted.Eagerly, false)

    override val canSkipForward: StateFlow<Boolean> =
        combine(_durationFlow, _progressFlow) { duration, progress -> duration - progress }
            .map { remaining -> remaining >= skipInterval }
            .stateIn(scope, SharingStarted.Eagerly, false)

    /** Start playing [source] from [startPosition], returning once the player is positioned. */
    protected abstract suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    )

    /** Stop playing and drop the current media, the player must stay usable. */
    protected abstract fun stopMedia()

    final override fun loadMediaLink(mediaLinkId: MediaLinkId) {
        scope.launch {
            if (mediaLinkId == currentMediaLinkId) return@launch
            endSession()
            currentMediaLinkId = mediaLinkId
            lastToken = null
            emitDuration(ZERO)
            startSession(mediaLinkId, resumeAt = null)
        }
    }

    final override fun retry() {
        scope.launch {
            val mediaLinkId = currentMediaLinkId ?: return@launch
            val resumeAt = progressFlow.value.takeIf { it > ZERO }
            endSession()
            startSession(mediaLinkId, resumeAt)
        }
    }

    private fun startSession(
        mediaLinkId: MediaLinkId,
        resumeAt: Duration?,
    ) {
        _errorMessageFlow.value = null
        _stateFlow.value = PlayerHandle.State.BUFFERING
        emitPlayWhenReady(true)
        emitProgress(resumeAt ?: ZERO)
        emitBufferProgress(ZERO)

        val newSession = client.stream.playbackSession(scope, mediaLinkId, replaces = lastToken)
        session = newSession
        sessionJob = scope.launch {
            launch {
                fail(
                    newSession.failure
                        .filterNotNull()
                        .first()
                        .message,
                )
            }
            try {
                val state = newSession.initialPlaybackState.await()
                val startPosition = resumeAt ?: state.position
                emitDuration(state.runtime)
                emitProgress(startPosition)
                openMedia(newSession.source.await(), startPosition)
            } catch (e: CancellationException) {
                throw e
            } catch (_: PlaybackSessionException) {
                // Reported by the failure flow
                return@launch
            } catch (e: Throwable) {
                println("[player] failed to open media: $e")
                fail(PLAYBACK_FAILED)
                return@launch
            }
            progressFlow.collect(newSession::updatePosition)
        }
    }

    private fun endSession() {
        sessionJob?.cancel()
        session?.close()
        lastToken = session?.token ?: lastToken
        session = null
        stopMedia()
    }

    /**
     * End playback and show [message] until the user retries or closes the player.
     * Without a message the server gets a moment to report why the stream ended.
     */
    protected fun fail(message: String? = null) {
        val failedSession = session ?: return
        // Player callbacks may not call back into the player.
        scope.launch {
            val reason = message
                ?: withTimeoutOrNull(FAILURE_REASON_TIMEOUT) {
                    failedSession.failure
                        .filterNotNull()
                        .first()
                        .message
                }
                ?: PLAYBACK_FAILED
            if (session !== failedSession) return@launch
            _errorMessageFlow.value = reason
            _stateFlow.value = PlayerHandle.State.ERROR
            endSession()
        }
    }

    override fun seekToPercent(percent: Float) {
        val duration = durationFlow.value
        if (duration <= ZERO) return
        val durationMs = duration.inWholeMilliseconds
        val target = (durationMs * percent).toDouble().milliseconds
        seekTo(target.coerceIn(ZERO, duration))
    }

    override fun skipBackward() {
        if (canSkipBackward.value) {
            skipTime(-skipInterval)
        }
    }

    override fun skipForward() {
        if (canSkipForward.value) {
            skipTime(skipInterval)
        }
    }

    protected fun emitProgress(progress: Duration) {
        _progressFlow.update { progress }
    }

    protected fun emitDuration(duration: Duration) {
        _durationFlow.update { duration }
    }

    protected fun emitBufferProgress(bufferProgress: Duration) {
        _bufferProgressFlow.update { bufferProgress }
    }

    protected fun emitState(state: PlayerHandle.State) {
        // Stopping a failed player reports idle, keep showing the error.
        _stateFlow.update { if (it == PlayerHandle.State.ERROR) it else state }
    }

    protected fun emitPlayWhenReady(playWhenReady: Boolean) {
        _playWhenReadyFlow.update { playWhenReady }
    }

    override fun dispose() {
        scope.cancel()
    }
}
