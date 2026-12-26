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
import anystream.metadata.testing.testPicture
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.RefreshDepth
import anystream.models.api.AudiobookResponse
import anystream.models.api.BookAuthorResponse
import anystream.models.api.BookResponse
import anystream.models.api.BooksResponse
import anystream.models.api.BulkAction
import anystream.models.api.BulkActionBody
import anystream.models.api.BulkActionResponse
import anystream.models.api.ChooseBookMatchBody
import anystream.models.api.ChooseMusicMatchBody
import anystream.models.api.MediaEditBody
import anystream.models.api.MediaField
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.RefreshMetadataRequest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

class BookEditIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.send(
            method: HttpMethod,
            path: String,
            session: String,
            body: Any,
        ): HttpResponse =
            client.request("/api/$path") {
                this.method = method
                withSession(session)
                contentType(ContentType.Application.Json)
                setBody(body)
            }

        test("books are edited, rated and marked like other titles") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val library = TestLibrary(db)
                val book = library.addBook("book", author = "Ann Writer")
                val audiobook = library.addAudiobook("audiobook")

                suspend fun read() = client.get("/api/books/$book") { withSession(viewer) }.body<BookResponse>()

                val edit = MediaEditBody(mapOf(MediaField.TITLE to "Mine", MediaField.SERIES to "Series"))
                send(HttpMethod.Patch, "media/$book/edit", viewer, edit).status shouldBe HttpStatusCode.Forbidden
                send(HttpMethod.Patch, "media/$book/edit", admin, edit).status shouldBe HttpStatusCode.NoContent
                read().book.run { listOf(title, author, series) } shouldBe listOf("Mine", "Ann Writer", "Series")

                client
                    .request("/api/media/$book/images/poster") {
                        method = HttpMethod.Post
                        withSession(admin)
                        contentType(ContentType.Application.OctetStream)
                        setBody(testPicture(1))
                    }.status shouldBe HttpStatusCode.NoContent
                read().book.coverId shouldBe book

                listOf(book, audiobook).forEach { id ->
                    send(HttpMethod.Put, "media/$id/rating", viewer, PersonalRating(8)).status shouldBe HttpStatusCode.NoContent
                }
                read().personalRating shouldBe PersonalRating(8)

                suspend fun mark(action: BulkAction) =
                    send(HttpMethod.Post, "media/bulk", viewer, BulkActionBody(listOf(book, audiobook), action)).body<BulkActionResponse>()

                suspend fun audiobook() = client.get("/api/audiobooks/$audiobook") { withSession(viewer) }.body<AudiobookResponse>()
                mark(BulkAction.WATCHED) shouldBe BulkActionResponse(changed = 2)
                read().book.progress?.isFinished shouldBe true
                audiobook().book.progress?.isFinished shouldBe true
                client
                    .get("/api/books/library/${library.libraryId(MediaKind.BOOK)}") {
                        withSession(viewer)
                        parameter("watched", "true")
                    }.body<BooksResponse>()
                    .total shouldBe 1
                mark(BulkAction.UNWATCHED) shouldBe BulkActionResponse(changed = 2)
                read().book.progress shouldBe null
                audiobook().book.progress shouldBe null
            }
        }

        test("an author is only found with a book that the user can see") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addBook("book", author = "Ann Writer")

                suspend fun find(name: String) =
                    client.get("/api/books/author") {
                        withSession(admin)
                        parameter("name", name)
                    }
                find("Ann Writer").body<BookAuthorResponse>().books.map { it.id } shouldBe listOf(MetadataId("book"))
                find("Nobody").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("only books can be matched, by those who manage the collection") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val library = TestLibrary(db)
                library.addBook("book")
                library.addMovie("movie")
                val body = ChooseBookMatchBody()
                send(HttpMethod.Put, "media/book/book-matches", viewer, body).status shouldBe HttpStatusCode.Forbidden
                send(HttpMethod.Put, "media/movie/book-matches", admin, body).status shouldBe HttpStatusCode.NotFound
                send(HttpMethod.Put, "media/book/book-matches", admin, body).status shouldBe HttpStatusCode.NoContent
            }
        }

        test("music is edited, matched and refreshed by those who manage the collection") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val library = TestLibrary(db)
                library.addAlbum("album", artist = "artist")
                library.addMovie("movie")
                listOf("album", "artist", "album-1").forEach { id ->
                    val edit = MediaEditBody(mapOf(MediaField.TITLE to "Mine $id"))
                    send(HttpMethod.Patch, "media/$id/edit", viewer, edit).status shouldBe HttpStatusCode.Forbidden
                    send(HttpMethod.Patch, "media/$id/edit", admin, edit).status shouldBe HttpStatusCode.NoContent
                    val refresh = RefreshMetadataRequest(RefreshDepth.SELF_ONLY)
                    send(HttpMethod.Post, "metadata/$id/refresh", admin, refresh).status shouldBe HttpStatusCode.OK
                }
                client.get("/api/music/albums/album") { withSession(viewer) }.body<MusicAlbumResponse>().run {
                    listOf(album.title, album.artist, tracks.single().title) shouldBe listOf("Mine album", "Mine artist", "Mine album-1")
                }

                val body = ChooseMusicMatchBody()
                send(HttpMethod.Put, "media/album/music-matches", viewer, body).status shouldBe HttpStatusCode.Forbidden
                listOf("movie", "album-1").forEach { id ->
                    send(HttpMethod.Put, "media/$id/music-matches", admin, body).status shouldBe HttpStatusCode.NotFound
                }
                val invalid = ChooseMusicMatchBody("../movie/1")
                send(HttpMethod.Put, "media/album/music-matches", admin, invalid).status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }
    })
