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
import anystream.data.UserLogin
import anystream.data.UserSession
import anystream.db.MediaLinkDao
import anystream.db.SessionsDao
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.bindTestDatabase
import anystream.json
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.api.FileDownloadResponse
import anystream.service.acquisition.SentFiles
import anystream.service.files.FileDownloadLinks
import anystream.util.SqlSessionStorage
import anystream.util.headerOrQuery
import anystream.util.users
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldNotBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.sessions.Sessions
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.FileSystems
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation

/** Larger than everything the sockets can buffer. */
private const val LARGE_SIZE = 64 * 1024 * 1024L
private const val CONTENT = "0123456789"
private const val NAME = "Amélie \"1\" (2001).mkv"

class FileDownloadRoutesTest :
    FunSpec({
        val db by bindTestDatabase()

        class TestServer(
            val client: HttpClient,
            val port: Int,
            val sessions: SqlSessionStorage,
            val file: File,
            val id: MediaLinkId,
            val admin: String,
            val viewer: String,
        ) {
            var now = Clock.System.now()

            suspend fun create(
                session: String?,
                id: MediaLinkId = this.id,
            ): HttpResponse =
                client.post("http://127.0.0.1:$port/api/medialink/$id/download") {
                    if (session !=
                        null
                    ) {
                        header(UserSession.KEY, session)
                    }
                }

            suspend fun createPath(): String = create(admin).body<FileDownloadResponse>().path

            suspend fun get(
                path: String,
                vararg headers: Pair<String, String>,
            ): HttpResponse = client.get("http://127.0.0.1:$port$path") { headers.forEach { (name, value) -> header(name, value) } }
        }

        suspend fun run(block: suspend TestServer.() -> Unit) {
            val library = TestLibrary(db)
            val sessions = SqlSessionStorage(SessionsDao(db), CoroutineScope(EmptyCoroutineContext))

            suspend fun signIn(
                name: String,
                permission: Permission,
            ): String {
                val user = checkNotNull(UserDao(db).fetchUser(library.addUser(name)))
                return checkNotNull(sessions.create(UserLogin(user, setOf(permission)), device = null)).value
            }
            val file = tempdir().resolve(NAME).apply { writeText(CONTENT) }
            val id = library.addFile(library.addMovie("movie"))
            db.execute("UPDATE media_link SET file_path = ? WHERE id = ?", file.path, id.value)
            lateinit var test: TestServer
            val clock = object : Clock {
                override fun now() = test.now
            }
            val links = MediaLinkDao(db)
            val access = UserAccessDao(db)
            // A real one, since it matters when a response ends.
            val server = embeddedServer(Netty, configure = { configureEngine("127.0.0.1", 0) }) {
                install(ContentNegotiation) { json(json) }
                install(ConditionalHeaders)
                install(PartialContent)
                install(Sessions) {
                    headerOrQuery(UserSession.KEY, sessions, SqlSessionStorage.Serializer) { error("Not created here") }
                }
                install(Authentication) { users(mockk(), sessions) }
                install(PermissionAuthorization) {
                    global(Permission.Global)
                    extract { (it as UserSession).permissions }
                }
                routing {
                    route("/api") {
                        MediaLinkRoutes(
                            libraryReader = mockk(),
                            coordinator = mockk(),
                            mediaLinkDao = links,
                            scanner = mockk(),
                            queries = mockk(),
                            previewScheduler = mockk(),
                            userAccessDao = access,
                            downloadLinks = FileDownloadLinks(links, access, sessions, clock),
                            sentFiles = SentFiles(),
                            fs = FileSystems.getDefault(),
                        ).init(this)
                    }
                }
            }.start()
            try {
                val port = server.engine
                    .resolvedConnectors()
                    .single()
                    .port
                HttpClient(CIO) { install(ClientContentNegotiation) { json(json) } }.use { client ->
                    test = TestServer(
                        client = client,
                        port = port,
                        sessions = sessions,
                        file = file,
                        id = id,
                        admin = signIn("admin", Permission.Global),
                        viewer = signIn("viewer", Permission.ManageCollection),
                    )
                    test.block()
                }
            } finally {
                server.stop()
            }
        }

        test("a browser downloads the file under its name without a session, also the rest of it") {
            run {
                val path = createPath()
                path shouldNotContain admin
                get(path).run {
                    status shouldBe HttpStatusCode.OK
                    bodyAsText() shouldBe CONTENT
                    contentType() shouldBe ContentType.Application.OctetStream
                    headers[HttpHeaders.CacheControl] shouldBe "private, no-store"
                    val disposition = ContentDisposition.parse(headers[HttpHeaders.ContentDisposition].orEmpty())
                    disposition.disposition shouldBe "attachment"
                    disposition.parameter(ContentDisposition.Parameters.FileNameAsterisk) shouldBe
                        "utf-8''Am%C3%A9lie%20%221%22%20%282001%29.mkv"
                    val rest = get(path, HttpHeaders.Range to "bytes=7-", HttpHeaders.IfRange to headers[HttpHeaders.ETag].orEmpty())
                    rest.status shouldBe HttpStatusCode.PartialContent
                    rest.bodyAsText() shouldBe "789"
                }
                file.readText() shouldBe CONTENT
            }
        }

        test("only administrators get a link, and only for a file that is there") {
            run {
                create(session = null).status shouldBe HttpStatusCode.Unauthorized
                create(viewer).status shouldBe HttpStatusCode.Forbidden
                create(admin, MediaLinkId("unknown")).status shouldBe HttpStatusCode.NotFound
                get("/api/medialink/downloads/unknown").status shouldBe HttpStatusCode.NotFound
                val path = createPath()
                file.delete()
                create(admin).status shouldBe HttpStatusCode.NotFound
                get(path).status shouldBe HttpStatusCode.NotFound
                // Like the folder of a disc.
                file.mkdir()
                create(admin).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a link ends after a day and with the session") {
            run {
                val old = createPath()
                now += 23.hours
                get(old).status shouldBe HttpStatusCode.OK
                now += 1.days
                get(old).status shouldBe HttpStatusCode.NotFound
                val path = createPath()
                get(path).status shouldBe HttpStatusCode.OK
                sessions.invalidate(admin)
                get(path).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("signing out ends a download that is running") {
            run {
                RandomAccessFile(file, "rw").use { it.setLength(LARGE_SIZE) }
                val path = createPath()
                withContext(IO) {
                    Socket("127.0.0.1", port).use { socket ->
                        // Longer than it takes to notice.
                        socket.soTimeout = 20_000
                        socket.getOutputStream().write(
                            "GET $path HTTP/1.1\r\nHost: localhost\r\nConnection: keep-alive\r\n\r\n".toByteArray(),
                        )
                        val input = socket.getInputStream()
                        input.readNBytes(1024).decodeToString() shouldStartWith "HTTP/1.1 200"
                        sessions.invalidate(admin)
                        delay(ACCESS_CHECK_INTERVAL + 1.seconds)
                        shouldThrow<IOException> { input.skipNBytes(LARGE_SIZE) }.shouldNotBeInstanceOf<SocketTimeoutException>()
                    }
                }
            }
        }
    })
