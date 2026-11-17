/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.json
import anystream.models.AudioTrack
import anystream.models.ClientCapabilities
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackRequest
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.TrackChoice
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets

private val SAVED_POSITION = 5.minutes

private val AUDIO_TRACKS = listOf(AudioTrack(0, "aac"), AudioTrack(1, "aac"))

private class FakePlayerHandle(
    client: AnyStreamClient,
) : BasePlayerHandle(client, Dispatchers.Default.limitedParallelism(1)) {
    /** The method and position of everything that was opened. */
    val opened = Channel<Pair<PlaybackMethod?, Duration>>(Channel.UNLIMITED)

    override suspend fun capabilities() = ClientCapabilities()

    override suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    ) {
        opened.send(source.method to startPosition)
    }

    override fun stopMedia() = Unit

    override fun play() = emitPlayWhenReady(true)

    override fun pause() = emitPlayWhenReady(false)

    override fun seekTo(position: Duration) = emitProgress(position)

    override fun skipTime(time: Duration) = Unit

    fun reportDuration(duration: Duration) = emitDuration(duration)

    fun confirm() = confirmPlayback()

    fun failWith(isUnplayable: Boolean) = fail(isUnplayable = isUnplayable)

    suspend fun awaitError() = stateFlow.first { it == PlayerHandle.State.ERROR }
}

/** The server prefers the original file, then encodes everything. */
class BasePlayerHandleTest :
    FunSpec({
        class TestPlayer(
            val player: FakePlayerHandle,
            val requests: Channel<PlaybackRequest>,
            /** Whether the server still delivers the stream. */
            val onReachableCheck: (suspend () -> Boolean) -> Unit,
        )

        fun withPlayer(block: suspend TestPlayer.() -> Unit) =
            testApplication {
                val requests = Channel<PlaybackRequest>(Channel.UNLIMITED)
                var isReachable: suspend () -> Boolean = { true }
                application {
                    install(WebSockets)
                    routing {
                        get("/media") { call.respond(if (isReachable()) HttpStatusCode.OK else HttpStatusCode.NotFound) }
                        webSocket("/api/ws/stream/link/state") {
                            incoming.receive() // token
                            val request = json.decodeFromString<PlaybackRequest>((incoming.receive() as Frame.Text).readText())
                            requests.send(request)
                            val method = if (request.failedMethod == null) PlaybackMethod.DIRECT else PlaybackMethod.HLS_FULL
                            val state = PlaybackState(
                                id = PlaybackStateId("token-$method"),
                                mediaLinkId = MediaLinkId("link"),
                                metadataId = MetadataId("movie"),
                                userId = UserId("user"),
                                position = SAVED_POSITION,
                                runtime = 1.hours,
                                createdAt = Clock.System.now(),
                                updatedAt = Clock.System.now(),
                            )
                            val source = json.encodeToJsonElement(
                                PlaybackSource(
                                    url = "/media",
                                    mimeType = "video/mp4",
                                    method = method,
                                    audioTrack = request.tracks?.audioTrack ?: 0,
                                    audioTracks = AUDIO_TRACKS,
                                ),
                            )
                            send(JsonObject(json.encodeToJsonElement(state).jsonObject + ("source" to source)).toString())
                            for (frame in incoming) Unit
                        }
                    }
                }
                val storage = object : SessionDataStore {
                    private val map = ConcurrentHashMap<String, String>()

                    override fun read(key: String) = map[key]

                    override fun write(
                        key: String,
                        value: String,
                    ) {
                        map[key] = value
                    }

                    override fun remove(key: String) {
                        map.remove(key)
                    }
                }
                val sessionManager = SessionManager(storage).apply { writeToken("token") }
                val http = createClient { install(ClientWebSockets) }
                val player = FakePlayerHandle(AnyStreamClient("http://localhost", http, sessionManager, storage))
                try {
                    withTimeout(30.seconds) {
                        player.loadMediaLink(MediaLinkId("link"))
                        requests.receive().failedMethod shouldBe null
                        player.opened.receive() shouldBe (PlaybackMethod.DIRECT to SAVED_POSITION)
                        TestPlayer(player, requests) { isReachable = it }.block()
                    }
                } finally {
                    player.dispose()
                }
            }

        test("a format that can't be played falls back, then fails, and a retry starts over") {
            withPlayer {
                player.pause()
                // Reported by a player that shows nothing.
                player.seekTo(6.minutes)
                player.failWith(isUnplayable = true)
                requests.receive().run {
                    failedMethod shouldBe PlaybackMethod.DIRECT
                    replaces shouldBe "token-DIRECT"
                }
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to SAVED_POSITION)
                player.errorMessageFlow.value shouldBe null
                player.playWhenReadyFlow.value shouldBe false

                player.failWith(isUnplayable = true)
                player.awaitError()
                player.errorMessageFlow.value shouldBe PLAYBACK_FAILED

                player.retry()
                requests.receive().failedMethod shouldBe null
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to SAVED_POSITION)
                player.playWhenReadyFlow.value shouldBe true
            }
        }

        test("a file that played before is opened again where it failed") {
            withPlayer {
                player.confirm()
                player.seekTo(20.minutes)
                player.failWith(isUnplayable = true)
                // Players often report the same problem more than once.
                player.failWith(isUnplayable = true)
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 20.minutes)
                player.failWith(isUnplayable = true)
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 20.minutes)
            }
        }

        test("a fallback continues where the user wanted to be") {
            withPlayer {
                player.reportDuration(1.hours)
                player.seekToPercent(.5f)
                player.failWith(isUnplayable = true)
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 30.minutes)
            }
        }

        test("a file that starts just after the timeout keeps playing") {
            withPlayer {
                val isChecked = CompletableDeferred<Unit>()
                onReachableCheck {
                    player.confirm()
                    isChecked.complete(Unit)
                }
                isChecked.await()
                delay(1.seconds)
                player.opened.tryReceive().isFailure shouldBe true
                player.stateFlow.value shouldNotBe PlayerHandle.State.ERROR
            }
        }

        test("another audio track continues at the same position") {
            withPlayer {
                player.tracksFlow.value.audio shouldBe AUDIO_TRACKS
                player.pause()
                player.seekTo(6.minutes)
                player.selectAudioTrack(1)
                requests.receive().run {
                    tracks shouldBe TrackChoice(audioTrack = 1)
                    failedMethod shouldBe null
                    replaces shouldBe "token-DIRECT"
                }
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 6.minutes)
                player.playWhenReadyFlow.value shouldBe false
                player.tracksFlow.value.audioTrack shouldBe 1

                // It isn't forgotten when another method is needed.
                player.failWith(isUnplayable = true)
                requests.receive().tracks shouldBe TrackChoice(audioTrack = 1)
            }
        }

        test("another audio track doesn't bring back the saved position") {
            withPlayer {
                player.seekTo(ZERO)
                player.selectAudioTrack(1)
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to ZERO)
            }
        }

        test("connection problems don't fall back") {
            withPlayer {
                player.failWith(isUnplayable = false)
                player.awaitError()
                requests.tryReceive().isFailure shouldBe true
            }
            withPlayer {
                onReachableCheck { false }
                player.failWith(isUnplayable = true)
                player.awaitError()
                requests.tryReceive().isFailure shouldBe true
            }
        }
    })
