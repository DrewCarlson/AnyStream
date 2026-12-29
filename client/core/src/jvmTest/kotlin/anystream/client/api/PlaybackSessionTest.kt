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

import anystream.client.SessionManager
import anystream.client.json
import anystream.models.AudioFormat
import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.END_MESSAGE
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackRequest
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.StreamFormat
import anystream.models.UserId
import anystream.models.VideoFormat
import anystream.models.VideoQuality
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

private val MEDIA_LINK_ID = MediaLinkId("link")

private val CAPABILITIES = ClientCapabilities(
    hls = listOf(
        PlayableFormat(setOf("ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac"))),
        PlayableFormat(setOf("fmp4"), listOf(VideoFormat("hevc")), listOf(AudioFormat("aac"))),
    ),
)

class PlaybackSessionTest :
    FunSpec({
        test("a stream that cannot start fails with the server's reason") {
            withSession(
                server = { close(CloseReason(CloseReason.Codes.INTERNAL_ERROR, "File is missing")) },
            ) { handle, _ ->
                shouldThrow<PlaybackSessionException> {
                    handle.initialPlaybackState.await()
                }.message shouldBe "File is missing"
                shouldThrow<PlaybackSessionException> { handle.source.await() }
                handle.failure.value?.message shouldBe "File is missing"
            }
        }

        test("the player learns whether another file could be played") {
            suspend fun findKind(reason: CloseReason): PlaybackFailure? {
                var kind: PlaybackFailure? = null
                withSession(server = { close(reason) }) { handle, _ ->
                    kind = handle.failure
                        .filterNotNull()
                        .first()
                        .kind
                }
                return kind
            }
            findKind(CloseReason(CloseReason.Codes.INTERNAL_ERROR, "File is missing")) shouldBe PlaybackFailure.MEDIA
            findKind(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Too many streams")) shouldBe PlaybackFailure.REFUSED
            findKind(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Not allowed")) shouldBe PlaybackFailure.REFUSED
            findKind(CloseReason(CloseReason.Codes.GOING_AWAY, "Session ended by server")) shouldBe PlaybackFailure.REFUSED
            // Without a message the server itself ends.
            findKind(CloseReason(CloseReason.Codes.GOING_AWAY, "")) shouldBe PlaybackFailure.CONNECTION
        }

        test("a session ended by the server is reported") {
            val stop = CompletableDeferred<Unit>()
            withSession(
                server = {
                    sendState()
                    stop.await()
                    close(CloseReason(CloseReason.Codes.GOING_AWAY, "Session ended by server"))
                },
            ) { handle, _ ->
                handle.initialPlaybackState.await().mediaLinkId shouldBe MEDIA_LINK_ID
                handle.failure.value shouldBe null
                stop.complete(Unit)
                handle.failure
                    .filterNotNull()
                    .first()
                    .message shouldBe "Session ended by server"
            }
        }

        test("a message that is too long for the end of the connection arrives as a whole") {
            val message = "The server restarts for an update. ".repeat(8).trim()
            withSession(
                server = {
                    sendState()
                    send(json.encodeToString(mapOf(END_MESSAGE to message)))
                    close(CloseReason(CloseReason.Codes.GOING_AWAY, "The server restarts…"))
                },
            ) { handle, _ ->
                handle.failure
                    .filterNotNull()
                    .first()
                    .message shouldBe message
            }
        }

        test("a dropped connection is reported") {
            ServerSocket(0).use { server ->
                val connection = launch(Dispatchers.IO) { server.accept().use(::sendStateFrame) }
                val sessionManager = SessionManager(InMemoryDataStore()).apply { writeToken("token") }
                val core = AnyStreamApiCore(
                    "http://localhost:${server.localPort}",
                    HttpClient(CIO) { install(ClientWebSockets) },
                    sessionManager,
                )
                val handle = StreamApiClient(core).playbackSession(core.scope, MEDIA_LINK_ID, { CAPABILITIES })
                withTimeout(10_000) {
                    handle.initialPlaybackState.await().mediaLinkId shouldBe MEDIA_LINK_ID
                    handle.failure
                        .filterNotNull()
                        .first()
                        .message shouldBe "Lost connection to the server"
                }
                connection.join()
                core.http.close()
                core.scope.cancel()
            }
        }

        test("cancelling the caller's scope sends only the latest position and is not a failure") {
            val positions = Channel<Duration>(Channel.UNLIMITED)
            withSession(
                server = {
                    sendState()
                    for (frame in incoming) {
                        val text = (frame as Frame.Text).readText()
                        positions.send(json.decodeFromString<PlaybackState>(text).position)
                    }
                    positions.close()
                },
            ) { handle, scope ->
                handle.initialPlaybackState.await()
                handle.updatePosition(1.seconds)
                handle.updatePosition(2.seconds)
                scope.cancel()
                positions.receive() shouldBe 2.seconds
                positions.receiveCatching().isClosed shouldBe true
                handle.failure.value shouldBe null
            }
        }

        test("the server is told at once when the player is paused") {
            val messages = Channel<String>(Channel.UNLIMITED)
            withSession(
                server = {
                    sendState()
                    for (frame in incoming) messages.send((frame as Frame.Text).readText())
                },
            ) { handle, _ ->
                handle.initialPlaybackState.await()
                handle.updatePosition(7.seconds)
                handle.updatePaused(true)
                // The position is only sent from time to time.
                var message = messages.receive()
                while ("\"isPaused\":true" !in message) message = messages.receive()
                json.decodeFromString<PlaybackState>(message).position shouldBe 7.seconds
            }
        }

        test("the server tells how long the user can go on watching") {
            withSession(
                server = {
                    sendState()
                    send("""{"viewingMinutesLeft":5}""")
                    send("""{"unknown":true}""")
                    incoming.receive()
                    send("""{"viewingMinutesLeft":null}""")
                    incoming.receiveCatching()
                },
            ) { handle, _ ->
                handle.viewingMinutesLeft.first { it == 5 }
                handle.updatePaused(true)
                handle.viewingMinutesLeft.first { it == null }
                handle.failure.value shouldBe null
            }
        }

        test("closing before the stream starts disconnects without a failure") {
            val connected = CompletableDeferred<Unit>()
            val disconnected = CompletableDeferred<Unit>()
            withSession(
                server = {
                    connected.complete(Unit)
                    try {
                        incoming.receiveCatching()
                    } finally {
                        disconnected.complete(Unit)
                    }
                },
            ) { handle, _ ->
                connected.await()
                handle.close()
                handle.initialPlaybackState.join()
                handle.initialPlaybackState.isCancelled shouldBe true
                disconnected.await()
                handle.failure.value shouldBe null
            }
        }

        test("the server is told what the player supports, replaces, could not play and may use") {
            val requests = Channel<PlaybackRequest>(Channel.UNLIMITED)
            withSession(
                server = {
                    sendState()
                    incoming.receiveCatching()
                },
                onRequest = { requests.send(json.decodeFromString(it)) },
                replaces = "previous",
                failedMethod = PlaybackMethod.HLS_COPY,
                quality = VideoQuality(720, 4_000_000),
                audioMode = AudioMode.NIGHT,
                streamsSubtitles = true,
                streamFormat = StreamFormat.HLS,
                startPosition = 7.minutes,
            ) { handle, _ ->
                requests.receive() shouldBe
                    PlaybackRequest(
                        supportedVideoCodecs = listOf("h264", "hevc"),
                        supportedAudioCodecs = listOf("aac"),
                        capabilities = CAPABILITIES,
                        replaces = "previous",
                        failedMethod = PlaybackMethod.HLS_COPY,
                        quality = VideoQuality(720, 4_000_000),
                        audioMode = AudioMode.NIGHT,
                        burnsSubtitles = true,
                        streamsSubtitles = true,
                        streamFormat = StreamFormat.HLS,
                        startPosition = 7.minutes,
                    )
                handle.initialPlaybackState.await()
                handle.token shouldBe "token"
            }
        }

        test("the stream chosen by the server is played") {
            val source = PlaybackSource("/api/stream/link/x.m3u8?token=a", "video/mp4", PlaybackMethod.HLS_COPY, hasAudio = false)

            suspend fun receiveSource(sourceJson: String): PlaybackSource {
                val received = CompletableDeferred<PlaybackSource>()
                withSession(
                    server = {
                        send(playbackStateJson().dropLast(1) + ""","source":$sourceJson}""")
                        incoming.receiveCatching()
                    },
                ) { handle, _ -> received.complete(handle.source.await()) }
                return received.await()
            }

            val resolved = source.copy(url = "http://localhost/api/stream/link/x.m3u8?token=a")
            receiveSource(json.encodeToString(source.copy(masterUrl = "/api/master.m3u8?token=a"))) shouldBe
                resolved.copy(masterUrl = "http://localhost/api/master.m3u8?token=a")
            val sourceJson = json.encodeToString(source)
            receiveSource(sourceJson) shouldBe resolved
            receiveSource(sourceJson.replace("HLS_COPY", "TELEPATHY")) shouldBe resolved.copy(method = null)
        }

        test("the hls url is built for servers that do not send one") {
            withSession(
                server = {
                    sendState()
                    incoming.receiveCatching()
                },
            ) { handle, _ ->
                val source = handle.source.await()
                source.url shouldStartWith "http://localhost/api/stream/link/hls/playlist.m3u8?token=token&capabilities="
                source.method shouldBe null
            }
        }

        test("a source is reachable while the server delivers it") {
            val source = PlaybackSource("https://test.local/api/stream/link/direct/video.mkv?token=a", "video/x-matroska")

            suspend fun isReachable(respond: MockRequestHandler): Boolean {
                val (core, _) = fakeCore { request ->
                    request.url.toString() shouldBe source.url
                    request.headers[HttpHeaders.Range] shouldBe "bytes=0-0"
                    respond(request)
                }
                return StreamApiClient(core).isReachable(source).also { core.scope.cancel() }
            }
            isReachable { respond("a", HttpStatusCode.PartialContent) } shouldBe true
            isReachable { respond("", HttpStatusCode.NotFound) } shouldBe false
            isReachable { error("unreachable") } shouldBe false
        }

        test("a missing file is not a lost connection") {
            suspend fun isConnected(respond: MockRequestHandler): Boolean {
                val (core, _) = fakeCore(handler = respond)
                return StreamApiClient(core)
                    .isConnected(PlaybackSource("https://test.local/video.mkv", "video/x-matroska"))
                    .also { core.scope.cancel() }
            }
            isConnected { respond("a", HttpStatusCode.PartialContent) } shouldBe true
            isConnected { respond("", HttpStatusCode.NotFound) } shouldBe true
            isConnected { respond("", HttpStatusCode.BadGateway) } shouldBe false
            isConnected { error("unreachable") } shouldBe false
        }

        test("a server that cannot be reached is a failure") {
            val (core, _) = fakeCore { error("unreachable") }
            val handle = StreamApiClient(core).playbackSession(core.scope, MEDIA_LINK_ID, { CAPABILITIES })
            withTimeout(10_000) {
                shouldThrow<PlaybackSessionException> { handle.source.await() }.kind shouldBe PlaybackFailure.CONNECTION
                handle.token shouldBe null
            }
            core.scope.cancel()
        }
    })

private fun playbackStateJson(): String {
    val now = Clock.System.now()
    return json.encodeToString(
        PlaybackState(
            id = PlaybackStateId("token"),
            mediaLinkId = MEDIA_LINK_ID,
            metadataId = MetadataId("movie"),
            userId = UserId("user"),
            position = 0.seconds,
            runtime = 1.hours,
            createdAt = now,
            updatedAt = now,
        ),
    )
}

private suspend fun DefaultWebSocketServerSession.sendState() = send(playbackStateJson())

/** Accepts a websocket and sends the playback state, leaving out the close frame. */
private fun sendStateFrame(socket: Socket) {
    val key = socket
        .getInputStream()
        .bufferedReader()
        .lineSequence()
        .takeWhile { it.isNotEmpty() }
        .first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }
        .substringAfter(':')
        .trim()
    val accept = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-1").digest("${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".toByteArray()),
    )
    val body = playbackStateJson().toByteArray()
    socket.getOutputStream().apply {
        write(
            "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n"
                .toByteArray(),
        )
        write(byteArrayOf(0x81.toByte(), 126, (body.size shr 8).toByte(), body.size.toByte()))
        write(body)
        flush()
    }
    Thread.sleep(200)
}

private suspend fun withSession(
    server: suspend DefaultWebSocketServerSession.() -> Unit,
    onRequest: suspend (String) -> Unit = {},
    replaces: String? = null,
    failedMethod: PlaybackMethod? = null,
    quality: VideoQuality? = null,
    audioMode: AudioMode? = null,
    streamsSubtitles: Boolean = false,
    streamFormat: StreamFormat? = null,
    startPosition: Duration? = null,
    block: suspend (PlaybackSessionHandle, CoroutineScope) -> Unit,
) = testApplication {
    application {
        install(ServerWebSockets)
        routing {
            webSocket("/api/ws/stream/link/state") {
                incoming.receive() // token
                onRequest((incoming.receive() as Frame.Text).readText())
                server()
            }
        }
    }
    val sessionManager = SessionManager(InMemoryDataStore()).apply { writeToken("token") }
    val core = AnyStreamApiCore("http://localhost", createClient { install(ClientWebSockets) }, sessionManager)
    val scope = CoroutineScope(Dispatchers.Default + Job())
    try {
        withTimeout(10_000) {
            val handle = StreamApiClient(core).playbackSession(
                scope = scope,
                mediaLinkId = MEDIA_LINK_ID,
                capabilities = { CAPABILITIES },
                replaces = replaces,
                failedMethod = failedMethod,
                quality = quality,
                audioMode = audioMode,
                streamsSubtitles = streamsSubtitles,
                streamFormat = streamFormat,
                startPosition = startPosition,
            )
            block(handle, scope)
        }
    } finally {
        scope.cancel()
        core.http.close()
        core.scope.cancel()
    }
}
