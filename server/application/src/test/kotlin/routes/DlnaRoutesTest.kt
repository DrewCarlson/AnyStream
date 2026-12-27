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

import anystream.config.AnyStreamConfig
import anystream.configureEngine
import anystream.db.DownloadedSubtitleDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlayableTitlesDao
import anystream.db.PreparedVersionDao
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.TitleTracks
import anystream.db.TrackPreferencesDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.UserLimitsDao
import anystream.db.bindTestDatabase
import anystream.db.createUserObject
import anystream.metadata.core.MetadataImageStore
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.PlaybackMethod
import anystream.models.PlaybackRequest
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.service.dlna.DlnaDevice
import anystream.service.dlna.DlnaLibrary
import anystream.service.dlna.DlnaSettings
import anystream.service.dlna.DlnaStreams
import anystream.service.dlna.DlnaViewer
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.MusicListenRecorder
import anystream.service.stream.PlaybackRecorder
import anystream.service.stream.SegmentEncoder
import anystream.service.stream.StreamLimits
import anystream.service.stream.StreamService
import anystream.service.stream.StreamServiceQueries
import anystream.service.stream.TranscodeSessionManager
import anystream.settings.ServerSettings
import anystream.util.HomeNetwork
import anystream.util.TrustedProxies
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jooq.DSLContext
import java.nio.file.FileSystems
import kotlin.io.path.writeBytes
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val CONTENT = "0123456789"

