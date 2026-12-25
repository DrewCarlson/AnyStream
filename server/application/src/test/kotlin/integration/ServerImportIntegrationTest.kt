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
package anystream.integration

import anystream.db.TestLibrary
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.tables.references.USER_RATING
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.models.InviteCode
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.CreateUserBody
import anystream.models.api.ImportCount
import anystream.models.api.ImportRequest
import anystream.models.api.ImportServer
import anystream.models.api.ImportServerType
import anystream.models.api.ImportSource
import anystream.models.api.ImportStatus
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.http.headersOf
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

private const val IMPORT = "/api/admin/import"
private const val HOST = "jellyfin.test"
private const val TOKEN = "f00dfacef00dface"

private const val MOVIE = """{"Id":"m1","Name":"Memento","Type":"Movie","RunTimeTicks":60000000000,"ProviderIds":{"Tmdb":"77"},
"UserData":{"Played":true,"Rating":7.5,"PlaybackPositionTicks":0,"LastPlayedDate":"2024-05-01T20:00:00Z"}}"""
private const val UNKNOWN = """{"Id":"m2","Name":"Heat","Type":"Movie","Path":"/movies/Heat.mkv","UserData":{"Played":true}}"""
private const val EPISODE = """{"Id":"e2","Name":"Second","Type":"Episode","SeriesId":"s1","SeriesName":"Dark","ParentIndexNumber":1,
"IndexNumber":2,"RunTimeTicks":60000000000,"UserData":{"PlaybackPositionTicks":6000000000,"LastPlayedDate":"2024-05-02T20:00:00Z"}}"""
private const val SHOW = """{"Id":"s1","Name":"Dark","Type":"Series","ProviderIds":{"Tmdb":"70523"}}"""

private fun findAnswer(request: HttpRequestData): String? {
    return when (request.url.encodedPath) {
        "/System/Info" -> """{"Id":"jf","ServerName":"Living room","Version":"10.10.0"}"""
        "/Users" -> """[{"Id":"u1","Name":"Ann"}]"""
        "/Library/VirtualFolders" -> """[{"Name":"Movies","CollectionType":"movies"}]"""
        "/Playlists/p1/Items" -> """{"Items":[$EPISODE,$MOVIE],"TotalRecordCount":2}"""
        "/Items" -> """{"Items":[${findItems(request.url.parameters)}]}"""
        else -> null
    }
}

private fun findItems(parameters: Parameters): String =
    when {
        parameters["ids"] != null || parameters["isFavorite"] != null -> SHOW
        parameters["includeItemTypes"] == "Playlist" -> """{"Id":"p1","Name":"Evening"}"""
        parameters["filters"] == "IsResumable" -> EPISODE
        else -> "$MOVIE,$UNKNOWN"
    }

private fun MockRequestHandleScope.answer(request: HttpRequestData) =
    findAnswer(request).let { body ->
        respond(
            content = body.orEmpty(),
            status = if (body == null) HttpStatusCode.NotFound else HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
        )
    }

