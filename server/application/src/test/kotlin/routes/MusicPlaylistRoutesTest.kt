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
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.MusicPlaylistDao
import anystream.db.PlaylistDao
import anystream.db.PlaylistShareDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.json
import anystream.library.observability.NotificationBus
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.AddToPlaylistResponse
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.Playlist
import anystream.service.PlaylistNotifier
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.mockk
import org.drewcarlson.ktor.permissions.PermissionAuthorization

private const val PATH = "/music/playlists"

class MusicPlaylistRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })

        /** The token of a request is the id of its user, "stranger" may not view the collection. */
        fun withServer(block: suspend HttpClient.() -> Unit) =
            testApplication {
                application {
                    install(ContentNegotiation) { json(json) }
                    install(Authentication) {
                        bearer {
                            authenticate {
                                UserSession(UserId(it.token), if (it.token == "stranger") emptySet() else setOf(Permission.ViewCollection))
                            }
                        }
                    }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    val routes = MusicPlaylistRoutes(
                        playlistDao = MusicPlaylistDao(db, MusicDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db))),
                        userAccessDao = mockk<UserAccessDao> { coEvery { findAccess(any(), any()) } returns ContentAccess.All },
                        playlistNotifier = PlaylistNotifier(PlaylistShareDao(db), NotificationBus()),
                    )
                    routing { routes.init(this) }
                }
                client.block()
            }

        suspend fun HttpClient.send(
            method: HttpMethod,
            path: String,
            body: String? = null,
            user: String = "user",
        ): HttpResponse =
            request("$PATH$path") {
                this.method = method
                bearerAuth(user)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            }

        test("a playlist is made of albums and tracks") {
            library.addUser("user")
            library.addAlbum("a", tracks = 2)
            library.addAlbum("b")
            withServer {
                listOf("{}", """{"name":" "}""", """{"name":"${"a".repeat(101)}"}""").forEach {
                    send(HttpMethod.Post, "", it).status shouldBe HttpStatusCode.UnprocessableEntity
                }
                val id = json
                    .decodeFromString<Playlist>(send(HttpMethod.Post, "", """{"name":" Road trip "}""").bodyAsText())
                    .also { it.name shouldBe "Road trip" }
                    .id

                suspend fun add(title: String) =
                    json.decodeFromString<AddToPlaylistResponse>(send(HttpMethod.Put, "/$id/items/$title").bodyAsText()).added

                suspend fun tracks() =
                    json
                        .decodeFromString<MusicPlaylistResponse>(send(HttpMethod.Get, "/$id").bodyAsText())
                        .tracks
                        .map { it.id.value }
                listOf("a", "b-1", "b").map { add(it) } shouldBe listOf(2, 1, 0)
                send(HttpMethod.Put, "/$id/items/unknown").status shouldBe HttpStatusCode.NotFound
                send(HttpMethod.Put, "/$id/items/b-1/position", """{"before":"a-1"}""").status shouldBe HttpStatusCode.NoContent
                send(HttpMethod.Put, "/$id/items/b-1/position", "[]").status shouldBe HttpStatusCode.UnprocessableEntity
                send(HttpMethod.Delete, "/$id/items/a-1").status shouldBe HttpStatusCode.NoContent
                tracks() shouldBe listOf("b-1", "a-2")

                send(HttpMethod.Put, "/$id", """{"name":"Later"}""").status shouldBe HttpStatusCode.NoContent
                val playlists = json.decodeFromString<List<Playlist>>(send(HttpMethod.Get, "").bodyAsText())
                playlists shouldBe listOf(Playlist(id, "Later", size = 2, posterIds = listOf(MetadataId("b"), MetadataId("a"))))
                send(HttpMethod.Get, "", user = "stranger").status shouldBe HttpStatusCode.Forbidden
                send(HttpMethod.Delete, "/$id").status shouldBe HttpStatusCode.NoContent
                send(HttpMethod.Get, "/$id").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a playlist with videos, or of another user, is not found") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            library.addAlbum("a")
            val music = MusicPlaylistDao(db, MusicDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db)))
            val ids = listOf(PlaylistDao(db).create(user, "Videos").id, music.create(other, "Private").id)
            withServer {
                ids.forEach { id ->
                    listOf(
                        send(HttpMethod.Get, "/$id"),
                        send(HttpMethod.Put, "/$id", """{"name":"Mine"}"""),
                        send(HttpMethod.Put, "/$id/items/a"),
                        send(HttpMethod.Put, "/$id/items/a-1/position", "{}"),
                        send(HttpMethod.Delete, "/$id/items/a-1"),
                        send(HttpMethod.Delete, "/$id"),
                    ).map { it.status }.toSet() shouldBe setOf(HttpStatusCode.NotFound)
                }
                send(HttpMethod.Get, "").bodyAsText() shouldBe "[]"
            }
        }
    })
