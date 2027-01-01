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
import anystream.data.NextDownloadQueries
import anystream.data.UserLogin
import anystream.data.UserSession
import anystream.db.DownloadConversionOrder
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.SessionsDao
import anystream.db.TestLibrary
import anystream.db.TitleTracks
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.jobs.DownloadConversions
import anystream.jobs.PreviewStore
import anystream.json
import anystream.models.AudioFormat
import anystream.models.AudioTrack
import anystream.models.ClientCapabilities
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlayableFormat
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.VideoFormat
import anystream.models.VideoQuality
import anystream.models.api.DownloadCheck
import anystream.models.api.DownloadChecksRequest
import anystream.models.api.DownloadConversion
import anystream.models.api.DownloadExtras
import anystream.models.api.DownloadInfo
import anystream.models.api.DownloadInfoRequest
import anystream.models.api.DownloadTracksRequest
import anystream.models.api.NextDownloads
import anystream.service.acquisition.SentFiles
import anystream.service.stats.ServerTrafficMeter
import anystream.service.stats.TrafficMeter
import anystream.service.stream.DownloadProvider
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.MusicListenRecorder
import anystream.service.stream.PlaybackRecorder
import anystream.service.stream.StreamLimits
import anystream.service.stream.StreamService
import anystream.service.stream.StreamServiceQueries
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.downloads.DownloadConversionFiles
import anystream.service.stream.subtitle.SubtitleExtractor
import anystream.util.DEVICE_ONLY
import anystream.util.SqlSessionStorage
import anystream.util.headerOrQuery
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.session
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.sessions.Sessions
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.Socket
import java.nio.file.FileSystems
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation

private const val CONTENT = "0123456789"

/** Larger than everything the sockets can buffer. */
private const val LARGE_SIZE = 64 * 1024 * 1024L

