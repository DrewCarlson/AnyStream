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
import anystream.db.PlaybackHistoryDao
import anystream.db.TitleTracks
import anystream.db.UserDao
import anystream.jobs.PreviewStore
import anystream.json
import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.Descriptor
import anystream.models.END_MESSAGE
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.PlayableFormat
import anystream.models.PlaybackRequest
import anystream.models.TrackPreferences
import anystream.models.User
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.api.DeviceEvent
import anystream.models.api.DeviceId
import anystream.models.api.DeviceRequest
import anystream.models.api.PlaybackSessions
import anystream.models.api.PlayerCommand
import anystream.models.api.RemotePlayer
import anystream.models.api.SessionCommand
import anystream.models.api.SessionGraph
import anystream.service.devices.ConnectedDevice
import anystream.service.devices.DeviceHub
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.MusicListenRecorder
import anystream.service.stream.NowPlaying
import anystream.service.stream.PlaybackRecorder
import anystream.service.stream.SegmentEncoder
import anystream.service.stream.StreamLimits
import anystream.service.stream.StreamService
import anystream.service.stream.StreamServiceQueries
import anystream.service.stream.TranscodeSessionManager
import anystream.util.WebsocketAuthorization
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.KotlinxWebsocketSerializationConverter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.WebSockets
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeout
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.nio.file.FileSystems
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets

private val FILE = MediaLinkId("link")
private val FORMAT = PlayableFormat(setOf("mkv"), audio = listOf(AudioFormat("aac")))

/** Skips everything else that is sent before. */
private suspend inline fun <reified T : DeviceEvent> ConnectedDevice.await(crossinline matches: (T) -> Boolean = { true }): T =
    withTimeout(5.seconds) { events.receiveAsFlow().filterIsInstance<T>().first { matches(it) } }

