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

import anystream.configureEngine
import anystream.data.UserSession
import anystream.db.TitleTracks
import anystream.json
import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackRequest
import anystream.models.PlaybackSource
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.service.stats.ServerTrafficMeter
import anystream.service.stats.TrafficMeter
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.MusicListenRecorder
import anystream.service.stream.PlaybackRecorder
import anystream.service.stream.PlayerSession
import anystream.service.stream.SegmentEncoder
import anystream.service.stream.StreamLimits
import anystream.service.stream.StreamService
import anystream.service.stream.StreamServiceQueries
import anystream.service.stream.TranscodeSessionManager
import anystream.util.WebsocketAuthorization
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldNotBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.KotlinxWebsocketSerializationConverter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.FileSystems
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

private const val CONTENT = "0123456789"

/** Larger than everything the sockets can buffer. */
private const val LARGE_SIZE = 64 * 1024 * 1024L

/** On a real server, since the connection matters as much as the route. */
class OriginalFileRouteTest :
    FunSpec({
        val link = MediaLinkId("link")
        val user = UserSession(UserId("user"), setOf(Permission.ViewCollection))
        val format = PlayableFormat(setOf("mkv"), audio = listOf(AudioFormat("aac")))
        val playsOriginal = PlaybackRequest(capabilities = ClientCapabilities(direct = listOf(format)))

        class TestServer(
            val file: File,
            val service: StreamService,
            val meter: ServerTrafficMeter,
            val port: Int,
            val client: HttpClient,
        ) {
            suspend fun play(request: PlaybackRequest = playsOriginal) =
                service.startPlayback(link, user.userId, user.permissions, request, isAtHome = true)

            fun path(
                session: PlayerSession,
                mediaLinkId: String = "link",
            ) = "/api/stream/$mediaLinkId/direct/video.mkv?token=${session.token}"

            suspend fun get(
                path: String,
                vararg headers: Pair<String, String>,
            ): HttpResponse =
                client.get("http://127.0.0.1:$port$path") {
                    headers.forEach { (name, value) -> header(name, value) }
                }

            /** Requests the whole file and reads the first kilobyte of the response. */
            suspend fun <T> startReading(
                session: PlayerSession,
                connection: String = "close",
                block: suspend (InputStream) -> T,
            ): T =
                withContext(IO) {
                    Socket("127.0.0.1", port).use { socket ->
                        socket.soTimeout = 10_000
                        val request = "GET ${path(
                            session,
                        )} HTTP/1.1\r\nHost: localhost\r\nRange: bytes=0-\r\nConnection: $connection\r\n\r\n"
                        socket.getOutputStream().write(request.toByteArray())
                        val input = socket.getInputStream()
                        input.readNBytes(1024).decodeToString() shouldStartWith "HTTP/1.1 206"
                        block(input)
                    }
                }
        }

        fun Application.testModule(
            service: StreamService,
            trafficMeter: ServerTrafficMeter,
        ) {
            install(TrafficMeter) { meter = trafficMeter }
            install(ServerWebSockets) { contentConverter = KotlinxWebsocketSerializationConverter(json) }
            install(ContentNegotiation) { json(json) }
            install(AutoHeadResponse)
            install(ConditionalHeaders)
            install(PartialContent)
            install(Authentication) { bearer { authenticate { user } } }
            install(WebsocketAuthorization) { extractUserSession { user } }
            install(PermissionAuthorization) {
                global(Permission.Global)
                extract { (it as UserSession).permissions }
            }
            val routes = StreamRoutes(service, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
            routing { route("/api") { routes.init(this) } }
        }

        suspend fun withServer(
            size: Long? = null,
            block: suspend TestServer.() -> Unit,
        ) {
            val file = tempdir().resolve("movie.mkv")
            if (size == null) file.writeText(CONTENT) else RandomAccessFile(file, "rw").use { it.setLength(size) }
            val mediaLink = mockk<MediaLink> {
                every { id } returns MediaLinkId("link")
                every { filePath } returns file.path
                every { metadataId } returns MetadataId("movie")
                every { rootMetadataId } returns null
                every { mediaKind } returns MediaKind.MOVIE
                every { extraType } returns null
            }
            val queries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { fetchPlaybackState(any(), any()) } returns null
                coEvery { fetchMediaLink(any(), any()) } returns mediaLink
                coEvery { fetchRelatedFiles(any(), any()) } returns emptyList()
                coEvery { fetchLatestPosition(any(), any(), any()) } returns null
                coEvery { fetchTrackPreferences(any()) } returns TrackPreferences()
                coEvery { fetchTitleTracks(any(), any()) } returns TitleTracks()
                coEvery { fetchLimits(any(), any()) } returns StreamLimits(UserId("user"), UserStreamLimits())
            }
            val audio = MediaInfo.AudioTrack(0, "aac")
            val probe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns MediaInfo(setOf("matroska"), 10.minutes, null, audio, container = "mkv")
            }
            val encoder = SegmentEncoder { job ->
                job.outputDir
                    .resolve("link-0.ts")
                    .toFile()
                    .writeText("segment")
                mockk(relaxed = true) { every { isDone } returns true }
            }
            val service = StreamService(
                queries,
                probe,
                TranscodeSessionManager(encoder),
                mockk(relaxed = true),
                PlaybackRecorder(mockk(relaxed = true)),
                MusicListenRecorder(mockk(relaxed = true)),
                tempdir().toPath(),
                FileSystems.getDefault(),
            )
            val meter = ServerTrafficMeter()
            val server = embeddedServer(Netty, configure = { configureEngine("127.0.0.1", 0) }) {
                testModule(service, meter)
            }.start()
            try {
                val port = server.engine
                    .resolvedConnectors()
                    .single()
                    .port
                HttpClient(CIO) { install(ClientWebSockets) }.use { client ->
                    TestServer(file, service, meter, port, client).block()
                }
            } finally {
                service.stopAll()
                server.stop()
            }
        }

        test("ranges of the file can be requested") {
            withServer {
                val path = path(play())
                get(path).run {
                    status shouldBe HttpStatusCode.OK
                    headers[HttpHeaders.ContentType] shouldBe "video/x-matroska"
                    headers[HttpHeaders.AcceptRanges] shouldBe "bytes"
                    headers[HttpHeaders.CacheControl] shouldBe "private, no-store"
                    bodyAsText() shouldBe CONTENT
                }
                mapOf("bytes=2-4" to "234", "bytes=7-" to "789", "bytes=-2" to "89", "bytes=8-100" to "89").forEach { (range, expected) ->
                    get(path, HttpHeaders.Range to range).run {
                        status shouldBe HttpStatusCode.PartialContent
                        bodyAsText() shouldBe expected
                    }
                }
                get(path, HttpHeaders.Range to "bytes=2-4").headers[HttpHeaders.ContentRange] shouldBe "bytes 2-4/10"
                get(path, HttpHeaders.Range to "bytes=20-").status shouldBe HttpStatusCode.RequestedRangeNotSatisfiable
                client.head("http://127.0.0.1:$port$path").run {
                    status shouldBe HttpStatusCode.OK
                    headers[HttpHeaders.ContentLength] shouldBe "10"
                }
            }
        }

        test("a range is only used for the version of the file it was meant for") {
            withServer {
                val path = path(play())
                val etag = get(path).headers[HttpHeaders.ETag]!!
                get(path, HttpHeaders.Range to "bytes=2-4", HttpHeaders.IfRange to etag).bodyAsText() shouldBe "234"
                get(path, HttpHeaders.Range to "bytes=2-4", HttpHeaders.IfRange to "\"other\"").bodyAsText() shouldBe CONTENT
                get(path, HttpHeaders.IfNoneMatch to etag).status shouldBe HttpStatusCode.NotModified
            }
        }

        test("only the session that plays the original file can read it") {
            withServer {
                val session = play()
                val converted = play(PlaybackRequest())
                get("/api/stream/link/direct/video.mkv").status shouldBe HttpStatusCode.Unauthorized
                get("/api/stream/link/direct/video.mkv?token=unknown").status shouldBe HttpStatusCode.NotFound
                get(path(session, mediaLinkId = "other")).status shouldBe HttpStatusCode.NotFound
                converted.method shouldBe PlaybackMethod.HLS_FULL
                get(path(converted)).status shouldBe HttpStatusCode.NotFound

                service.stopSession(session.id.value, user.userId, deleteOutput = true) shouldBe true
                get(path(session)).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a file that was replaced is not served to a player of the old one") {
            withServer {
                val session = play()
                file.writeText(CONTENT + CONTENT)
                get(path(session)).status shouldBe HttpStatusCode.NotFound
                get(path(play())).bodyAsText() shouldBe CONTENT + CONTENT
                file.delete()
                get(path(session)).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a player gets the url of the original file until it disconnects") {
            withServer {
                val socket = client.webSocketSession("ws://127.0.0.1:$port/api/ws/stream/link/state")
                socket.send("token")
                socket.send(json.encodeToString(playsOriginal))
                val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                val source = json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source"))
                source.method shouldBe PlaybackMethod.DIRECT
                source.mimeType shouldBe "video/x-matroska"
                source.url shouldStartWith "/api/stream/link/direct/video.mkv?token="
                get(source.url).bodyAsText() shouldBe CONTENT
                socket.close()
                eventually(5.seconds) { get(source.url).status shouldBe HttpStatusCode.NotFound }
            }
        }

        test("stopping a session ends the response that is being sent") {
            withServer(size = LARGE_SIZE) {
                val session = play()
                startReading(session) { input ->
                    service.stopSession(session.token, user.userId, deleteOutput = true) shouldBe true
                    var received = 0L
                    try {
                        val buffer = ByteArray(64 * 1024)
                        while (true) received += input.read(buffer).takeIf { it >= 0 } ?: break
                    } catch (_: IOException) {
                        // The connection may also be reset.
                    }
                    received shouldBeLessThan LARGE_SIZE / 2
                }
            }
        }

        listOf("leaves", "ends its session").forEach { reason ->
            test("a player that $reason during a response is no error, and the connection is closed") {
                val events = ListAppender<ILoggingEvent>().apply { start() }
                val logger = LoggerFactory.getLogger("io.ktor.server.Application") as Logger
                logger.addAppender(events)
                try {
                    withServer(size = LARGE_SIZE) {
                        val session = play()
                        startReading(session, connection = "keep-alive") { input ->
                            if (reason == "leaves") return@startReading
                            service.stopSession(session.token, user.userId, deleteOutput = true) shouldBe true
                            val end = shouldThrow<IOException> { input.skipNBytes(LARGE_SIZE) }
                            end.shouldNotBeInstanceOf<SocketTimeoutException>()
                        }
                        eventually(5.seconds) { events.list.toList().any { "direct/video.mkv" in it.formattedMessage } shouldBe true }
                    }
                } finally {
                    logger.detachAppender(events)
                }
                events.list
                    .filter { it.level.isGreaterOrEqual(Level.WARN) }
                    .map { it.formattedMessage }
                    .shouldBeEmpty()
            }
        }

        test("a paused player can continue reading") {
            withServer(size = LARGE_SIZE) {
                startReading(play()) { input ->
                    // Longer than the default write timeout of the server.
                    delay(12.seconds)
                    val received = 1024 + input.copyTo(OutputStream.nullOutputStream())
                    (received > LARGE_SIZE) shouldBe true
                }
            }
        }

        test("only the bytes that are sent count as traffic") {
            withServer(size = LARGE_SIZE) {
                val path = path(play())
                client.head("http://127.0.0.1:$port$path")
                meter.totals().sentBytes shouldBe 0
                get(path, HttpHeaders.Range to "bytes=0-99999").bodyAsText()
                eventually(5.seconds) { meter.totals().sentBytes shouldBe 100_000 }

                startReading(play()) {}
                delay(1.seconds)
                meter.totals().sentBytes shouldBeLessThan LARGE_SIZE / 2
            }
        }
    })
