/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.db.AudiobookDao
import anystream.db.MediaLinkDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobookStateBody
import anystream.models.api.AudiobooksResponse
import anystream.models.api.HomeResponse
import anystream.models.api.MediaFilesResponse
import anystream.models.api.MusicAlbumResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.time.Duration.Companion.minutes

class AudiobooksIntegrationTest :
    FunSpec({
        test("a book is listed, continued and finished by one user") {
            integrationTest {
                val admin = signupAdmin()
                val other = signupInvited(admin, "other", ContentAccess.All)
                val library = TestLibrary(db)
                val book = library.addAudiobook("book", files = 2)
                val libraryId = library.libraryId(MediaKind.AUDIOBOOK)

                suspend fun read(session: String = admin) =
                    client.get("/api/audiobooks/$book") { withSession(session) }.body<AudiobookResponse>()

                suspend fun change(body: AudiobookStateBody) =
                    client.put("/api/audiobooks/$book/state") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }

                suspend fun watching(session: String = admin) =
                    client
                        .get("/api/home") { withSession(session) }
                        .body<HomeResponse>()
                        .audiobooks
                        .map { it.id }

                val list = client.get("/api/audiobooks/library/$libraryId") { withSession(admin) }.body<AudiobooksResponse>()
                list.books.map { it.id } shouldBe listOf(book)
                val file = read().parts.last().mediaLinkId
                AudiobookDao(db, TagsDao(db), MediaLinkDao(db)).savePosition(currentUserId(admin), file, 5.minutes, startsBook = true)
                read().book.progress?.position shouldBe 65.minutes
                watching() shouldBe listOf(book)
                watching(other) shouldBe emptyList()

                change(AudiobookStateBody(speed = 1.5f)).body<AudiobookResponse>().speed shouldBe 1.5f
                read(other).run {
                    speed shouldBe 1f
                    this.book.progress.shouldBeNull()
                }
                listOf(0.4f, 3.1f).forEach { change(AudiobookStateBody(speed = it)).status shouldBe HttpStatusCode.UnprocessableEntity }

                change(AudiobookStateBody(isFinished = true)).status shouldBe HttpStatusCode.OK
                read().book.progress?.isFinished shouldBe true
                watching() shouldBe emptyList()
                client.get("/api/audiobooks/missing") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
            }
        }

        test("the files of every kind of title are shown in its order, but only to those who can see it") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val book = library.addAudiobook("book", files = 2)
                val album = library.addAlbum("album", tracks = 2)
                val ebook = library.addBook("ebook")
                val movie = library.addMovie("movie")
                val other = signupInvited(admin, "other", ContentAccess(libraryIds = setOf(library.libraryId(MediaKind.MOVIE))))

                suspend fun files(
                    id: MetadataId,
                    session: String = admin,
                ) = client.get("/api/media/$id/files") { withSession(session) }.body<MediaFilesResponse>().files

                val parts = client.get("/api/audiobooks/$book") { withSession(admin) }.body<AudiobookResponse>().parts
                files(book).map { it.id } shouldBe parts.map { it.mediaLinkId }
                files(album).map { it.metadataId?.value } shouldBe listOf("album-1", "album-2")
                files(MetadataId("album-2")).size shouldBe 1
                files(ebook).size shouldBe 1
                listOf(book, album, ebook).forEach { id ->
                    client.get("/api/media/$id/files") { withSession(other) }.status shouldBe HttpStatusCode.NotFound
                }
                files(movie, other).size shouldBe 1
            }
        }

        test("an album is rated like a movie, but not one of its tracks") {
            integrationTest {
                val admin = signupAdmin()
                val album = TestLibrary(db).addAlbum("album")

                suspend fun rate(id: String) =
                    client
                        .put("/api/media/$id/rating") {
                            withSession(admin)
                            contentType(ContentType.Application.Json)
                            setBody(PersonalRating(8))
                        }.status
                rate("album") shouldBe HttpStatusCode.NoContent
                rate("album-1") shouldBe HttpStatusCode.NotFound
                val shown = client.get("/api/music/albums/$album") { withSession(admin) }.body<MusicAlbumResponse>()
                shown.personalRating?.value shouldBe 8
                shown.averageRating?.count shouldBe 1
            }
        }

        test("the home screen has the books that were added last, newest first") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val books = listOf("first", "second").map { library.addAudiobook(it) }
                val other = signupInvited(admin, "other", ContentAccess(libraryIds = setOf(library.libraryId(MediaKind.MOVIE))))

                suspend fun recent(session: String) =
                    client
                        .get("/api/home") { withSession(session) }
                        .body<HomeResponse>()
                        .recentAudiobooks
                        .map { it.id }

                recent(admin) shouldBe books.reversed()
                recent(other) shouldBe emptyList()
            }
        }
    })