/** On a real server, since the address of the TV and the ranges matter. */
class DlnaRoutesTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()

        class TestServer(
            val file: MediaLinkId,
            val streams: DlnaStreams,
            val service: StreamService,
            val url: String,
            private val client: HttpClient,
        ) {
            suspend fun request(
                path: String,
                vararg headers: Pair<String, String>,
                method: HttpMethod = HttpMethod.Get,
                body: String = "",
            ): HttpResponse =
                client.request("$url/api/dlna/$path") {
                    this.method = method
                    if (method == HttpMethod.Post) setBody(body)
                    headers.forEach { (name, value) -> header(name, value) }
                }

            suspend fun head(path: String): HttpResponse = client.head("$url/api/dlna/$path")

            suspend fun browse(id: String): HttpResponse =
                request(
                    "content-directory",
                    method = HttpMethod.Post,
                    body = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
                        <u:Browse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1"><ObjectID>$id</ObjectID>
                        <BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter><StartingIndex>0</StartingIndex>
                        <RequestedCount>4294967295</RequestedCount><SortCriteria></SortCriteria></u:Browse></s:Body></s:Envelope>""",
                )

            suspend fun sessions() = service.getPlaybackSessions().sessions
        }

        suspend fun change(
            key: String,
            value: String,
        ) = db.execute("UPDATE setting SET value = ? WHERE key = ?", value, key) shouldBe 1

        suspend fun withServer(
            limits: UserStreamLimits = UserStreamLimits(),
            idleTime: Duration = 1.minutes,
            block: suspend TestServer.() -> Unit,
        ) {
            val video = tempdir().resolve("movie.mkv").apply { writeText(CONTENT) }
            val titles = TestLibrary(db)
            titles.addMovie("alien")
            val mediaLinkDao = MediaLinkDao(db)
            val fileId = mediaLinkDao.all().single().id
            db.execute("UPDATE media_link SET file_path = ?, size_bytes = 10", video.path)
            val link = mediaLinkDao.all().single()
            UserDao(db).insertUser(createUserObject().copy(id = UserId("tv"), username = "tvuser"), setOf(Permission.ViewCollection))

            val settingsDao = SettingsDao(db)
            val settings =
                DlnaSettings(settingsDao, UserDao(db), UserAccessDao(db), UserLimitsDao(db), TrackPreferencesDao(db))
            settingsDao.createSettings(ServerSettings.all)
            change("dlna.user", "tvuser")
            change("dlna.enabled", "true")

            val queries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { fetchPlaybackState(any(), any()) } returns null
                coEvery { fetchMediaLink(any(), any()) } returns link
                coEvery { fetchRelatedFiles(any(), any()) } returns emptyList()
                coEvery { fetchLatestPosition(any(), any(), any()) } returns null
                coEvery { fetchTrackPreferences(any()) } returns TrackPreferences()
                coEvery { fetchTitleTracks(any(), any()) } returns TitleTracks()
                coEvery { fetchLimits(any(), any()) } returns StreamLimits(UserId("tv"), limits)
                coEvery { fetchUsersByIds(any()) } returns emptyList()
                coEvery { fetchMovieById(any()) } returns null
                coEvery { fetchEpisodeById(any()) } returns null
                coEvery { fetchShowById(any()) } returns null
            }
            val probe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns
                    MediaInfo(setOf("matroska"), 12.seconds, null, MediaInfo.AudioTrack(0, "aac"), container = "mkv")
            }
            val encoder = SegmentEncoder { job ->
                for (segment in job.startSegment..job.plan.lastSegment) {
                    val packet = ByteArray(188) { segment.toByte() }
                    packet[0] = 0x47
                    packet[3] = 0x10
                    job.outputDir.resolve("${job.name}-$segment.ts").writeBytes(packet)
                }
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
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val streams = DlnaStreams(service, scope, idleTime)
            val proxies = TrustedProxies(AnyStreamConfig())
            val data = tempdir().toPath()
            val metadataDao = MetadataDao(db)
            val routes = DlnaRoutes(
                settings,
                DlnaDevice(data),
                DlnaLibrary(
                    LibraryDao(db),
                    metadataDao,
                    mediaLinkDao,
                    PlayableTitlesDao(db),
                    PreparedVersionDao(db),
                    DownloadedSubtitleDao(db),
                ),
                streams,
                service,
                metadataDao,
                mediaLinkDao,
                MetadataImageStore(data, db),
                HomeNetwork(settingsDao, proxies),
                proxies,
            )
            val server = embeddedServer(Netty, configure = { configureEngine("127.0.0.1", 0) }) {
                install(AutoHeadResponse)
                install(ConditionalHeaders)
                install(PartialContent)
                routing { route("/api") { routes.init(this) } }
            }.start()
            try {
                val port = server.engine
                    .resolvedConnectors()
                    .single()
                    .port
                HttpClient(CIO).use { client ->
                    TestServer(fileId, streams, service, "http://127.0.0.1:$port", client).block()
                }
            } finally {
                service.stopAll()
                server.stop()
                scope.cancel()
            }
        }

        test("a TV finds a movie and plays the file") {
            withServer {
                request("description.xml").bodyAsText() shouldContain "<controlURL>/api/dlna/content-directory</controlURL>"
                request("content-directory.xml").status shouldBe HttpStatusCode.OK
                request("connection-manager.xml").status shouldBe HttpStatusCode.OK
                val folder = Regex("library-\\w+").find(browse("0").bodyAsText())?.value.shouldNotBeNull()
                val movies = browse(folder)
                movies.status shouldBe HttpStatusCode.OK
                movies.bodyAsText() shouldContain "$url/api/dlna/files/$file/video.mkv"

                val path = "files/$file/video.mkv"
                head(path).run {
                    status shouldBe HttpStatusCode.OK
                    headers[HttpHeaders.ContentLength] shouldBe "10"
                    headers["contentFeatures.dlna.org"].shouldNotBeNull() shouldStartWith "DLNA.ORG_OP=01"
                }
                // Asking for the size is no stream yet.
                sessions().shouldBeEmpty()
                request(path).run {
                    status shouldBe HttpStatusCode.OK
                    headers[HttpHeaders.ContentType] shouldBe "video/x-matroska"
                    headers["transferMode.dlna.org"] shouldBe "Streaming"
                    bodyAsText() shouldBe CONTENT
                }
                request(path, HttpHeaders.Range to "bytes=7-").run {
                    status shouldBe HttpStatusCode.PartialContent
                    headers[HttpHeaders.ContentRange] shouldBe "bytes 7-9/10"
                    bodyAsText() shouldBe "789"
                }
                // All requests are one stream of the user.
                sessions().single().run {
                    method shouldBe PlaybackMethod.DIRECT
                    state.userId shouldBe UserId("tv")
                }
            }
        }

        test("a TV that can't play the file gets a converted stream from any position") {
            withServer {
                val path = "converted/$file/video.ts"
                head(path).headers["contentFeatures.dlna.org"].shouldNotBeNull() shouldStartWith "DLNA.ORG_OP=10;DLNA.ORG_CI=1"
                sessions().shouldBeEmpty()
                val all = request(path)
                all.status shouldBe HttpStatusCode.OK
                all.headers[HttpHeaders.ContentType] shouldBe "video/mpeg"
                all.headers["TimeSeekRange.dlna.org"].shouldBeNull()
                val packets = all.bodyAsBytes().toList().chunked(188)
                packets.map { it[4].toInt() } shouldBe listOf(0, 1)

                val end = request(path, "TimeSeekRange.dlna.org" to "npt=0:00:07.5-")
                end.headers["TimeSeekRange.dlna.org"] shouldBe "npt=6.000-12.000/12.000"
                end
                    .bodyAsBytes()
                    .toList()
                    .chunked(188)
                    .map { it[4].toInt() } shouldBe listOf(1)
                request(path, "TimeSeekRange.dlna.org" to "npt=50-").status shouldBe HttpStatusCode.RequestedRangeNotSatisfiable
                request(path, "TimeSeekRange.dlna.org" to "bytes=1-").status shouldBe HttpStatusCode.BadRequest
                sessions() shouldHaveSize 1
            }
        }

        test("a TV is one stream of the user, which ends when it stops asking") {
            withServer(limits = UserStreamLimits(maxStreams = 1), idleTime = 300.milliseconds) {
                request("files/$file/video.mkv").status shouldBe HttpStatusCode.OK
                // The TV has finished the other one.
                request("converted/$file/video.ts").status shouldBe HttpStatusCode.OK
                sessions().single().method shouldNotBe PlaybackMethod.DIRECT
                eventually(5.seconds) { sessions().shouldBeEmpty() }

                service.startPlayback(file, UserId("tv"), setOf(Permission.ViewCollection), PlaybackRequest(), isAtHome = true)
                request("files/$file/video.mkv").status shouldBe HttpStatusCode.ServiceUnavailable
            }
        }

        test("a TV can play something else before the end of its last request is noticed") {
            withServer(limits = UserStreamLimits(maxStreams = 1)) {
                val permissions = setOf(Permission.ViewCollection)
                val viewer = DlnaViewer(UserId("tv"), permissions, ContentAccess.All, UserStreamLimits(maxStreams = 1), emptyList())
                val isPlaying = CompletableDeferred<Unit>()
                val isGone = CompletableDeferred<Unit>()
                coroutineScope {
                    launch {
                        streams.use("127.0.0.1", viewer, file, isConverted = false) {
                            isPlaying.complete(Unit)
                            isGone.await()
                        }
                    }
                    isPlaying.await()
                    val next = async { request("converted/$file/video.ts").status }
                    delay(300.milliseconds)
                    isGone.complete(Unit)
                    next.await() shouldBe HttpStatusCode.OK
                }
            }
        }

        test("streams end when the user for TVs is another one") {
            withServer {
                request("files/$file/video.mkv").status shouldBe HttpStatusCode.OK
                streams.closeOthers(UserId("tv"))
                sessions() shouldHaveSize 1
                streams.closeOthers(null)
                sessions().shouldBeEmpty()
            }
        }

        test("only devices in the home network get anything, and only while it is turned on") {
            withServer {
                val paths = listOf(
                    "description.xml",
                    "content-directory.xml",
                    "connection-manager.xml",
                    "images/alien.jpg",
                    "subtitles/$file.srt",
                    "files/$file/video.mkv",
                    "converted/$file/video.ts",
                )

                suspend fun expectNothing(vararg headers: Pair<String, String>) {
                    paths.forEach { path ->
                        withClue(path) { request(path, *headers).status shouldBe HttpStatusCode.NotFound }
                    }
                    request("content-directory", *headers, method = HttpMethod.Post, body = "<a/>").status shouldBe HttpStatusCode.NotFound
                }
                expectNothing(HttpHeaders.XForwardedFor to "203.0.113.5")
                // A website that the browser of someone at home shows.
                expectNothing(HttpHeaders.Origin to "https://example.com")
                expectNothing(HttpHeaders.Host to "example.com:8888")
                change("dlna.enabled", "false")
                expectNothing()
                change("dlna.enabled", "true")
                db.execute("DELETE FROM user_permission")
                expectNothing()
                sessions().shouldBeEmpty()
            }
        }

        test("the limits of the user apply to files as well") {
            withServer {
                request("files/$file/video.mkv").status shouldBe HttpStatusCode.OK
                UserAccessDao(db).save(UserId("tv"), ContentAccess(maxAge = 12, allowsUnrated = false)) shouldBe true
                listOf("files/$file/video.mkv", "converted/$file/video.ts", "images/alien.jpg")
                    .forEach { request(it).status shouldBe HttpStatusCode.NotFound }
            }
        }

        test("wrong requests are answered with an error of UPnP") {
            withServer {
                browse("title-other").run {
                    status shouldBe HttpStatusCode.InternalServerError
                    bodyAsText() shouldContain "<errorCode>701</errorCode>"
                }

                suspend fun post(body: String) = request("content-directory", method = HttpMethod.Post, body = body).bodyAsText()
                post("text") shouldContain "<errorCode>402</errorCode>"
                // Too long to be read.
                post(" ".repeat(70_000)) shouldContain "<errorCode>402</errorCode>"
                post("<Envelope><Body><DestroyObject/></Body></Envelope>") shouldContain "<errorCode>401</errorCode>"
            }
        }

        test("positions of TVs are read") {
            parseTimeSeek("npt=335.1-336.1") shouldBe 335.1.seconds
            parseTimeSeek("npt=1:05:35.5-") shouldBe 1.minutes * 65 + 35.5.seconds
            parseTimeSeek("npt=0-") shouldBe ZERO
            listOf("", "npt=", "npt=-5", "npt=now-", "bytes=5-").forEach { parseTimeSeek(it).shouldBeNull() }
        }
    })
