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
package anystream.presentation.books

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Book
import anystream.models.api.BookAuthorResponse
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.models.api.BookSeries
import anystream.models.api.BookSeriesResponse
import anystream.models.api.BooksResponse
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import anystream.models.api.ReaderTheme
import anystream.models.api.ReadingProgress
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.music.MusicState
import anystream.presentation.present
import anystream.presentation.settings.pages.SettingsPlatform
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred

private const val BOOKS = "/api/books/library/books"

private val library = Library(LibraryId("books"), MediaKind.BOOK, "Books")
private val file = BookFile(MediaLinkId("file"), BookFormat.COMIC, "a.cbz", length = 10, isRightToLeft = true)

private fun book(
    id: String = "a",
    progress: ReadingProgress? = null,
) = Book(MetadataId(id), id, "Author", progress = progress)

private fun opened(
    progress: ReadingProgress? = null,
    bookFile: BookFile = file,
) = OpenBookResponse(book(progress = progress), bookFile, "/api/books/content/t/file/a.cbz", "/api/books/content/t/page/")

private fun FakeServer.saved(): List<String> = requests.filter { it.method == HttpMethod.Put }.map { (it.body as TextContent).text }

class BookScreenPresentersTest :
    FunSpec({
        test("series replace the books of a library") {
            val server = FakeServer(stored = listOf(library)).apply {
                bodies[BOOKS] = { json.encodeToString(BooksResponse(listOf(book()), 1)) }
                bodies["$BOOKS/series"] = {
                    json.encodeToString(BookSeriesResponse(listOf(BookSeries("Saga", bookCount = 2), BookSeries("Bone")), 2))
                }
                bodies["/api/library/books/filters"] = { json.encodeToString(LibraryFilters()) }
            }
            val presenter = BookLibraryScreenPresenter(server.client())
            val session = BookLibrarySession()
            present({ presenter.model(BookLibraryScreenProps(library, session)) }) { models ->
                val books = models.awaitModel<BookLibraryScreenModel.Loaded>()
                books.countLabel shouldBe "1 book"
                books.onSelectionChange(books.selection.copy(showsSeries = true))
                val series = models.awaitModel<BookLibraryScreenModel.Loaded> { it.series.isNotEmpty() }
                series.books.shouldBeEmpty()
                series.series.map(BookSeries::name) shouldContainExactly listOf("Saga", "Bone")
                series.countLabel shouldBe "2 series"
            }
        }

        test("a book shows that it is finished after it was marked") {
            var progress: ReadingProgress? = null
            val server = FakeServer().apply {
                bodies["/api/books/a"] = { json.encodeToString(BookResponse(book(progress = progress), listOf(file))) }
                bodies["/api/books/a/finished"] = {
                    progress = ReadingProgress(isFinished = true)
                    ""
                }
            }
            val presenter = BookScreenPresenter(server.client())
            present({ presenter.model(BookScreenProps(MetadataId("a"))) }) { models ->
                val loaded = models.awaitModel<BookScreenModel> { it.state is MusicState.Loaded }
                loaded.onFinishedChange(true)
                models.awaitModel<BookScreenModel> { (it.state as? MusicState.Loaded)?.content?.book?.progressLabel == "Finished" }
                server.bodies -= "/api/books/a/finished"
                loaded.onFinishedChange(false)
                models.awaitModel<BookScreenModel> { it.message == "Couldn't save your change. Try again." }
            }
        }

        test("the page of an author has their ebooks and audiobooks") {
            val server = FakeServer().apply {
                bodies["/api/books/author"] = {
                    json.encodeToString(BookAuthorResponse("Author", books = listOf(book(), book("b"))))
                }
            }
            val presenter = BookAuthorScreenPresenter(server.client())
            present({ presenter.model(BookAuthorScreenProps("Author")) }) { models ->
                val loaded = models.awaitModel<BookAuthorScreenModel> { it.state is MusicState.Loaded }
                (loaded.state as MusicState.Loaded).content.summary() shouldBe "2 books"
                loaded.marks.onChange(MetadataId("a"), true)
                models.awaitModel<BookAuthorScreenModel> { it.marks.message != null }
            }
        }

        test("the reader saves where the user was when it is closed") {
            val server = FakeServer().apply {
                bodies["/api/books/a/open"] = { json.encodeToString(opened(ReadingProgress(4, mediaLinkId = file.mediaLinkId))) }
                bodies["/api/books/a/progress"] = { json.encodeToString(ReadingProgress(6)) }
            }
            val client = server.client()
            val presenter = BookReaderScreenPresenter(client)
            var isOpen by mutableStateOf(true)
            present({ if (isOpen) presenter.model(BookReaderScreenProps(MetadataId("a"))) else "closed" }) { models ->
                val reader = models.awaitModel<BookReaderScreenModel.Loaded>()
                reader.start shouldBe ReadingPosition(4)
                reader.opened.pageUrl shouldBe "https://test.local/api/books/content/t/page/"
                reader.isRightToLeft shouldBe true
                reader.onRightToLeftChange(false)
                models.awaitModel<BookReaderScreenModel.Loaded> { !it.isRightToLeft }
                reader.onPositionChange(ReadingPosition(5))
                reader.onPositionChange(ReadingPosition(6))
                isOpen = false
                models.awaitModel<String>()
            }
            server.saved().last() shouldContain "\"position\":6"
            server.saved().none { "\"position\":5" in it } shouldBe true
            client.books.isRightToLeft(MetadataId("a")) shouldBe false
        }

        test("a position is saved as soon as there is a connection again") {
            val isSaved = CompletableDeferred<Unit>()
            var attempts = 0
            val server = FakeServer().apply {
                bodies["/api/books/a/open"] = { json.encodeToString(opened()) }
                statuses["/api/books/a/progress"] = HttpStatusCode.BadGateway
                bodies["/api/books/a/progress"] = {
                    attempts += 1
                    if (attempts == 3) {
                        statuses.clear()
                        isSaved.complete(Unit)
                    }
                    json.encodeToString(ReadingProgress(6))
                }
            }
            val presenter = BookReaderScreenPresenter(server.client())
            present({ presenter.model(BookReaderScreenProps(MetadataId("a"))) }) { models ->
                models.awaitModel<BookReaderScreenModel.Loaded>().onPositionChange(ReadingPosition(6))
                isSaved.await()
            }
        }

        test("a position that couldn't be saved until the reader was closed is used when it opens again") {
            val server = FakeServer().apply { bodies["/api/books/a/open"] = { json.encodeToString(opened()) } }
            val presenter = BookReaderScreenPresenter(server.client())
            var isOpen by mutableStateOf(true)
            present({ if (isOpen) presenter.model(BookReaderScreenProps(MetadataId("a"))) else "closed" }) { models ->
                val reader = models.awaitModel<BookReaderScreenModel.Loaded>()
                reader.onPositionChange(ReadingPosition(6))
                reader.onRightToLeftChange(false)
                models.awaitModel<BookReaderScreenModel.Loaded> { !it.isRightToLeft }
                isOpen = false
                models.awaitModel<String>()
            }
            server.bodies["/api/books/a/progress"] = { json.encodeToString(ReadingProgress(6, mediaLinkId = file.mediaLinkId)) }
            present({ presenter.model(BookReaderScreenProps(MetadataId("a"))) }) { models ->
                models.awaitModel<BookReaderScreenModel.Loaded>().start shouldBe ReadingPosition(6)
            }
        }

        test("the text keeps its look, and a book can be opened again") {
            val server = FakeServer().apply { bodies["/api/books/a/open"] = { json.encodeToString(opened()) } }
            val client = server.client()
            val presenter = BookReaderScreenPresenter(client)
            present({ presenter.model(BookReaderScreenProps(MetadataId("a"))) }) { models ->
                val reader = models.awaitModel<BookReaderScreenModel.Loaded>()
                reader.onStyleChange(reader.style.copy(theme = ReaderTheme.LIGHT, hasTwoPages = true).resized(2))
                models.awaitModel<BookReaderScreenModel.Loaded> { it.style.textSize == 120 }
                val progress = ReadingProgress(4, mediaLinkId = file.mediaLinkId)
                server.bodies["/api/books/a/open"] = { json.encodeToString(opened(progress)) }
                reader.onReopen()
                val reopened = models.awaitModel<BookReaderScreenModel.Loaded> { it.start == ReadingPosition(4) }
                reopened.style shouldBe ReaderStyle(ReaderTheme.LIGHT, 120, hasTwoPages = true)
            }
            client.books.readerStyle() shouldBe ReaderStyle(ReaderTheme.LIGHT, 120, hasTwoPages = true)
        }

        test("a TV starts with larger text and remembers what was chosen there") {
            val server = FakeServer().apply { bodies["/api/books/a/open"] = { json.encodeToString(opened()) } }
            val client = server.client()
            val television = BookReaderScreenPresenter(client, SettingsPlatform(isTelevision = true))
            present({ television.model(BookReaderScreenProps(MetadataId("a"))) }) { models ->
                val reader = models.awaitModel<BookReaderScreenModel.Loaded>()
                reader.style shouldBe ReaderStyle(ReaderTheme.DARK, 150)
                reader.showsKeys shouldBe true
                reader.fitsWidth shouldBe false
                reader.onKeysSeen()
                reader.onFitsWidthChange(true)
                reader.onStyleChange(reader.style.resized(-5))
                models.awaitModel<BookReaderScreenModel.Loaded> { !it.showsKeys && it.fitsWidth && it.style.textSize == 100 }
            }
            present({ television.model(BookReaderScreenProps(MetadataId("a"))) }) { models ->
                val reader = models.awaitModel<BookReaderScreenModel.Loaded>()
                listOf(reader.showsKeys, reader.fitsWidth, reader.style.textSize) shouldBe listOf(false, true, 100)
            }
        }

        test("looking at a book doesn't change where the user was") {
            val server = FakeServer().apply { bodies["/api/books/a/open"] = { json.encodeToString(opened()) } }
            val presenter = BookReaderScreenPresenter(server.client())
            present({ presenter.model(BookReaderScreenProps(MetadataId("a"))) }) { models ->
                val reader = models.awaitModel<BookReaderScreenModel.Loaded>()
                reader.onPositionChange(reader.start)
            }
            server.saved().shouldBeEmpty()
        }

        test("a comic with one page is read once it was opened") {
            val isSaved = CompletableDeferred<Unit>()
            val server = FakeServer().apply {
                bodies["/api/books/a/open"] = { json.encodeToString(opened(bookFile = file.copy(length = 1))) }
                bodies["/api/books/a/progress"] = {
                    isSaved.complete(Unit)
                    json.encodeToString(ReadingProgress(isFinished = true))
                }
            }
            val presenter = BookReaderScreenPresenter(server.client())
            present({ presenter.model(BookReaderScreenProps(MetadataId("a"))) }) { models ->
                models.awaitModel<BookReaderScreenModel.Loaded>()
                isSaved.await()
            }
        }

        test("the server says why a book can't be opened") {
            val server = FakeServer().apply {
                bodies["/api/books/a/open"] = { "The book is protected" }
                statuses["/api/books/a/open"] = HttpStatusCode.UnprocessableEntity
            }
            val presenter = BookReaderScreenPresenter(server.client())
            present({ presenter.model(BookReaderScreenProps(MetadataId("a"))) }) { models ->
                val failed = models.awaitModel<BookReaderScreenModel.LoadingFailed>()
                failed.message shouldBe "The book is protected"
                server.statuses.clear()
                server.bodies["/api/books/a/open"] = { json.encodeToString(opened()) }
                failed.onRetry()
                models.awaitModel<BookReaderScreenModel.Loaded>()
            }
        }

        test("a finished book starts again and another file at about the same place") {
            opened(ReadingProgress(9, isFinished = true, mediaLinkId = file.mediaLinkId)).startPosition() shouldBe ReadingPosition(0)
            val other = ReadingProgress(1, part = 0.3f, progress = 0.55f, mediaLinkId = MediaLinkId("other"))
            opened(other).startPosition() shouldBe ReadingPosition(5)
            opened(other, file.copy(length = 0)).startPosition() shouldBe ReadingPosition(0)
        }

        test("progress is described for screen readers") {
            book().progressLabel.shouldBeNull()
            book(progress = ReadingProgress(progress = 0.254f)).progressLabel shouldBe "25% read"
            file.summary() shouldBe "Comic · 10 pages"
            file.copy(format = BookFormat.EPUB, length = 1).summary() shouldBe "EPUB · 1 chapter"
        }
    })
