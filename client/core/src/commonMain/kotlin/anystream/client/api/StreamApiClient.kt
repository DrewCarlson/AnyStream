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
package anystream.client.api

import anystream.client.PlaybackOrigin
import anystream.client.SeekPreviews
import anystream.client.json
import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.END_MESSAGE
import anystream.models.IS_PAUSED
import anystream.models.MediaLinkId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackRequest
import anystream.models.PlaybackSessionId
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.StreamFormat
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.VIEWING_MINUTES_LEFT
import anystream.models.VideoQuality
import anystream.models.api.PlaybackSessions
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.sendSerialized
import io.ktor.client.plugins.websocket.wss
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.URLBuilder
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.path
import io.ktor.http.takeFrom
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val CONNECTION_LOST = "Lost connection to the server"
private const val ABNORMAL_CLOSE_CODE: Short = 1006

/** While the server behind it restarts. */
internal val PROXY_ERRORS = setOf(HttpStatusCode.BadGateway, HttpStatusCode.ServiceUnavailable, HttpStatusCode.GatewayTimeout)

/** Another file would end the same way. */
private val REFUSED_CODES = setOf(
    CloseReason.Codes.GOING_AWAY,
    CloseReason.Codes.TRY_AGAIN_LATER,
    CloseReason.Codes.VIOLATED_POLICY,
)
private val START_TIMEOUT = 60.seconds
private val CLOSE_TIMEOUT = 5.seconds
private val POSITION_UPDATE_INTERVAL = 5.seconds
private val REACHABLE_TIMEOUT = 5.seconds

/** The server notices within 2 seconds that a session ended. */
private val FAILURE_REASON_TIMEOUT = 3.seconds

