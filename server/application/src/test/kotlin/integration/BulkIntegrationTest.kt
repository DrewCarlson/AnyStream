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
import anystream.models.ContentAccess
import anystream.models.MediaCollection
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.BulkAction
import anystream.models.api.BulkActionBody
import anystream.models.api.BulkActionResponse
import anystream.models.api.CollectionBody
import anystream.models.api.CollectionResponse
import anystream.models.api.HomeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.Playlist
import anystream.models.api.PlaylistBody
import anystream.models.api.PlaylistResponse
import anystream.models.api.TvShowResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

private suspend inline fun <reified T : Any> IntegrationTestScope.postJson(
    session: String,
    path: String,
    body: T,
): HttpResponse =
    client.post(path) {
        withSession(session)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

private suspend fun IntegrationTestScope.bulk(
    session: String,
    action: BulkAction,
    vararg ids: String,
    target: String? = null,
): HttpResponse = postJson(session, "/api/media/bulk", BulkActionBody(ids.map(::MetadataId), action, target))

private fun changed(
    count: Int,
    vararg notFound: String,
) = BulkActionResponse(count, notFound.map(::MetadataId))

class BulkIntegrationTest :
    FunSpec({
        test("titles that the user can't see are left out") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess(maxAge = 12))
                val library = TestLibrary(db)
                library.addMovie("movie", minAge = 6)
                library.addMovie("hidden", minAge = 18)
                library.addShow("show", mapOf(1 to 2), minAge = 6)

                suspend fun details(id: String) = client.get("/api/media/$id") { withSession(viewer) }.body<MediaLookupResponse>()

                suspend fun change(action: BulkAction) =
                    bulk(viewer, action, "movie", "hidden", "show", "movie", "unknown").body<BulkActionResponse>()
                val expected = changed(2, "hidden", "unknown")

                change(BulkAction.WATCHED) shouldBe expected
                (details("movie") as MovieResponse).userStates.getValue(MetadataId("movie")).isWatched shouldBe true
                (details("show") as TvShowResponse).userStates.getValue(MetadataId("show")).isWatched shouldBe true
                change(BulkAction.UNWATCHED) shouldBe expected
                (details("movie") as MovieResponse).userStates.getValue(MetadataId("movie")).isWatched shouldBe false

                suspend fun watchlist() =
                    client
                        .get("/api/home") { withSession(viewer) }
                        .body<HomeResponse>()
                        .watchlist
                        .map { it.metadataId?.value }
                change(BulkAction.ADD_TO_WATCHLIST) shouldBe expected
                watchlist() shouldBe listOf("show", "movie")
                change(BulkAction.REMOVE_FROM_WATCHLIST) shouldBe expected
                watchlist().shouldBeEmpty()
            }
        }

        test("titles are added to a playlist in their order") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val library = TestLibrary(db)
                library.addMovie("movie")
                library.addShow("show", mapOf(1 to 2))
                library.addAlbum("album")
                val playlist = postJson(viewer, "/api/playlists", PlaylistBody("Weekend")).body<Playlist>().id.value

                val response = bulk(viewer, BulkAction.ADD_TO_PLAYLIST, "show", "album", "movie", target = playlist)
                response.body<BulkActionResponse>() shouldBe changed(2, "album")
                client
                    .get("/api/playlists/$playlist") { withSession(viewer) }
                    .body<PlaylistResponse>()
                    .items
                    .map { it.metadataId.value } shouldBe listOf("show-s1e1", "show-s1e2", "movie")

                listOf(playlist, "unknown", null).forEach {
                    bulk(admin, BulkAction.ADD_TO_PLAYLIST, "movie", target = it).status shouldBe HttpStatusCode.NotFound
                }
            }
        }

        test("only managers change collections and metadata") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val manager = signup("manager", createInvite(admin, ContentAccess.All, Permission.ManageCollection))
                val library = TestLibrary(db)
                library.addMovie("movie")
                library.addMovie("missing", hasFile = false)
                library.addShow("show", mapOf(1 to 1))
                library.addAlbum("album")
                val collection = postJson(manager, "/api/collections", CollectionBody("Weekend")).body<MediaCollection>().id.value

                listOf(BulkAction.ADD_TO_COLLECTION, BulkAction.REFRESH_METADATA).forEach {
                    bulk(viewer, it, "movie", target = collection).status shouldBe HttpStatusCode.Forbidden
                }
                bulk(manager, BulkAction.ADD_TO_COLLECTION, "show", "show-s1", "movie", target = collection)
                    .body<BulkActionResponse>() shouldBe changed(2, "show-s1")
                client
                    .get("/api/collections/$collection") { withSession(viewer) }
                    .body<CollectionResponse>()
                    .items
                    .map { it.movie?.title ?: it.tvShow?.name } shouldBe listOf("show", "movie")
                bulk(manager, BulkAction.ADD_TO_COLLECTION, "movie", target = "unknown").status shouldBe HttpStatusCode.NotFound

                // A refresh belongs to the library of a file.
                bulk(
                    manager,
                    BulkAction.REFRESH_METADATA,
                    "movie",
                    "missing",
                    "album",
                    "album-1",
                    "show",
                ).body<BulkActionResponse>() shouldBe
                    BulkActionResponse(3, notFound = listOf(MetadataId("album-1")), failed = listOf(MetadataId("missing")))
            }
        }

        test("requests that can't be used are refused") {
            integrationTest {
                val session = signupAdmin()
                val tooMany = Array(BulkActionBody.MAX_TITLES + 1) { "$it" }
                bulk(session, BulkAction.WATCHED, *tooMany).status shouldBe HttpStatusCode.UnprocessableEntity
                bulk(session, BulkAction.WATCHED).status shouldBe HttpStatusCode.UnprocessableEntity
                postJson(session, "/api/media/bulk", mapOf("action" to "DELETE")).status shouldBe HttpStatusCode.UnprocessableEntity
                client.post("/api/media/bulk").status shouldBe HttpStatusCode.Unauthorized
            }
        }
    })
