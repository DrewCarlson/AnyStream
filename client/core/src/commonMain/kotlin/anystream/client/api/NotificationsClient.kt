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
package anystream.client.api

import anystream.client.json
import anystream.models.MetadataId
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import io.ktor.client.plugins.websocket.WebSocketException
import io.ktor.client.plugins.websocket.wss
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/**
 * One persistent WebSocket to `/api/ws/notifications` per client. Hot,
 * replay = 0, fan-out to all consumers (admin activity screens, sidebar,
 * settings, presenters that refetch on `media.changed`).
 *
 * Lifecycle is gated by [start] / [stop] — callers (typically an
 * auth-aware controller in the app layer) start the loop when the user is
 * authenticated and stop it on logout. Reconnect uses exponential backoff
 * with the same "healthy = open ≥ 2s" heuristic as the prior signals
 * client.
 */
class NotificationsClient(
    private val core: AnyStreamApiCore,
) {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val _notifications = MutableSharedFlow<Notification>(
        replay = 0,
        extraBufferCapacity = NOTIFICATION_BUFFER,
    )
    val notifications: SharedFlow<Notification> = _notifications.asSharedFlow()

    private val processingItems = MutableStateFlow<Set<MetadataId>>(emptySet())
    val processing = processingItems.asStateFlow()

    private val _isPaused = MutableStateFlow(false)

    /** Whether nobody looks at the app, so that nothing has to be up to date. Browsers stay connected in the background. */
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private var pumpJob: Job? = null

    fun start() {
        _isPaused.value = false
        if (pumpJob?.isActive == true) return
        pumpJob = scope.launch { runReconnectLoop() }
    }

    suspend fun stop() {
        _isPaused.value = true
        pumpJob?.cancelAndJoin()
        pumpJob = null
        processingItems.value = emptySet()
    }

    fun close() {
        pumpJob?.cancel()
        scope.cancel()
        processingItems.value = emptySet()
    }

    private suspend fun runReconnectLoop() {
        core.sessionManager.tokenFlow.distinctUntilChanged().collectLatest { token ->
            processingItems.value = emptySet()
            if (!token.isNullOrBlank()) {
                try {
                    runForToken(token)
                } finally {
                    processingItems.value = emptySet()
                }
            }
        }
    }

    private suspend fun runForToken(token: String) {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            val started = TimeSource.Monotonic.markNow()
            try {
                val request: HttpRequestBuilder.() -> Unit = {
                    parameter("activity", 1)
                    parameter("acquisitions", 1)
                    parameter("settings", 1)
                    parameter("requests", 1)
                    parameter("household", 1)
                }
                core.http.wss(path = "/api/ws/notifications", request = request) {
                    send(Frame.Text(token))

                    try {
                        for (frame in incoming) {
                            val text = (frame as? Frame.Text)?.readText() ?: continue
                            val batch = runCatching {
                                json.decodeFromString(NotificationBatch.serializer(), text)
                            }.getOrNull() ?: continue
                            for (notification in batch.notifications) {
                                when (notification) {
                                    is Notification.SessionReady -> processingItems.value = notification.processingMetadataIds.toSet()
                                    is Notification.MediaProcessingStarted -> processingItems.value += notification.metadataId
                                    is Notification.MediaProcessingEnded -> processingItems.value -= notification.metadataId
                                    else -> Unit
                                }
                                _notifications.emit(notification)
                            }
                        }
                    } catch (_: ClosedReceiveChannelException) {
                        // socket closed; reconnect
                    }
                    if (closeReason.await()?.code == CloseReason.Codes.VIOLATED_POLICY.code) {
                        // The server ended the session, its answer clears the token.
                        core.http.get("/api/users/session").orThrow()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: WebSocketException) {
                // socket closed; backoff and retry
            } catch (_: Exception) {
                // any IO-ish failure; backoff and retry
            }

            processingItems.value = emptySet()
            if (!currentCoroutineContext().isActive) break

            val openMs = started.elapsedNow().inWholeMilliseconds
            attempt = if (openMs >= HEALTHY_OPEN_MS) 1 else (attempt + 1).coerceAtMost(MAX_BACKOFF_STEPS)
            delay(backoffMillis(attempt))
        }
    }

    private fun backoffMillis(attempt: Int): Long {
        val base = INITIAL_BACKOFF_MS shl (attempt - 1).coerceAtLeast(0)
        return base.coerceAtMost(MAX_BACKOFF_MS)
    }

    private companion object {
        const val NOTIFICATION_BUFFER = 64
        const val HEALTHY_OPEN_MS = 2_000L
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 30_000L
        const val MAX_BACKOFF_STEPS = 6
    }
}