class StreamApiClient(
    private val core: AnyStreamApiCore,
) : PlaybackOrigin {
    suspend fun getStreams(): PlaybackSessions {
        return core.http.get("/api/stream").bodyOrThrow()
    }

    /**
     * Open a playback session for [mediaLinkId], ending it when [scope] is
     * cancelled or [PlaybackSessionHandle.close] is called.
     *
     * @param capabilities called in the background for every session, as displays and audio devices can change.
     * @param replaces the [PlaybackSessionHandle.token] of the previous attempt to play it.
     * @param tracks what the user chose for this file, see [anystream.client.PlayerTracks].
     * @param failedMethod what the player couldn't play, see [anystream.client.PlaybackAttempts].
     * @param quality the most the video may use, see [anystream.client.PlaybackPreferences].
     * @param streamsSubtitles see [PlaybackRequest.streamsSubtitles].
     * @param adaptsQuality whether the player chooses the quality, see [PlaybackRequest.adaptsQuality].
     * @param bandwidth see [PlaybackRequest.bandwidth].
     * @param follows see [PlaybackRequest.follows].
     * @param streamFormat see [PlaybackRequest.streamFormat].
     * @param startPosition see [PlaybackRequest.startPosition].
     */
    fun playbackSession(
        scope: CoroutineScope,
        mediaLinkId: MediaLinkId,
        capabilities: suspend () -> ClientCapabilities,
        replaces: String? = null,
        failedMethod: PlaybackMethod? = null,
        tracks: TrackChoice? = null,
        quality: VideoQuality? = null,
        audioMode: AudioMode? = null,
        streamsSubtitles: Boolean = false,
        adaptsQuality: Boolean = false,
        bandwidth: Int? = null,
        follows: String? = null,
        streamFormat: StreamFormat? = null,
        startPosition: Duration? = null,
        channelId: String? = null,
        airingStart: Long? = null,
    ): PlaybackSessionHandle {
        val initialState = CompletableDeferred<PlaybackState>()
        val source = CompletableDeferred<PlaybackSource>()
        val failure = MutableStateFlow<PlaybackSessionException?>(null)
        val latestPosition = MutableStateFlow<Duration?>(null)
        val isPaused = MutableStateFlow<Boolean?>(null)
        val viewingMinutesLeft = MutableStateFlow<Int?>(null)
        val closeRequested = CompletableDeferred<Unit>()

        // Outlives the caller's scope so the last position can still be sent.
        val job = core.scope.launch {
            val connection = coroutineContext.job
            val startGuard = launch {
                closeRequested.await()
                if (!initialState.isCompleted) connection.cancel()
            }
            try {
                val request = createRequest(capabilities(), replaces, failedMethod, tracks, quality, audioMode, streamsSubtitles)
                    .copy(
                        adaptsQuality = adaptsQuality,
                        bandwidth = bandwidth,
                        follows = follows,
                        streamFormat = streamFormat,
                        startPosition = startPosition,
                        channelId = channelId,
                        airingStart = airingStart,
                    )
                core.http.wss(path = "/api/ws/stream/${mediaLinkId.value}/state") {
                    send(core.sessionManager.fetchToken()!!)
                    sendSerialized(request)

                    val reply = receiveReply()
                    val state = json.decodeFromJsonElement<PlaybackState>(reply)
                    initialState.complete(state)
                    source.complete(
                        reply["source"]
                            ?.let { json.decodeFromJsonElement<PlaybackSource?>(it) }
                            ?.withAbsoluteUrls()
                            ?: createHlsSource(state, request),
                    )
                    syncPosition(state, latestPosition, isPaused, viewingMinutesLeft, closeRequested)
                }
            } catch (e: Throwable) {
                if (!closeRequested.isCompleted) {
                    val error = e as? PlaybackSessionException
                        ?: PlaybackSessionException(
                            message = CONNECTION_LOST,
                            cause = e,
                            // An answer that can't be read doesn't change with the connection.
                            kind = if (e is SerializationException) PlaybackFailure.MEDIA else PlaybackFailure.CONNECTION,
                        )
                    failure.value = error
                    initialState.completeExceptionally(error)
                    source.completeExceptionally(error)
                }
            } finally {
                startGuard.cancel()
            }
        }
        job.invokeOnCompletion {
            initialState.cancel()
            source.cancel()
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                job.join()
            } finally {
                closeRequested.complete(Unit)
            }
        }
        return PlaybackSessionHandle(
            initialPlaybackState = initialState,
            source = source,
            failure = failure.asStateFlow(),
            latestPosition = latestPosition,
            isPaused = isPaused,
            closeRequested = closeRequested,
            origin = this,
            viewingMinutesLeft = viewingMinutesLeft,
        )
    }

    private fun createRequest(
        capabilities: ClientCapabilities,
        replaces: String?,
        failedMethod: PlaybackMethod?,
        tracks: TrackChoice?,
        quality: VideoQuality?,
        audioMode: AudioMode?,
        streamsSubtitles: Boolean,
    ) = PlaybackRequest(
        supportedVideoCodecs = capabilities.hls
            .flatMap { it.video }
            .map { it.codec }
            .distinct(),
        supportedAudioCodecs = capabilities.hls
            .flatMap { it.audio }
            .map { it.codec }
            .distinct(),
        capabilities = capabilities,
        replaces = replaces,
        failedMethod = failedMethod,
        tracks = tracks,
        quality = quality,
        burnsSubtitles = true,
        streamsSubtitles = streamsSubtitles,
        audioMode = audioMode,
    )

    private fun PlaybackSource.withAbsoluteUrls(): PlaybackSource =
        copy(
            url = core.absoluteUrl(url),
            masterUrl = masterUrl?.let(core::absoluteUrl),
            subtitleTracks = subtitleTracks.map { track -> track.copy(url = track.url?.let(core::absoluteUrl)) },
            previewsUrl = previewsUrl?.let(core::absoluteUrl),
        )

    override suspend fun getPreviews(url: String): SeekPreviews? =
        try {
            val response = core.http.get(url)
            if (response.status.isSuccess()) {
                val bytes = response.bodyAsBytes()
                withContext(Dispatchers.Default) { SeekPreviews.parse(bytes) }
            } else {
                null
            }
        } catch (_: Throwable) {
            // Browsers don't report failed requests as an Exception.
            currentCoroutineContext().ensureActive()
            null
        }

    override suspend fun getSubtitles(
        track: SubtitleTrack,
        position: Duration,
    ): SubtitleCues =
        core.http
            .get(checkNotNull(track.url)) { parameter("position", position.inWholeMilliseconds) }
            .bodyOrThrow()

    /** Also for other files of the same movie or show. */
    override suspend fun rememberTracks(
        mediaLinkId: MediaLinkId,
        token: String,
        choice: TrackChoice,
    ) {
        core.http
            .put("/api/stream/${mediaLinkId.value}/tracks") {
                parameter("token", token)
                contentType(ContentType.Application.Json)
                setBody(choice)
            }.orThrow()
    }

    override suspend fun isReachable(source: PlaybackSource): Boolean = requestStart(source)?.isSuccess() == true

    /** Whether the server answers, although it may no longer have [source]. */
    suspend fun isConnected(source: PlaybackSource): Boolean {
        val status = requestStart(source) ?: return false
        return status.value > 0 && status !in PROXY_ERRORS
    }

    private suspend fun requestStart(source: PlaybackSource): HttpStatusCode? =
        withTimeoutOrNull(REACHABLE_TIMEOUT) {
            core.http
                .prepareGet(source.url) { header(HttpHeaders.Range, "bytes=0-0") }
                .execute { it.status }
        }

    private suspend fun DefaultClientWebSocketSession.receiveReply(): JsonObject {
        val frame = withTimeoutOrNull(START_TIMEOUT) { incoming.receiveCatching() }
            ?: throw PlaybackSessionException("The server took too long to start playback")
        return (frame.getOrNull() as? Frame.Text)
            ?.let { json.parseToJsonElement(it.readText()).jsonObject }
            ?: throw closedByServer("The server couldn't start playback")
    }

    /** Sends position updates until the client closes the session, throws when the server ends it. */
    @OptIn(FlowPreview::class)
    private suspend fun DefaultClientWebSocketSession.syncPosition(
        state: PlaybackState,
        latestPosition: StateFlow<Duration?>,
        isPaused: StateFlow<Boolean?>,
        viewingMinutesLeft: MutableStateFlow<Int?>,
        closeRequested: Deferred<Unit>,
    ) = coroutineScope {
        suspend fun sendPosition() {
            val message = json.encodeToJsonElement(state.copy(position = latestPosition.value ?: state.position)).jsonObject
            sendSerialized(JsonObject(message + (IS_PAUSED to JsonPrimitive(isPaused.value))))
        }
        val updates = merge(latestPosition.filterNotNull().sample(POSITION_UPDATE_INTERVAL), isPaused.filterNotNull())
            .onEach { sendPosition() }
            // A failed send means the socket closed, which is handled below.
            .catch { }
            .launchIn(this)
        var endMessage: String? = null
        val serverClosed = incoming
            .consumeAsFlow()
            .onEach { frame ->
                val message = (frame as? Frame.Text)?.let { runCatching { json.parseToJsonElement(it.readText()).jsonObject }.getOrNull() }
                message?.get(VIEWING_MINUTES_LEFT)?.let { viewingMinutesLeft.value = it.jsonPrimitive.intOrNull }
                message?.get(END_MESSAGE)?.let { endMessage = it.jsonPrimitive.contentOrNull }
            }.catch { }
            .launchIn(this)
        select {
            closeRequested.onAwait { }
            serverClosed.onJoin { }
        }
        updates.cancelAndJoin()
        if (!closeRequested.isCompleted) {
            throw endMessage?.let { PlaybackSessionException(it, kind = PlaybackFailure.REFUSED) }
                ?: closedByServer("The server stopped playback")
        }
        withTimeoutOrNull(CLOSE_TIMEOUT) {
            if (latestPosition.value != null) sendPosition()
            close()
            serverClosed.join()
        }
        serverClosed.cancel()
    }

    private suspend fun DefaultClientWebSocketSession.closedByServer(defaultMessage: String): PlaybackSessionException {
        val reason = withTimeoutOrNull(CLOSE_TIMEOUT) { runCatching { closeReason.await() }.getOrNull() }
        val isLost = reason == null || reason.code == ABNORMAL_CLOSE_CODE ||
            // It shuts down, while a stopped stream has a message.
            (reason.knownReason == CloseReason.Codes.GOING_AWAY && reason.message.isBlank())
        if (isLost) return PlaybackSessionException(CONNECTION_LOST, kind = PlaybackFailure.CONNECTION)
        val isRefused = reason.knownReason in REFUSED_CODES
        return PlaybackSessionException(
            message = reason.message.ifBlank { defaultMessage },
            kind = if (isRefused) PlaybackFailure.REFUSED else PlaybackFailure.MEDIA,
        )
    }

    /** For older servers, which leave it to the client to know the url. */
    private fun createHlsSource(
        state: PlaybackState,
        request: PlaybackRequest,
    ): PlaybackSource {
        val url = URLBuilder(core.serverUrl.orEmpty()).apply {
            path("api", "stream", state.mediaLinkId.value, "hls", "playlist.m3u8")
            parameters["token"] = state.id.value
            parameters["capabilities"] = json.encodeToString(request.copy(capabilities = null))
        }
        return PlaybackSource(url.buildString(), mimeType = "application/vnd.apple.mpegURL")
    }

    /** @param message shown to the user, which only administrators can send. */
    suspend fun stopStreamSession(
        id: PlaybackSessionId,
        message: String? = null,
    ): Boolean {
        val result = core.http.delete("/api/stream/stop/${id.value}") { parameter("message", message) }
        return result.status == OK
    }
}

