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
package anystream.client.api

import anystream.client.json
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Book
import anystream.models.api.BookChapter
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BooksResponse
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import anystream.models.api.ReaderTheme
import anystream.models.api.ReadingProgress
import anystream.models.api.SaveReadingProgress
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import java.io.IOException
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class BookApiClientTest :
    FunSpec({
        val id = MetadataId("b-1")
        val book = Book(id, "Title")

        test("a series is asked for by its name") {
            val (core, engine) = fakeCore { respondJson(json.encodeToString(BooksResponse(listOf(book), 1))) }
            BookApiClient(core, InMemoryDataStore())
                .getBooks(LibraryId("books"), query = LibraryQuery(LibrarySort.ARTIST), series = "A & B")
                .books shouldBe listOf(book)
            engine.requestHistory.single().url.run {
                encodedPath shouldBe "/api/books/library/books"
                parameters["series"] shouldBe "A & B"
                parameters["sort"] shouldBe "ARTIST"
            }
        }

        test("the addresses of an open book can be used outside of the client") {
            val file = BookFile(MediaLinkId("l"), BookFormat.EPUB, "a.epub")
            val response = OpenBookResponse(
                book = book,
                file = file,
                fileUrl = "/api/books/content/t/file/a%20b.epub",
                chapters = listOf(BookChapter("/api/books/content/t/epub/OEBPS/1%20a.xhtml")),
            )
            val (core, engine) = fakeCore { respondJson(json.encodeToString(response)) }
            val opened = BookApiClient(core, InMemoryDataStore()).open(id, file.mediaLinkId)
            opened.fileUrl shouldBe "https://test.local/api/books/content/t/file/a%20b.epub"
            opened.pageUrl.shouldBeNull()
            opened.chapters.single().url shouldBe "https://test.local/api/books/content/t/epub/OEBPS/1%20a.xhtml"
            (engine.requestHistory.single().body as TextContent).text shouldBe """{"mediaLinkId":"l"}"""
        }

        test("changes of what is read count up") {
            val (core, engine) = fakeCore { request ->
                respondJson(if (request.url.encodedPath.endsWith("progress")) json.encodeToString(ReadingProgress(3)) else "")
            }
            val client = BookApiClient(core, InMemoryDataStore())
            client.saveProgress(id, SaveReadingProgress(MediaLinkId("l"), 3), previous = null).position shouldBe 3
            client.revision.value shouldBe 1
            client.setFinished(id, isFinished = false)
            client.revision.value shouldBe 2
            engine.requestHistory.map { it.method to it.url.encodedPath } shouldBe
                listOf(HttpMethod.Put to "/api/books/b-1/progress", HttpMethod.Put to "/api/books/b-1/finished")
        }

        test("a position that couldn't be saved is sent when the book is opened again, unless another device was faster") {
            val file = BookFile(MediaLinkId("l"), BookFormat.COMIC, "a.cbz", length = 50)
            val previous = ReadingProgress(4, mediaLinkId = file.mediaLinkId, updatedAt = Instant.parse("2026-01-01T00:00:00Z"))
            var current = previous
            var isConnected = false
            var saves = 0
            val (core, _) = fakeCore { request ->
                when {
                    !isConnected -> {
                        throw IOException("No connection")
                    }

                    request.url.encodedPath.endsWith("progress") -> {
                        saves += 1
                        current = previous.copy(position = 40, updatedAt = Instant.parse("2026-01-02T00:00:00Z"))
                        respondJson(json.encodeToString(current))
                    }

                    else -> {
                        respondJson(json.encodeToString(OpenBookResponse(book.copy(progress = current), file, "/file")))
                    }
                }
            }
            val client = BookApiClient(core, InMemoryDataStore())
            val position = SaveReadingProgress(file.mediaLinkId, 40)
            shouldThrow<Exception> { client.saveProgress(id, position, previous) }
            isConnected = true
            repeat(2) {
                client
                    .open(id)
                    .book.progress
                    ?.position shouldBe 40
            }
            saves shouldBe 1

            isConnected = false
            shouldThrow<Exception> { client.saveProgress(id, position, current) }
            isConnected = true
            current = previous.copy(position = 45, updatedAt = Instant.parse("2026-01-03T00:00:00Z"))
            client
                .open(id)
                .book.progress
                ?.position shouldBe 45
            saves shouldBe 1
        }

        test("a position isn't lost when the one before it was saved without an answer") {
            val file = BookFile(MediaLinkId("l"), BookFormat.EPUB, "a.epub", length = 50)
            var current = ReadingProgress(4, mediaLinkId = file.mediaLinkId, updatedAt = Instant.parse("2026-01-01T00:00:00Z"))
            var isConnected = false
            val (core, _) = fakeCore { request ->
                if (!request.url.encodedPath.endsWith("progress")) {
                    return@fakeCore respondJson(json.encodeToString(OpenBookResponse(book.copy(progress = current), file, "/file")))
                }
                val sent = json.decodeFromString<SaveReadingProgress>((request.body as TextContent).text)
                if (isConnected || sent.position == 5) {
                    current = current.copy(position = sent.position, part = sent.part, updatedAt = current.updatedAt?.plus(1.days))
                }
                if (!isConnected) throw IOException("No connection")
                respondJson(json.encodeToString(current))
            }
            val client = BookApiClient(core, InMemoryDataStore())
            val previous = current
            listOf(5, 6, 7).forEach { position ->
                shouldThrow<Exception> { client.saveProgress(id, SaveReadingProgress(file.mediaLinkId, position, 0.3f), previous) }
            }
            isConnected = true
            client
                .open(id)
                .book.progress
                ?.position shouldBe 7
        }

        test("the book opens at a newer position that still can't be saved") {
            val file = BookFile(MediaLinkId("l"), BookFormat.COMIC, "a.cbz", length = 50)
            var current = ReadingProgress(4, mediaLinkId = file.mediaLinkId, updatedAt = Instant.parse("2026-01-01T00:00:00Z"))
            val previous = current
            var canSave = false
            val (core, _) = fakeCore { request ->
                if (!request.url.encodedPath.endsWith("progress")) {
                    return@fakeCore respondJson(json.encodeToString(OpenBookResponse(book.copy(progress = current), file, "/file")))
                }
                if (!canSave) throw IOException("No connection")
                val sent = json.decodeFromString<SaveReadingProgress>((request.body as TextContent).text)
                current = current.copy(position = sent.position, part = sent.part, updatedAt = current.updatedAt?.plus(1.days))
                respondJson(json.encodeToString(current))
            }
            val client = BookApiClient(core, InMemoryDataStore())
            shouldThrow<Exception> { client.saveProgress(id, SaveReadingProgress(file.mediaLinkId, 40, 0.5f), previous) }
            client.open(id).book.progress shouldBe previous.copy(position = 40, part = 0.5f)

            canSave = true
            client
                .open(id)
                .book.progress
                ?.position shouldBe 40
            current.position shouldBe 40
        }

        test("the direction is remembered for each book") {
            val (core, _) = fakeCore { respondJson("") }
            val client = BookApiClient(core, InMemoryDataStore())
            client.saveRightToLeft(id, true)
            client.isRightToLeft(id) shouldBe true
            client.isRightToLeft(MetadataId("other")).shouldBeNull()
        }

        test("the look of the text is remembered for all books") {
            val (core, _) = fakeCore { respondJson("") }
            val store = InMemoryDataStore()
            BookApiClient(core, store).readerStyle() shouldBe ReaderStyle()
            BookApiClient(core, store).saveReaderStyle(ReaderStyle(ReaderTheme.SEPIA, 130, hasTwoPages = true))
            BookApiClient(core, store).readerStyle() shouldBe ReaderStyle(ReaderTheme.SEPIA, 130, hasTwoPages = true)
            BookApiClient(core, store).readerStyle(ReaderStyle.Television) shouldBe ReaderStyle(ReaderTheme.SEPIA, 130, hasTwoPages = true)
            BookApiClient(core, InMemoryDataStore()).readerStyle(ReaderStyle.Television).textSize shouldBe 150
        }

        test("a file from an older server has no pages that it doesn't tell") {
            val file = """{"mediaLinkId":"l","format":"PDF","name":"a.pdf","length":3}"""
            json.decodeFromString<BookFile>(file).hasPages shouldBe false
        }
    })
