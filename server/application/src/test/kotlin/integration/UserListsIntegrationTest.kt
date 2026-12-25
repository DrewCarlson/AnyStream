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

import anystream.db.PlaybackStatesDao
import anystream.db.PlaylistDao
import anystream.db.TestLibrary
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserMediaState
import anystream.models.api.AddToPlaylistResponse
import anystream.models.api.CreateSessionResponse
import anystream.models.api.HomeLayout
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRowType
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.Playlist
import anystream.models.api.PlaylistPeople
import anystream.models.api.PlaylistResponse
import anystream.models.api.PlaylistRight
import anystream.models.api.TvShowResponse
import anystream.models.api.WatchlistResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class UserListsIntegrationTest :
    FunSpec({
        test("the watchlist is on the home screen and in the details") {
            integrationTest {
                val session = signupAdmin()
                val library = TestLibrary(db)
                library.addMovie("movie")
                library.addMovie("missing", hasFile = false)
                library.addShow("show", mapOf(1 to 2))

                suspend fun add(id: String) = client.put("/api/watchlist/$id") { withSession(session) }.status

                suspend fun home() = client.get("/api/home") { withSession(session) }.body<HomeResponse>()

                suspend fun watchlist() = client.get("/api/watchlist") { withSession(session) }.body<WatchlistResponse>()

                suspend fun details(id: String) = client.get("/api/media/$id") { withSession(session) }.body<MediaLookupResponse>()

                client.get("/api/watchlist").status shouldBe HttpStatusCode.Unauthorized
                watchlist() shouldBe WatchlistResponse(emptyList())
                home().watchlist.shouldBeEmpty()
                (details("movie") as MovieResponse).inWatchlist shouldBe false
                client.put("/api/watchlist/movie").status shouldBe HttpStatusCode.Unauthorized
                listOf("unknown", "show-s1", "show-s1e1").forEach { add(it) shouldBe HttpStatusCode.NotFound }
                listOf("movie", "missing", "show", "movie").forEach { add(it) shouldBe HttpStatusCode.NoContent }

                val home = home()
                home.watchlist.map { it.metadataId?.value } shouldBe listOf("show", "missing", "movie")
                home.watchlist[0].mediaLinkId.shouldBeNull()
                home.watchlist[1].mediaLinkId.shouldBeNull()
                home.watchlist[2].mediaLinkId.shouldNotBeNull()
                home.userStates.mapKeys { it.key.value } shouldBe mapOf(
                    "movie" to UserMediaState(),
                    "missing" to UserMediaState(),
                    "show" to UserMediaState(unwatchedCount = 2),
                )
                watchlist() shouldBe WatchlistResponse(home.watchlist, home.userStates)
                client
                    .put("/api/home/layout") {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody(HomeLayout(home.layout.map { it.copy(isHidden = it.id == HomeRowType.WATCHLIST.id) }))
                    }.status shouldBe HttpStatusCode.OK
                home().watchlist.shouldBeEmpty()
                watchlist() shouldBe WatchlistResponse(home.watchlist, home.userStates)
                (details("movie") as MovieResponse).inWatchlist shouldBe true
                (details("show") as TvShowResponse).inWatchlist shouldBe true

                client.delete("/api/watchlist/show") { withSession(session) }.status shouldBe HttpStatusCode.NoContent
                watchlist().items.map { it.metadataId?.value } shouldBe listOf("missing", "movie")
            }
        }

        test("titles that are added at the same time all end up in one watchlist") {
            integrationTest {
                val session = signupAdmin()
                val library = TestLibrary(db)
                val movies = (1..12).map { library.addMovie("movie$it") }
                withContext(Dispatchers.IO) {
                    movies.map { async { client.put("/api/watchlist/$it") { withSession(session) }.status } }.awaitAll()
                }.toSet() shouldBe setOf(HttpStatusCode.NoContent)
                db.fetchCount(USER_LIST) shouldBe 1
                db.fetchCount(db.selectDistinct(USER_LIST_ITEM.POSITION).from(USER_LIST_ITEM)) shouldBe movies.size
            }
        }

        test("playlists keep their order and play what has a file") {
            integrationTest {
                val session = signupAdmin()
                val library = TestLibrary(db)
                library.addMovie("movie")
                library.addMovie("missing")
                val show = library.addShow("show", mapOf(1 to 2), hasFile = { _, _ -> false })
                val double = library.addFile(listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2")), show)
                val second = library.addFile(MetadataId("movie"))

                suspend fun send(
                    method: HttpMethod,
                    path: String,
                    body: String? = null,
                ) = client.request("/api/playlists$path") {
                    this.method = method
                    withSession(session)
                    if (body != null) {
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }
                }

                listOf("{}", """{"name":" "}""", """{"name":"${"a".repeat(101)}"}""").forEach {
                    send(HttpMethod.Post, "", it).status shouldBe HttpStatusCode.UnprocessableEntity
                }
                val playlist = send(HttpMethod.Post, "", """{"name":" Weekend "}""").body<Playlist>()
                playlist.name shouldBe "Weekend"
                val path = "/${playlist.id}"
                listOf("movie", "missing", "show").map {
                    send(HttpMethod.Put, "$path/items/$it").body<AddToPlaylistResponse>().added
                } shouldBe listOf(1, 1, 2)
                send(HttpMethod.Put, "$path/items/unknown").status shouldBe HttpStatusCode.NotFound
                db.execute("UPDATE media_link SET missing_since = 1 WHERE metadata_id = 'missing'")
                val user = client
                    .get("/api/users/session") { withSession(session) }
                    .body<CreateSessionResponse.Success>()
                    .user.id
                PlaybackStatesDao(db).insert(
                    PlaybackState(
                        id = PlaybackStateId("state"),
                        mediaLinkId = second,
                        metadataId = MetadataId("movie"),
                        userId = user,
                        position = 10.minutes,
                        runtime = 100.minutes,
                        createdAt = Clock.System.now(),
                        updatedAt = Clock.System.now(),
                    ),
                )

                suspend fun read() = send(HttpMethod.Get, path).body<PlaylistResponse>()
                val loaded = read()
                loaded.playlist.size shouldBe 4
                loaded.items.map { it.metadataId.value to it.mediaLinkId } shouldBe
                    listOf("movie" to second, "missing" to null, "show-s1e1" to double, "show-s1e2" to double)
                loaded.userStates.getValue(MetadataId("movie")).progress shouldBe 0.1f
                loaded.userStates.keys shouldBe loaded.items.map { it.metadataId }.toSet()

                send(HttpMethod.Put, "$path/items/show-s1e1/position", """{"before":"movie"}""").status shouldBe HttpStatusCode.NoContent
                send(HttpMethod.Put, "$path/items/missing/position", "{}").status shouldBe HttpStatusCode.NoContent
                send(HttpMethod.Put, "$path/items/missing/position", "[]").status shouldBe HttpStatusCode.UnprocessableEntity
                send(HttpMethod.Put, "$path/items/movie/position", """{"before":"unknown"}""").status shouldBe HttpStatusCode.NotFound
                send(HttpMethod.Delete, "$path/items/movie").status shouldBe HttpStatusCode.NoContent
                read().items.map { it.metadataId.value } shouldBe listOf("show-s1e1", "show-s1e2", "missing")

                send(HttpMethod.Put, path, """{"name":"Later"}""").status shouldBe HttpStatusCode.NoContent
                send(HttpMethod.Get, "").body<List<Playlist>>() shouldBe listOf(
                    Playlist(playlist.id, "Later", size = 3, posterIds = listOf(MetadataId("show"), MetadataId("missing"))),
                )
                send(HttpMethod.Delete, path).status shouldBe HttpStatusCode.NoContent
                send(HttpMethod.Get, path).status shouldBe HttpStatusCode.NotFound
                send(HttpMethod.Delete, path).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a playlist is shared with another user until one of them ends it") {
            integrationTest {
                val owner = signupAdmin()
                val friend = signup("friend", createInvite(owner, ContentAccess.All))
                val friendId = currentUserId(friend)
                TestLibrary(db).addMovie("movie")

                suspend fun send(
                    session: String,
                    method: HttpMethod,
                    path: String,
                    body: String? = null,
                ) = client.request("/api/playlists$path") {
                    this.method = method
                    withSession(session)
                    if (body != null) {
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }
                }
                val id = send(owner, HttpMethod.Post, "", """{"name":"Weekend"}""").body<Playlist>().id
                send(owner, HttpMethod.Post, "/$id/people", """{"username":"nobody"}""").status shouldBe HttpStatusCode.NotFound
                send(owner, HttpMethod.Post, "/$id/people", "{}").status shouldBe HttpStatusCode.UnprocessableEntity
                send(owner, HttpMethod.Post, "/$id/people", """{"username":" friend "}""").status shouldBe HttpStatusCode.NoContent
                send(owner, HttpMethod.Get, "/$id/people").body<PlaylistPeople>().people.map { it.id to it.right } shouldBe
                    listOf(friendId to PlaylistRight.VIEW)

                send(friend, HttpMethod.Get, "/$id").body<PlaylistResponse>().playlist.canEdit shouldBe false
                send(friend, HttpMethod.Put, "/$id/items/movie").status shouldBe HttpStatusCode.NotFound
                send(friend, HttpMethod.Get, "/$id/people").status shouldBe HttpStatusCode.NotFound
                send(owner, HttpMethod.Put, "/$id/people/$friendId", """{"right":"EDIT"}""").status shouldBe HttpStatusCode.NoContent
                send(friend, HttpMethod.Put, "/$id/items/movie").body<AddToPlaylistResponse>().added shouldBe 1
                send(friend, HttpMethod.Delete, "/$id").status shouldBe HttpStatusCode.NotFound

                send(friend, HttpMethod.Delete, "/$id/people/$friendId").status shouldBe HttpStatusCode.NoContent
                send(friend, HttpMethod.Get, "/$id").status shouldBe HttpStatusCode.NotFound
                send(friend, HttpMethod.Get, "").body<List<Playlist>>().shouldBeEmpty()
                send(owner, HttpMethod.Get, "/$id").body<PlaylistResponse>().items.size shouldBe 1
            }
        }

        test("the playlist of another user is not found") {
            integrationTest {
                val session = signupAdmin()
                val library = TestLibrary(db)
                val other = library.addUser("other")
                library.addMovie("movie")
                val playlists = PlaylistDao(db)
                val id = playlists.create(other, "Private").id
                playlists.add(other, id, MetadataId("movie"), ContentAccess.All)

                listOf(
                    HttpMethod.Get to "" to null,
                    HttpMethod.Put to "" to """{"name":"Mine"}""",
                    HttpMethod.Put to "/items/movie" to null,
                    HttpMethod.Put to "/items/movie/position" to "{}",
                    HttpMethod.Delete to "/items/movie" to null,
                    HttpMethod.Delete to "" to null,
                ).forEach { (request, body) ->
                    val (method, path) = request
                    client
                        .request("/api/playlists/$id$path") {
                            this.method = method
                            withSession(session)
                            contentType(ContentType.Application.Json)
                            if (body != null) setBody(body)
                        }.status shouldBe HttpStatusCode.NotFound
                }
                client.get("/api/playlists") { withSession(session) }.body<List<Playlist>>().shouldBeEmpty()
                client.get("/api/playlists").status shouldBe HttpStatusCode.Unauthorized
                playlists.findAll(other, ContentAccess.All) shouldBe
                    listOf(Playlist(id, "Private", size = 1, posterIds = listOf(MetadataId("movie"))))
            }
        }
    })