/** Servers send links to themselves without their address. */
internal fun AnyStreamApiCore.absoluteUrl(url: String): String = URLBuilder(serverUrl.orEmpty()).takeFrom(url).buildString()

/** Why playback ended, which tells whether something else could still be played. */
enum class PlaybackFailure {
    /** The file or its stream. */
    MEDIA,

    /** The server can't be reached. */
    CONNECTION,

    /** The server doesn't want to play anything, for example because of a limit. */
    REFUSED,
}

/** A playback session that could not start or ended without the client closing it. */
class PlaybackSessionException(
    override val message: String,
    cause: Throwable? = null,
    val kind: PlaybackFailure = PlaybackFailure.MEDIA,
) : Exception(message, cause)

/**
 * [initialPlaybackState] and [source] throw the [failure] if the session
 * cannot start, and are cancelled if it is closed first.
 */
class PlaybackSessionHandle internal constructor(
    val initialPlaybackState: Deferred<PlaybackState>,
    /** With an absolute url. */
    val source: Deferred<PlaybackSource>,
    val failure: StateFlow<PlaybackSessionException?>,
    private val latestPosition: MutableStateFlow<Duration?>,
    private val isPaused: MutableStateFlow<Boolean?>,
    private val closeRequested: CompletableDeferred<Unit>,
    val origin: PlaybackOrigin,
    /** How long the user can go on watching today, null while there is no limit. */
    val viewingMinutesLeft: StateFlow<Int?> = MutableStateFlow(null),
) {
    /** Identifies the session at the server, null when it didn't start. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val token: String?
        get() = initialPlaybackState
            .takeIf { it.isCompleted && !it.isCancelled }
            ?.getCompleted()
            ?.id
            ?.value

    /** After a player error the server gets a moment to report why the stream ended. */
    suspend fun awaitFailure(): PlaybackSessionException? = withTimeoutOrNull(FAILURE_REASON_TIMEOUT) { failure.filterNotNull().first() }

    /** Report the current position, this can be called as often as needed. */
    fun updatePosition(position: Duration) {
        latestPosition.value = position
    }

    /** Report whether the user paused the player, buffering is no pause. */
    fun updatePaused(isPaused: Boolean) {
        this.isPaused.value = isPaused
    }

    /** End the session after sending the latest position. */
    fun close() {
        closeRequested.complete(Unit)
    }
}
