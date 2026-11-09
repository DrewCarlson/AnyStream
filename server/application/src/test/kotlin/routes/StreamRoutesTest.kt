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
package anystream.routes

import anystream.data.UserSession
import anystream.json
import anystream.models.ClientCapabilities
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.SegmentEncoder
import anystream.service.stream.SegmentProcess
import anystream.service.stream.StreamService
import anystream.service.stream.StreamServiceQueries
import anystream.service.stream.TranscodeSessionManager
import anystream.util.WebsocketAuthorization
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.serialization.kotlinx.KotlinxWebsocketSerializationConverter
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

class StreamRoutesTest :
    FunSpec({
        val link = MediaLinkId("link")
        val state = PlaybackState(
            id = PlaybackStateId("state"),
            mediaLinkId = link,
            metadataId = MetadataId("movie"),
            userId = UserId("owner"),
            position = 0.seconds,
            runtime = 12.seconds,
            createdAt = Clock.System.now(),
            updatedAt = Clock.System.now(),
        )
        val capabilities = json.encodeToString(ClientCapabilities())
        val sessions = listOf("owner", "other").associateWith { UserSession(UserId(it), setOf(Permission.ViewCollection)) }

        class Player(
            val token: String,
            val get: suspend (path: String) -> Pair<HttpStatusCode, String>,
            val stop: suspend (id: String, user: String?) -> HttpStatusCode,
            val disconnect: suspend () -> Unit,
        ) {
            suspend fun playlist(
                token: String = this.token,
                mediaLinkId: String = "link",
            ) = get("/stream/$mediaLinkId/hls/playlist.m3u8?token=$token&capabilities=${capabilities.encodeURLParameter()}")
        }

        fun finishedProcess(error: Exception? = null) =
            mockk<SegmentProcess>(relaxed = true) {
                every { isDone } returns true
                every { checkResult() } answers { error?.let { throw it } }
            }

        /** Runs [block] with a connected socket, using [encode] in place of ffmpeg. */
        fun withSocket(
            encode: () -> SegmentProcess = ::finishedProcess,
            block: suspend ApplicationTestBuilder.(HttpClient, DefaultClientWebSocketSession) -> Unit,
        ) {
            val fs = Jimfs.newFileSystem(Configuration.unix())
            fs
                .getPath("/app/storage")
                .createDirectories()
                .resolve("anystream.db")
                .writeText("SECRET")
            val mediaLink = mockk<MediaLink> {
                every { filePath } returns "/movie.mkv"
                every { metadataId } returns MetadataId("movie")
            }
            val queries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { fetchPlaybackState(any(), any()) } returns state
                coEvery { fetchPlaybackStateById(state.id) } returns state
                coEvery { fetchMediaLink(any()) } returns mediaLink
            }
            val probe = mockk<MediaFileProbe> {
                coEvery { probeFile(any()) } returns MediaInfo(
                    formats = setOf("matroska"),
                    runtime = 12.seconds,
                    video = null,
                    audio = MediaInfo.AudioTrack(0, "aac"),
                )
            }
            val encoder = SegmentEncoder { job ->
                repeat(2) { job.outputDir.resolve("link-$it.ts").writeText("segment $it") }
                fs.getPath("/transcode/state/link/notes.txt").writeText("SECRET")
                encode()
            }
            val manager = TranscodeSessionManager(encoder, queries)
            val service = StreamService(queries, probe, manager, fs.getPath("/transcode"), fs)

            testApplication {
                application {
                    install(ServerWebSockets) { contentConverter = KotlinxWebsocketSerializationConverter(json) }
                    install(Authentication) { bearer { authenticate { sessions[it.token] } } }
                    install(WebsocketAuthorization) { extractUserSession { sessions[it] } }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    routing { StreamRoutes(service).init(this) }
                }
                val client = createClient { install(ClientWebSockets) }

                withTimeout(20.seconds) {
                    val socket = client.webSocketSession("/ws/stream/link/state")
                    socket.send("owner")
                    socket.send(capabilities)
                    block(client, socket)
                    socket.close()
                }
            }
        }

        /** Runs [block] with a connected player. */
        fun withPlayer(block: suspend Player.() -> Unit) =
            withSocket { client, socket ->
                fun HttpRequestBuilder.auth(user: String?) = user?.let { bearerAuth(it) }
                val received = json.decodeFromString<PlaybackState>((socket.incoming.receive() as Frame.Text).readText())
                Player(
                    token = received.id.value,
                    get = { path -> client.get(path).let { it.status to it.bodyAsText() } },
                    stop = { id, user -> client.delete("/stream/stop/$id") { auth(user) }.status },
                    disconnect = { socket.close() },
                ).block()
            }

        test("the socket is closed with a reason when the stream can't start") {
            withSocket(encode = { finishedProcess(IllegalStateException("boom")) }) { _, socket ->
                socket.incoming
                    .receiveCatching()
                    .getOrNull()
                    .shouldBeNull()
                val reason = socket.closeReason.await().shouldNotBeNull()
                reason.knownReason shouldBe CloseReason.Codes.INTERNAL_ERROR
                reason.message shouldBe "The file could not be converted"
            }
        }

        test("a player can stream with the token it was given") {
            withPlayer {
                token shouldNotBe state.id.value
                val (status, playlist) = playlist()
                status shouldBe HttpStatusCode.OK
                playlist shouldContain "$token-link-0.ts"
                get("/stream/link/hls/$token-link-1.ts") shouldBe (HttpStatusCode.OK to "segment 1")
            }
        }

        test("unknown tokens and tokens for another file are rejected") {
            withPlayer {
                playlist(token = "unknown").first shouldBe HttpStatusCode.NotFound
                playlist(token = state.id.value).first shouldBe HttpStatusCode.NotFound
                playlist(token = "..%2F..%2Fapp").first shouldBe HttpStatusCode.NotFound
                playlist(mediaLinkId = "other").first shouldBe HttpStatusCode.NotFound
                get("/stream/link/hls/${state.id.value}-link-0.ts").first shouldBe HttpStatusCode.NotFound
                get("/stream/other/hls/$token-link-0.ts").first shouldBe HttpStatusCode.NotFound
            }
        }

        test("segments cannot be used to read other files") {
            withPlayer {
                listOf(
                    "$token-%2Fapp%2Fstorage%2Fanystream.db",
                    "$token-..%2F..%2F..%2Fapp%2Fstorage%2Fanystream.db",
                    "$token-link-0.ts%2F..%2Fnotes.txt",
                    "$token-notes.txt",
                    "$token-",
                    token,
                ).forEach { get("/stream/link/hls/$it").first shouldBe HttpStatusCode.NotFound }
            }
        }

        test("only the owner can stop a session") {
            withPlayer {
                stop(state.id.value, null) shouldBe HttpStatusCode.Unauthorized
                stop(state.id.value, "other") shouldBe HttpStatusCode.NotFound
                playlist().first shouldBe HttpStatusCode.OK
                stop(token, "owner") shouldBe HttpStatusCode.OK
                playlist().first shouldBe HttpStatusCode.NotFound
            }
        }

        test("the token stops working when the player disconnects") {
            withPlayer {
                playlist().first shouldBe HttpStatusCode.OK
                disconnect()
                while (playlist().first != HttpStatusCode.NotFound) delay(20.milliseconds)
            }
        }
    })