/** On a real server, since it matters when a response ends. */
class DownloadRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val sessions by bindForTest({ SqlSessionStorage(SessionsDao(db), CoroutineScope(EmptyCoroutineContext)) })
        val permissions = setOf(Permission.ViewCollection)
        val playsOriginal = ClientCapabilities(direct = listOf(PlayableFormat(setOf("mkv"), audio = listOf(AudioFormat("aac")))))
        val playsHevc =
            ClientCapabilities(direct = listOf(PlayableFormat(setOf("mkv"), listOf(VideoFormat("hevc")), listOf(AudioFormat("aac")))))
        val image = SubtitleTrack(id = "embedded:3", language = "eng", codec = "hdmv_pgs_subtitle", isImage = true)

        val english = AudioTrack(1, "aac", language = "eng")

        class TestServer(
            val file: File,
            val port: Int,
            val client: HttpClient,
            val user: UserId,
            val session: String,
            val previews: PreviewStore,
        ) {
            var markers = emptyList<MediaMarker>()
            var access = ContentAccess.All
            var path: String = file.path
            var limits = UserStreamLimits()
            var video: MediaInfo.VideoTrack? = null
            var conversion = DownloadConversion(DownloadConversion.State.QUEUED)
            val orders = mutableListOf<DownloadConversionOrder>()
            val titleTracks = mutableListOf<TitleTracks>()

            suspend fun rememberTracks(
                version: String,
                tracks: TrackChoice,
                user: UserId = this.user,
            ): HttpStatusCode =
                client
                    .put("http://127.0.0.1:$port/api/downloads/link/tracks") {
                        header(UserSession.KEY, session)
                        contentType(ContentType.Application.Json)
                        setBody(DownloadTracksRequest(user, version, tracks))
                    }.status

            suspend fun get(
                path: String,
                vararg headers: Pair<String, String>,
            ): HttpResponse =
                client.get("http://127.0.0.1:$port$path") {
                    header(UserSession.KEY, session)
                    headers.forEach { (name, value) -> header(name, value) }
                }

            suspend fun requestInfo(
                capabilities: ClientCapabilities = playsOriginal,
                user: UserId = this.user,
                quality: VideoQuality? = null,
                order: String? = null,
            ): HttpResponse =
                client.post("http://127.0.0.1:$port/api/downloads/link") {
                    header(UserSession.KEY, session)
                    contentType(ContentType.Application.Json)
                    setBody(DownloadInfoRequest(user, capabilities, quality, order))
                }

            suspend fun check(): DownloadCheck =
                client
                    .post("http://127.0.0.1:$port/api/downloads/check") {
                        header(UserSession.KEY, session)
                        contentType(ContentType.Application.Json)
                        setBody(DownloadChecksRequest(user, listOf(MediaLinkId("link"))))
                    }.body<List<DownloadCheck>>()
                    .single()
        }

        suspend fun withServer(
            size: Long? = null,
            block: suspend TestServer.() -> Unit,
        ) {
            val user = library.addUser("user")
            val login = UserLogin(checkNotNull(UserDao(db).fetchUser(user)), permissions)
            val session = checkNotNull(sessions.create(login, device = null)).value
            val file = tempdir().resolve("movie.mkv")
            if (size == null) file.writeText(CONTENT) else RandomAccessFile(file, "rw").use { it.setLength(size) }
            val subtitleFile = file.resolveSibling("movie.en.srt")
            subtitleFile.writeText("1\n00:00:01,000 --> 00:00:02,000\nHello\n")
            lateinit var test: TestServer
            val mediaLink = mockk<MediaLink> {
                every { id } returns MediaLinkId("link")
                every { filePath } answers { test.path }
                every { descriptor } returns Descriptor.VIDEO
                every { metadataId } returns MetadataId("movie")
                every { rootMetadataId } returns null
                every { mediaKind } returns MediaKind.MOVIE
            }
            val subtitleLink = mockk<MediaLink> {
                every { id } returns MediaLinkId("subtitle")
                every { descriptor } returns Descriptor.SUBTITLE
                every { filePath } returns subtitleFile.path
            }
            val queries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { fetchAccess(any(), any()) } answers { test.access }
                coEvery { fetchMediaLink(any(), any()) } answers { mediaLink.takeUnless { test.access.isLimited } }
                coEvery { fetchMediaLinksById(any(), any()) } answers { listOf(mediaLink).filterNot { test.access.isLimited } }
                coEvery { fetchRelatedFiles(any(), any()) } returns listOf(subtitleLink)
                coEvery { fetchAllRelatedFiles(any(), any()) } returns mapOf(MediaLinkId("link") to listOf(subtitleLink))
                coEvery { fetchDetectedMarkers(any(), any()) } answers { test.markers }
                coEvery { fetchDetectedMarkers(any()) } answers { mapOf(MediaLinkId("link") to test.markers) }
                coEvery { fetchDownloadedSubtitles(any<MediaLinkId>()) } returns emptyMap()
                coEvery { fetchDownloadedSubtitles(any<Collection<MediaLinkId>>()) } returns emptyMap()
                coEvery { fetchLimits(any(), any()) } answers { StreamLimits(user, test.limits) }
                coEvery { fetchTrackPreferences(any()) } returns TrackPreferences()
                coEvery { fetchTitleTracks(any(), any()) } returns TitleTracks()
                coEvery { saveTitleTracks(user, MetadataId("movie"), any()) } answers { test.titleTracks += thirdArg<TitleTracks>() }
            }
            val audio = MediaInfo.AudioTrack(0, "aac")
            val probe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } answers {
                    MediaInfo(
                        formats = setOf("matroska"),
                        runtime = 10.minutes,
                        video = test.video,
                        audio = audio,
                        container = "mkv",
                        subtitleTracks = listOf(image),
                        audioTracks = listOf(AudioTrack(0, "aac", language = "deu"), english),
                    )
                }
            }
            val convertedFiles = DownloadConversionFiles(tempdir().toPath())
            convertedFiles.prepareWork()
            convertedFiles.find(7).writeText("converted")
            val conversions = mockk<DownloadConversions> {
                coEvery { order(any(), any(), any(), any(), any()) } answers {
                    DownloadConversionOrder(7, user, arg<String>(1), MediaLinkId("link"), arg<String>(3), arg<VideoQuality>(4))
                        .also { test.orders += it }
                }
                coEvery { find(any(), any()) } answers { test.orders.find { it.orderId == secondArg<String>() } }
                coEvery { delete(any(), any()) } answers { test.orders.removeIf { it.orderId == secondArg<String>() } }
                coEvery { findFile(7, any(), any()) } answers { if (test.orders.isEmpty()) null else convertedFiles.open(7) }
                every { describe(any()) } answers { test.conversion }
            }
            val extractor = SubtitleExtractor(tempdir().toPath()) { error("Nothing to extract") }
            val fs = FileSystems.getDefault()
            val service = StreamService(
                queries,
                probe,
                TranscodeSessionManager { error("Nothing to convert") },
                extractor,
                PlaybackRecorder(mockk(relaxed = true)),
                MusicListenRecorder(mockk(relaxed = true)),
                tempdir().toPath(),
                fs,
            )
            val previews = PreviewStore(tempdir().toPath())
            val sentFiles = SentFiles()
            val server = embeddedServer(Netty, configure = { configureEngine("127.0.0.1", 0) }) {
                install(TrafficMeter) { meter = ServerTrafficMeter() }
                install(ContentNegotiation) { json(json) }
                install(ConditionalHeaders)
                install(PartialContent)
                install(Authentication) {
                    session<UserSession>(DEVICE_ONLY) {
                        challenge { call.respond(HttpStatusCode.Unauthorized) }
                        validate { it }
                    }
                }
                install(Sessions) {
                    headerOrQuery(UserSession.KEY, sessions, SqlSessionStorage.Serializer) { error("Not created here") }
                }
                install(PermissionAuthorization) {
                    global(Permission.Global)
                    extract { (it as UserSession).permissions }
                }
                val downloads = DownloadProvider(queries, service, probe, extractor, fs)
                val nextDownloads = NextDownloadQueries(MetadataDao(db), MediaLinkDao(db), WatchedMediaDao(db))
                routing {
                    route("/api") {
                        DownloadRoutes(downloads, conversions, nextDownloads, UserAccessDao(db), sessions, previews, sentFiles).init(this)
                    }
                }
            }.start()
            try {
                val port = server.engine
                    .resolvedConnectors()
                    .single()
                    .port
                HttpClient(CIO) { install(ClientContentNegotiation) { json(json) } }.use { client ->
                    test = TestServer(file, port, client, user, session, previews)
                    test.block()
                }
            } finally {
                server.stop()
            }
        }

        test("the information leads to the file and all of its subtitles") {
            withServer {
                val info = requestInfo().body<DownloadInfo>()
                info.size shouldBe CONTENT.length
                info.runtime shouldBe 10.minutes
                info.source.mimeType shouldBe "video/x-matroska"
                info.source.url shouldNotContain session
                get(info.source.url).run {
                    status shouldBe HttpStatusCode.OK
                    bodyAsText() shouldBe CONTENT
                }
                get(info.source.url, HttpHeaders.Range to "bytes=7-").run {
                    status shouldBe HttpStatusCode.PartialContent
                    bodyAsText() shouldBe "789"
                }
                val (embedded, external) = info.source.subtitleTracks
                embedded shouldBe image
                get(external.url!!)
                    .body<SubtitleCues>()
                    .cues
                    .single()
                    .start shouldBe 1.seconds
                get("/api/downloads/link/subtitles/${image.id}").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a file that the device can't play or that should be smaller is converted") {
            withServer {
                video = MediaInfo.VideoTrack(index = 0, codec = "hevc", width = 1920, height = 1080, hasBFrames = false)
                requestInfo().status shouldBe HttpStatusCode.UnprocessableEntity
                val small = VideoQuality(480, 1_500_000)
                val info = requestInfo(quality = small, order = "order").body<DownloadInfo>()
                info.convertedFrom shouldBe check().version
                info.conversion?.state shouldBe DownloadConversion.State.QUEUED
                info.source.run { listOf(mimeType, audioTracks.size, subtitleTracks.size) } shouldBe listOf("video/mp4", 2, 1)
                orders.single().run { listOf(orderId, quality) } shouldBe listOf("order", small)

                conversion = DownloadConversion(DownloadConversion.State.READY, progress = 1f, size = 9)
                get("/api/downloads/link/orders/order").body<DownloadConversion>() shouldBe conversion
                get(info.source.url, HttpHeaders.Range to "bytes=3-").bodyAsText() shouldBe "verted"
                access = ContentAccess(maxAge = 6)
                get(info.source.url).status shouldBe HttpStatusCode.NotFound
                access = ContentAccess.All

                val other = "http://127.0.0.1:$port/api/downloads/other/orders/order"
                client.delete(other) { header(UserSession.KEY, session) }.status shouldBe HttpStatusCode.NotFound
                orders.size shouldBe 1
                val url = "http://127.0.0.1:$port/api/downloads/link/orders/order"
                client.delete(url) { header(UserSession.KEY, session) }.status shouldBe HttpStatusCode.NoContent
                client.delete(url) { header(UserSession.KEY, session) }.status shouldBe HttpStatusCode.NotFound
                get(info.source.url).status shouldBe HttpStatusCode.Conflict
                get("/api/downloads/link/orders/order").status shouldBe HttpStatusCode.NotFound

                requestInfo(order = "large").status shouldBe HttpStatusCode.OK
                orders.single().quality shouldBe VideoQuality(1080, 8_000_000)
                limits = UserStreamLimits(maxBitrate = 2_000_000)
                requestInfo(order = "limited").status shouldBe HttpStatusCode.OK
                orders.last().quality.bitrate shouldBe 2_000_000
                limits = UserStreamLimits(allowsEncoding = false)
                requestInfo(order = "forbidden").status shouldBe HttpStatusCode.UnprocessableEntity
                orders.size shouldBe 2
            }
        }

        test("an order with an id that is too long doesn't get the original instead") {
            withServer {
                video = MediaInfo.VideoTrack(index = 0, codec = "hevc", width = 1920, height = 1080, hasBFrames = false)
                val small = VideoQuality(480, 1_500_000)
                // Without an order.
                requestInfo(playsHevc, quality = small).body<DownloadInfo>().convertedFrom shouldBe null
                requestInfo(playsHevc, quality = small, order = "o".repeat(101)).status shouldBe HttpStatusCode.UnprocessableEntity
                orders.size shouldBe 0
                requestInfo(playsHevc, quality = small, order = "o".repeat(100)).body<DownloadInfo>().convertedFrom shouldNotBe null
                orders.size shouldBe 1
            }
        }

        test("the next episodes that a device keeps are those after the one watched last") {
            withServer {
                val show = library.addShow("show", mapOf(1 to 4))
                WatchedMediaDao(db).markWatched(user, MetadataId("show-s1e1"))
                val next = get("/api/downloads/shows/$show?user=$user&count=2").body<NextDownloads>()
                next.files.map { file -> file.episodes.map { it.number } } shouldBe listOf(listOf(2), listOf(3))
                get("/api/downloads/shows/$show?user=$user&count=1000").status shouldBe HttpStatusCode.UnprocessableEntity
                get("/api/downloads/shows/unknown?user=$user&count=2").status shouldBe HttpStatusCode.NotFound
                get("/api/downloads/shows/$show?user=other&count=2").status shouldBe HttpStatusCode.Conflict
            }
        }

        test("tracks that were chosen in a download are remembered for the title") {
            withServer {
                val info = requestInfo().body<DownloadInfo>()
                val choice = TrackChoice(audioTrack = english.index, subtitleTrack = TrackChoice.NO_SUBTITLES)
                rememberTracks(info.version, choice) shouldBe HttpStatusCode.NoContent
                titleTracks shouldBe listOf(TitleTracks(audio = english, hidesSubtitles = true))

                rememberTracks(info.version, choice, user = UserId("other")) shouldBe HttpStatusCode.Conflict
                file.writeText(CONTENT + CONTENT)
                rememberTracks(info.version, choice) shouldBe HttpStatusCode.NotFound
                access = ContentAccess(maxAge = 6)
                rememberTracks(info.version, choice) shouldBe HttpStatusCode.NotFound
                titleTracks.size shouldBe 1
            }
        }

        test("other users, devices and files are refused") {
            withServer {
                requestInfo(user = UserId("other")).status shouldBe HttpStatusCode.Conflict
                requestInfo(ClientCapabilities()).status shouldBe HttpStatusCode.UnprocessableEntity
                client.get("http://127.0.0.1:$port/api/downloads/link/file").status shouldBe HttpStatusCode.Unauthorized
                val url = requestInfo().body<DownloadInfo>().source.url
                access = ContentAccess(maxAge = 6)
                requestInfo().status shouldBe HttpStatusCode.NotFound
                get(url).status shouldBe HttpStatusCode.NotFound
                check().isAllowed shouldBe false
            }
        }

        test("the folder of a disc is refused") {
            withServer {
                path = file.resolveSibling("BDMV").apply { mkdir() }.path
                video = MediaInfo.VideoTrack(index = 0, codec = "h264", width = 1920, height = 1080, hasBFrames = false)
                requestInfo(order = "disc").status shouldBe HttpStatusCode.UnprocessableEntity
                orders.size shouldBe 0
                get("/api/downloads/link/file").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a device learns what was found after its download") {
            withServer {
                val info = requestInfo().body<DownloadInfo>()
                info.source.previewsUrl shouldBe null
                check().extras shouldBe info.extras

                markers = listOf(MediaMarker(MediaMarkerType.INTRO, 1.minutes, 2.minutes))
                val marked = check().extras
                marked shouldNotBe info.extras
                previews.prepare(MediaLinkId("link")).writeText("pictures")
                previews.finish(MediaLinkId("link"), info.version, isSuccessful = true)
                check().extras shouldNotBe marked

                val extras = get("/api/downloads/link/extras").body<DownloadExtras>()
                extras.version shouldBe info.version
                extras.revision shouldBe check().extras
                extras.markers shouldBe markers
                extras.subtitleTracks shouldBe info.source.subtitleTracks
                extras.previewsUrl shouldBe "/api/image/previews/link"
                requestInfo().body<DownloadInfo>().run { listOf(this.extras, source.previewsUrl) } shouldBe
                    listOf(extras.revision, extras.previewsUrl)

                access = ContentAccess(maxAge = 6)
                get("/api/downloads/link/extras").status shouldBe HttpStatusCode.NotFound
                access = ContentAccess.All
                // The pictures are those of the old file.
                file.writeText(CONTENT + CONTENT)
                get("/api/downloads/link/extras").body<DownloadExtras>().previewsUrl shouldBe null
                file.delete()
                get("/api/downloads/link/extras").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a file that was replaced is not mixed with the old one") {
            withServer {
                val info = requestInfo().body<DownloadInfo>()
                check().version shouldBe info.version
                file.writeText(CONTENT + CONTENT)
                get(info.source.url, HttpHeaders.Range to "bytes=5-").status shouldBe HttpStatusCode.Conflict
                val replaced = requestInfo().body<DownloadInfo>()
                check().version shouldBe replaced.version
                get(replaced.source.url).bodyAsText() shouldBe CONTENT + CONTENT
                file.delete()
                get(replaced.source.url).status shouldBe HttpStatusCode.NotFound
                check() shouldBe DownloadCheck(MediaLinkId("link"), isAllowed = true)
            }
        }

        listOf<Triple<String, Boolean, suspend TestServer.() -> Unit>>(
            Triple("goes on while the device is slow", false) {},
            Triple("ends when the user may no longer see it", true) { access = ContentAccess(maxAge = 6) },
            Triple("ends when the user is signed out", true) { sessions.invalidate(session) },
        ).forEach { (name, ends, change) ->
            test("a download $name") {
                withServer(size = LARGE_SIZE) {
                    val url = requestInfo().body<DownloadInfo>().source.url
                    withContext(IO) {
                        Socket("127.0.0.1", port).use { socket ->
                            socket.soTimeout = 30_000
                            val headers = listOf("Host: localhost", "${UserSession.KEY}: $session", "Connection: close")
                            val request = (listOf("GET $url HTTP/1.1") + headers).joinToString("\r\n", postfix = "\r\n\r\n")
                            socket.getOutputStream().write(request.toByteArray())
                            val input = socket.getInputStream()
                            input.readNBytes(1024).decodeToString() shouldStartWith "HTTP/1.1 200"
                            change()
                            // Reads slowly, like a device with a bad connection.
                            Thread.sleep(12_000)
                            var received = 0L
                            try {
                                val buffer = ByteArray(64 * 1024)
                                while (true) received += input.read(buffer).takeIf { it >= 0 } ?: break
                            } catch (_: IOException) {
                                // The connection may also be reset.
                            }
                            (received < LARGE_SIZE / 2) shouldBe ends
                        }
                    }
                }
            }
        }
    })