class PlaybackSessionRoutesTest :
    FunSpec({
        class Setup(
            val service: StreamService,
            val hub: DeviceHub,
            val test: ApplicationTestBuilder,
        ) {
            suspend fun start(
                user: String,
                replaces: String? = null,
                isAtHome: Boolean = true,
            ) = service.startPlayback(
                FILE,
                UserId(user),
                emptySet(),
                PlaybackRequest(replaces = replaces, capabilities = ClientCapabilities(direct = listOf(FORMAT))),
                isAtHome,
            )

            suspend fun connect(
                user: String,
                token: String?,
            ): ConnectedDevice {
                val device = hub.connect(UserSession(UserId(user), setOf(Permission.ViewCollection)), DeviceId("device"), "TV", "Test")
                val player = RemotePlayer(FILE, "Movie", position = 1.minutes, duration = 9.minutes, isPlaying = true, volume = 1f)
                hub.handle(device, DeviceRequest.UpdatePlayer(player.copy(isBuffering = true), token))
                return device
            }

            suspend fun sessions() = json.decodeFromString<PlaybackSessions>(get("admin/playback-sessions").second).sessions

            suspend fun get(
                path: String,
                user: String = "admin",
            ) = test.client.get("/$path") { bearerAuth(user) }.let { it.status to it.bodyAsText() }

            suspend fun send(
                id: String,
                command: String,
                user: String = "admin",
            ) = test.client
                .post("/admin/playback-sessions/$id/command") {
                    bearerAuth(user)
                    contentType(ContentType.Application.Json)
                    setBody(command)
                }.status

            suspend fun stop(
                id: String,
                message: String?,
                user: String = "admin",
            ) = test.client
                .delete("/stream/stop/$id") {
                    bearerAuth(user)
                    parameter("message", message)
                }.status
        }

        fun withServer(block: suspend Setup.() -> Unit) {
            val file = tempdir().toPath().resolve("movie.mkv").apply { writeText("video") }
            val link = mockk<MediaLink>(relaxed = true) {
                every { id } returns FILE
                every { filePath } returns file.toString()
                every { metadataId } returns MetadataId("movie")
                every { rootMetadataId } returns null
                every { mediaKind } returns MediaKind.MOVIE
                every { descriptor } returns Descriptor.VIDEO
                every { extraType } returns null
            }
            val movie = mockk<Movie>(relaxed = true) { every { title } returns "Movie" }
            val queries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { fetchMediaLink(any(), any()) } returns link
                coEvery { fetchPlaybackState(any(), any()) } returns null
                coEvery { fetchLatestPosition(any(), any(), any()) } returns null
                coEvery { fetchRelatedFiles(any(), any()) } returns emptyList()
                coEvery { fetchTrackPreferences(any()) } returns TrackPreferences()
                coEvery { fetchTitleTracks(any(), any()) } returns TitleTracks()
                coEvery { fetchLimits(any(), any()) } returns StreamLimits(UserId("user"), UserStreamLimits())
                coEvery { fetchMovieById(any()) } returns null
                coEvery { fetchEpisodeById(any()) } returns null
                coEvery { fetchShowById(any()) } returns null
                coEvery { fetchUsersByIds(any()) } answers {
                    firstArg<List<UserId>>().map { userId ->
                        mockk<User>(relaxed = true) {
                            every { id } returns userId
                            every { username } returns userId.value
                            every { displayName } returns userId.value
                            every { avatarColor } returns null
                            every { householdId } returns null
                        }
                    }
                }
            }
            val probe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns
                    MediaInfo(setOf("matroska"), 100.minutes, video = null, audio = MediaInfo.AudioTrack(0, "aac"), container = "mkv")
            }
            val service = StreamService(
                queries,
                probe,
                TranscodeSessionManager(SegmentEncoder { error("Nothing has to be converted") }),
                mockk(relaxed = true),
                PlaybackRecorder(mockk<PlaybackHistoryDao>(relaxed = true)),
                MusicListenRecorder(mockk(relaxed = true)),
                tempdir().toPath(),
                FileSystems.getDefault(),
            )
            val scope = CoroutineScope(Dispatchers.Default + Job())
            // The title of a group is only read when it starts.
            val groupQueries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { fetchMediaLink(any(), any()) } returns link
                coEvery { fetchMovieById(any()) } returns movie
                coEvery { fetchUsersByIds(any()) } returns emptyList()
            }
            val hub =
                DeviceHub(groupQueries, mockk { coEvery { findFilesToPlay(any(), any(), any()) } returns listOf(link) }, service, scope)
            val previews = PreviewStore(tempdir().toPath())
            val sessions = listOf("anna", "bert").associateWith { UserSession(UserId(it), setOf(Permission.ViewCollection)) } +
                ("admin" to UserSession(UserId("admin"), setOf(Permission.ConfigureSystem)))
            try {
                testApplication {
                    application {
                        install(WebSockets) { contentConverter = KotlinxWebsocketSerializationConverter(json) }
                        install(ContentNegotiation) { json(json) }
                        install(Authentication) { bearer { authenticate { sessions[it.token] } } }
                        install(WebsocketAuthorization) {
                            extractUserSession { sessions[it] }
                            awaitSessionEnd { awaitCancellation() }
                        }
                        install(PermissionAuthorization) {
                            global(Permission.Global)
                            extract { (it as UserSession).permissions }
                        }
                        routing {
                            PlaybackSessionRoutes(
                                NowPlaying(service, previews, hub, queries),
                                service,
                                mockk<UserDao> { coEvery { fetchUser(any()) } returns null },
                            ).init(this)
                            StreamRoutes(service, previews, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)).init(this)
                        }
                    }
                    withTimeout(20.seconds) { Setup(service, hub, this@testApplication).block() }
                }
            } finally {
                scope.cancel()
            }
        }

        test("a stream is controlled on its device") {
            withServer {
                val session = start("anna", isAtHome = false)
                val id = session.id.value
                sessions().single().run {
                    listOf(canControl, isBuffering, isRemote, startedAt, replaces) shouldBe
                        listOf(false, null, true, session.startedAt, null)
                }
                send(id, """{"type":"pause"}""") shouldBe HttpStatusCode.Conflict

                val device = connect("anna", session.token)
                sessions().single().run { listOf(canControl, isBuffering, group) } shouldBe listOf(true, true, emptyList<UserId>())
                send(id, """{"type":"pause"}""") shouldBe HttpStatusCode.OK
                device.await<DeviceEvent.Command>().command shouldBe PlayerCommand.Pause
                send(id, """{"type":"resume"}""") shouldBe HttpStatusCode.OK
                device.await<DeviceEvent.Command>().command shouldBe PlayerCommand.Play
                send(id, json.encodeToString<SessionCommand>(SessionCommand.Message("Dinner is ready"))) shouldBe HttpStatusCode.OK
                device.await<DeviceEvent.Notice>().text shouldBe "Dinner is ready"

                val tooLong = "x".repeat(201)
                listOf(
                    """{"type":"message","text":"$tooLong"}""",
                    """{"type":"message","text":"  "}""",
                    """{"type":"dance"}""",
                    "",
                ).forEach {
                    send(id, it) shouldBe HttpStatusCode.UnprocessableEntity
                }
                send("unknown", """{"type":"pause"}""") shouldBe HttpStatusCode.NotFound
                send(id, """{"type":"pause"}""", user = "anna") shouldBe HttpStatusCode.Forbidden
                hub.disconnect(device)
                send(id, """{"type":"pause"}""") shouldBe HttpStatusCode.Conflict
            }
        }

        test("a group pauses together") {
            withServer {
                val session = start("anna")
                val anna = connect("anna", session.token)
                val ben = connect("bert", null)
                hub.handle(anna, DeviceRequest.CreateGroup(FILE, 1.minutes))
                val group = anna.await<DeviceEvent.GroupChanged> { it.group != null }.group!!
                hub.handle(ben, DeviceRequest.JoinGroup(group.id))
                sessions().single().group shouldBe listOf(UserId("anna"), UserId("bert"))
                json.decodeFromString<PlaybackSessions>(get("admin/playback-sessions").second).users.keys shouldBe
                    setOf(UserId("anna"), UserId("bert"))
                send(session.id.value, """{"type":"pause"}""") shouldBe HttpStatusCode.OK
                ben.await<DeviceEvent.Notice>().text shouldBe "An administrator paused"
            }
        }

        test("the graph goes on when a stream is replaced") {
            withServer {
                val first = start("anna")
                get("admin/playback-sessions/${first.id}/graph", user = "anna").first shouldBe HttpStatusCode.Forbidden
                first.activity.addSent(1000)
                val second = start("anna", replaces = first.token)
                sessions().single().replaces shouldBe first.id
                second.activity shouldBe first.activity
                second.startedAt shouldBe first.startedAt
                get("admin/playback-sessions/${first.id}/graph").first shouldBe HttpStatusCode.NotFound
                val (status, body) = get("admin/playback-sessions/${second.id}/graph")
                status shouldBe HttpStatusCode.OK
                json.decodeFromString<SessionGraph>(body).interval shouldBe 5.seconds
                get("stream/link/direct/video.mkv?token=${second.token}").second shouldBe "video"
            }
        }

        test("an administrator tells why a stream was stopped") {
            withServer {
                val session = start("anna")
                stop(session.id.value, "x".repeat(201)) shouldBe HttpStatusCode.UnprocessableEntity
                stop(session.id.value, "Back at eight") shouldBe HttpStatusCode.OK
                session.endMessage shouldBe "Back at eight"
                val own = start("anna")
                stop(own.id.value, "Hello", user = "anna") shouldBe HttpStatusCode.OK
                own.endMessage.shouldBeNull()
            }
        }

        test("the player gets a long message as a whole") {
            withServer {
                val client = test.createClient { install(ClientWebSockets) }
                // Two bytes for each of them, and more than a closed socket has room for.
                val message = "ä".repeat(199) + "!"
                val socket = client.webSocketSession("/ws/stream/link/state")
                socket.send("anna")
                socket.send(json.encodeToString(PlaybackRequest(capabilities = ClientCapabilities(direct = listOf(FORMAT)))))
                socket.incoming.receive()
                stop(sessions().single().id.value, message) shouldBe HttpStatusCode.OK
                val texts = mutableListOf<String>()
                for (frame in socket.incoming) texts += (frame as Frame.Text).readText()
                json.decodeFromString<Map<String, String>>(texts.last { END_MESSAGE in it }) shouldBe mapOf(END_MESSAGE to message)
                val reason = socket.closeReason.await().shouldNotBeNull()
                reason.knownReason shouldBe CloseReason.Codes.GOING_AWAY
                reason.message shouldBe "ä".repeat(60) + "…"
            }
        }
    })