class ServerImportIntegrationTest :
    FunSpec({
        val source = ImportSource(ImportServerType.JELLYFIN, "http://$HOST", TOKEN)

        suspend fun IntegrationTestScope.findStatus(session: String): ImportStatus? {
            val response = client.get(IMPORT) { withSession(session) }
            return if (response.status == HttpStatusCode.NoContent) null else response.body()
        }

        suspend fun IntegrationTestScope.start(
            session: String,
            userId: UserId,
            isPreview: Boolean = false,
        ) = client
            .post(IMPORT) {
                withSession(session)
                contentType(ContentType.Application.Json)
                setBody(ImportRequest(source, mapOf("u1" to userId), isPreview))
            }.status

        suspend fun IntegrationTestScope.importAll(
            session: String,
            userId: UserId,
            isPreview: Boolean = false,
        ): ImportStatus {
            start(session, userId, isPreview) shouldBe HttpStatusCode.Accepted
            return awaitValue("the import") { findStatus(session)?.takeIf { !it.isRunning } }
        }

        test("everything is previewed, imported once, and only from the entered server") {
            val requests = CopyOnWriteArrayList<HttpRequestData>()
            integrationTest(
                httpHandler = { request ->
                    if (request.url.host == HOST) {
                        requests += request
                        answer(request)
                    } else {
                        null
                    }
                },
            ) {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val ann = library.addUser("ann")
                library.addMovie("memento")
                library.addShow("dark", mapOf(1 to 2))
                db.execute("UPDATE metadata SET tmdb_id = 77 WHERE id = 'memento'")
                db.execute("UPDATE metadata SET tmdb_id = 70523 WHERE id = 'dark'")
                findStatus(admin).shouldBeNull()

                val server = client
                    .post("$IMPORT/connect") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(source)
                    }.body<ImportServer>()
                server.users.map { it.name } shouldBe listOf("Ann")

                val new = ImportCount(new = 1)
                val preview = importAll(admin, ann, isPreview = true)
                preview.problem.shouldBeNull()
                preview.users.single().run { listOf(watched, positions, watchlist, playlists, ratings) } shouldBe List(5) { new }
                preview.unmatched.map { it.title to it.fileName } shouldBe listOf("Heat" to "Heat.mkv")
                db.fetchCount(WATCHED_MEDIA) shouldBe 0
                db.fetchCount(USER_LIST_ITEM) shouldBe 0
                db.fetchCount(USER_RATING) shouldBe 0

                val imported = importAll(admin, ann)
                imported.isPreview shouldBe false
                imported.unmatchedCount shouldBe 1
                imported.users.single().run {
                    listOf(watched, positions, watchlist, playlists, ratings) shouldBe List(5) { new }
                }
                db.fetchCount(WATCHED_MEDIA) shouldBe 1
                db.fetchCount(PLAYBACK_STATE) shouldBe 1
                db.selectFrom(USER_RATING).fetch().map { it.rating } shouldBe listOf(8)
                // The show in the watchlist, and two titles in the playlist.
                db.fetchCount(USER_LIST_ITEM) shouldBe 3

                importAll(admin, ann).users.single().run {
                    listOf(watched, positions, watchlist, playlists, ratings) shouldBe List(5) { ImportCount(unchanged = 1) }
                }
                db.fetchCount(USER_LIST_ITEM) shouldBe 3

                requests.all { it.headers[HttpHeaders.Authorization] == "MediaBrowser Token=\"$TOKEN\"" } shouldBe true
                requests.none { TOKEN in it.url.toString() } shouldBe true
                client.get(IMPORT) { withSession(admin) }.bodyAsText() shouldNotContain TOKEN
                client.get("/api/admin/logs") { withSession(admin) }.bodyAsText() shouldNotContain TOKEN
            }
        }

        test("an import can be cancelled, and only one runs at a time") {
            val isReached = CountDownLatch(1)
            val canContinue = CountDownLatch(1)
            integrationTest(
                httpHandler = { request ->
                    if (request.url.encodedPath == "/Items") {
                        isReached.countDown()
                        canContinue.await()
                    }
                    if (request.url.host == HOST) answer(request) else null
                },
            ) {
                val admin = signupAdmin()
                val ann = TestLibrary(db).addUser("ann")
                try {
                    start(admin, ann) shouldBe HttpStatusCode.Accepted
                    awaitValue("the request") { Unit.takeIf { isReached.count == 0L } }
                    findStatus(admin).shouldNotBeNull().isRunning shouldBe true
                    start(admin, ann) shouldBe HttpStatusCode.Conflict
                    client.delete(IMPORT) { withSession(admin) }.status shouldBe HttpStatusCode.OK
                } finally {
                    canContinue.countDown()
                }
                awaitValue("the end") { findStatus(admin)?.takeIf { !it.isRunning } }.isCancelled shouldBe true
                importAll(admin, ann).isCancelled shouldBe false
            }
        }

        test("problems are explained") {
            integrationTest(httpHandler = { respond("", HttpStatusCode.Unauthorized) }) {
                val admin = signupAdmin()
                val ann = TestLibrary(db).addUser("ann")

                suspend fun connect(prepare: HttpRequestBuilder.() -> Unit) =
                    client.post("$IMPORT/connect") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        prepare()
                    }
                connect { setBody(source) }.run {
                    status shouldBe HttpStatusCode.UnprocessableEntity
                    bodyAsText() shouldContain "rejected the token"
                }
                connect { setBody(mapOf("token" to TOKEN)) }.run {
                    status shouldBe HttpStatusCode.UnprocessableEntity
                    bodyAsText() shouldNotContain TOKEN
                }
                start(admin, UserId("nobody")) shouldBe HttpStatusCode.UnprocessableEntity
                importAll(admin, ann).problem.shouldNotBeNull() shouldContain "rejected the token"
            }
        }

        test("only administrators can import") {
            integrationTest {
                val admin = signupAdmin()
                val invite = client
                    .post("/api/users/invite") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(setOf(Permission.ConfigureSystem))
                    }.body<InviteCode>()
                val operator = client
                    .post("/api/users") {
                        contentType(ContentType.Application.Json)
                        setBody(CreateUserBody("operator", "supersecret", invite.secret))
                    }.headers[IntegrationTestScope.SESSION_HEADER]
                    .shouldNotBeNull()
                listOf(
                    HttpMethod.Get to IMPORT,
                    HttpMethod.Post to IMPORT,
                    HttpMethod.Delete to IMPORT,
                    HttpMethod.Post to "$IMPORT/connect",
                ).forEach { (method, path) ->
                    client.request(path) { this.method = method }.status shouldBe HttpStatusCode.Unauthorized
                    client
                        .request(path) {
                            this.method = method
                            withSession(operator)
                        }.status shouldBe HttpStatusCode.Forbidden
                }
            }
        }
    })
