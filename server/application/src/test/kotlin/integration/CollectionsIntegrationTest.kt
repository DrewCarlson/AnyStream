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
import anystream.models.AverageRating
import anystream.models.CollectionType
import anystream.models.ContentAccess
import anystream.models.MediaCollection
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.PersonalRating
import anystream.models.api.CollectionResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.MoviesResponse
import anystream.models.api.PlaylistResponse
import anystream.models.api.SearchResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

class CollectionsIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.send(
            session: String,
            method: HttpMethod,
            path: String,
            body: String? = null,
        ) = client.request("/api$path") {
            this.method = method
            withSession(session)
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }

        test("managers make collections that everybody finds and plays") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signup("viewer", createInvite(admin, ContentAccess.All, Permission.ViewCollection))
                val library = TestLibrary(db)
                listOf("one", "two").forEach { library.addMovie(it) }
                library.addShow("show", mapOf(1 to 2))

                listOf(
                    "{}",
                    """{"name":" "}""",
                    """{"name":"${"a".repeat(101)}"}""",
                    """{"name":"a","description":"${"a".repeat(2001)}"}""",
                ).forEach { send(admin, HttpMethod.Post, "/collections", it).status shouldBe HttpStatusCode.UnprocessableEntity }
                send(viewer, HttpMethod.Post, "/collections", """{"name":"Mine"}""").status shouldBe HttpStatusCode.Forbidden
                val weekend = """{"name":" Weekend ","description":" "}"""
                val created = send(admin, HttpMethod.Post, "/collections", weekend).body<MediaCollection>()
                created shouldBe MediaCollection(created.id, "Weekend", CollectionType.CUSTOM, size = 0)
                val path = "/collections/${created.id}"
                send(viewer, HttpMethod.Get, path).status shouldBe HttpStatusCode.NotFound
                send(admin, HttpMethod.Get, path).body<CollectionResponse>().total shouldBe 0

                listOf("two", "show", "one").forEach {
                    send(viewer, HttpMethod.Put, "$path/items/$it").status shouldBe HttpStatusCode.Forbidden
                    send(admin, HttpMethod.Put, "$path/items/$it").status shouldBe HttpStatusCode.NoContent
                }
                send(admin, HttpMethod.Put, "$path/items/show-s1").status shouldBe HttpStatusCode.NotFound
                send(admin, HttpMethod.Put, "$path/items/one/position", """{"before":"two"}""").status shouldBe HttpStatusCode.NoContent
                send(admin, HttpMethod.Put, "$path/items/one/position", "[]").status shouldBe HttpStatusCode.UnprocessableEntity
                send(admin, HttpMethod.Put, path, """{"name":"Sunday","description":"Slowly"}""").status shouldBe HttpStatusCode.NoContent
                send(viewer, HttpMethod.Get, path).body<CollectionResponse>().run {
                    collection.name shouldBe "Sunday"
                    collection.description shouldBe "Slowly"
                    items.map { it.movie?.title ?: it.tvShow?.name } shouldBe listOf("one", "two", "show")
                }
                send(viewer, HttpMethod.Get, "/playlists/${created.id}").body<PlaylistResponse>().items.map { it.metadataId.value } shouldBe
                    listOf("one", "two", "show-s1e1", "show-s1e2")
                (send(viewer, HttpMethod.Get, "/media/one").body<MediaLookupResponse>() as MovieResponse)
                    .collections
                    .shouldNotBeNull()
                    .map { it.id } shouldBe listOf(created.id)
                val found = send(viewer, HttpMethod.Get, "/search?query=sund").body<SearchResponse>()
                found.collections.map { it.id } shouldBe listOf(created.id)

                val movies = library.libraryId(MediaKind.MOVIE)
                val filter = """{"name":"Long","filter":{"libraryId":"$movies","query":{"sort":"TITLE","descending":true}}}"""
                val smart = send(admin, HttpMethod.Post, "/collections", filter).body<MediaCollection>()
                smart.type shouldBe CollectionType.SMART
                val limits = ContentAccess(setOf(library.libraryId(MediaKind.TV)))
                val manager = signup("manager", createInvite(admin, limits, Permission.ManageCollection))
                // Limits don't apply to users who manage libraries.
                val managed = send(manager, HttpMethod.Post, "/collections", filter).body<MediaCollection>()
                send(manager, HttpMethod.Delete, "/collections/${managed.id}").status shouldBe HttpStatusCode.NoContent
                val unknown = filter.replace(movies.value, "unknown")
                send(admin, HttpMethod.Post, "/collections", unknown).status shouldBe HttpStatusCode.NotFound
                send(viewer, HttpMethod.Get, "/collections?libraryId=$movies").body<List<MediaCollection>>().map { it.name } shouldBe
                    listOf("Long", "Sunday")
                val custom = send(viewer, HttpMethod.Get, "/collections?type=custom").body<List<MediaCollection>>()
                custom.map { it.name } shouldBe listOf("Sunday")
                send(viewer, HttpMethod.Get, "/collections/${smart.id}?limit=1").body<CollectionResponse>().run {
                    items.single().movie?.title shouldBe "two"
                    total shouldBe 2
                }

                send(viewer, HttpMethod.Delete, path).status shouldBe HttpStatusCode.Forbidden
                send(admin, HttpMethod.Delete, "$path/items/one").status shouldBe HttpStatusCode.NoContent
                send(admin, HttpMethod.Delete, path).status shouldBe HttpStatusCode.NoContent
                send(admin, HttpMethod.Get, path).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a rating is only the one of its user") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signup("viewer", createInvite(admin, ContentAccess.All, Permission.ViewCollection))
                val library = TestLibrary(db)
                listOf("bad", "good").forEach { library.addMovie(it) }

                suspend fun rate(
                    id: String,
                    body: String,
                ) = send(viewer, HttpMethod.Put, "/media/$id/rating", body).status

                suspend fun read(session: String) =
                    (send(session, HttpMethod.Get, "/media/good").body<MediaLookupResponse>() as MovieResponse).personalRating
                read(viewer) shouldBe PersonalRating()
                listOf("""{"value":0}""", """{"value":11}""", """{"value":"a"}""").forEach {
                    rate("good", it) shouldBe HttpStatusCode.UnprocessableEntity
                }
                rate("unknown", """{"value":1}""") shouldBe HttpStatusCode.NotFound
                rate("good", """{"value":10}""") shouldBe HttpStatusCode.NoContent
                read(viewer) shouldBe PersonalRating(10)
                read(admin) shouldBe PersonalRating()
                val path = "/library/${library.libraryId(MediaKind.MOVIE)}"
                val sorted = send(viewer, HttpMethod.Get, "$path?sort=my_rating").body<MoviesResponse>()
                sorted.movies.map { it.title } shouldBe listOf("good", "bad")
                rate("good", """{"value":null}""") shouldBe HttpStatusCode.NoContent
                read(viewer) shouldBe PersonalRating()
            }
        }

        test("the details have the average of all users without telling who rated") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signup("viewer", createInvite(admin, ContentAccess.All, Permission.ViewCollection))
                val child = signup("child", createInvite(admin, ContentAccess(maxAge = 6), Permission.ViewCollection))
                TestLibrary(db).addMovie("film", minAge = 16)

                suspend fun rate(
                    session: String,
                    value: Int?,
                ) = send(session, HttpMethod.Put, "/media/film/rating", """{"value":$value}""").status

                suspend fun read(session: String) =
                    (send(session, HttpMethod.Get, "/media/film").body<MediaLookupResponse>() as MovieResponse).averageRating
                read(admin) shouldBe null
                rate(admin, 9) shouldBe HttpStatusCode.NoContent
                rate(viewer, 6) shouldBe HttpStatusCode.NoContent
                read(viewer) shouldBe AverageRating(7.5, 2)
                read(admin)?.starsText shouldBe "3.8"
                rate(viewer, null)
                read(viewer) shouldBe AverageRating(9.0, 1)
                rate(child, 1) shouldBe HttpStatusCode.NotFound
                send(child, HttpMethod.Get, "/media/film").status shouldBe HttpStatusCode.NotFound
            }
        }
    })
