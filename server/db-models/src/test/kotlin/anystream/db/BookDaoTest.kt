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
package anystream.db

import anystream.models.ContentAccess
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.Book
import anystream.models.api.BookFormat
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

private val USER = UserId("user")

class BookDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val books by bindForTest({ BookDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db)) })

        beforeTest {
            library.addUser("user")
            library.addUser("other")
        }

        fun List<Book>.ids() = map { it.id.value }

        test("books are sorted and read in pages") {
            library.addBook("b", author = "z")
            library.addBook("A", author = "y")
            library.addBook("c", author = null)
            val id = library.libraryId(MediaKind.BOOK)

            suspend fun find(
                query: LibraryQuery = LibraryQuery(),
                limit: Int = 0,
                offset: Int = 0,
            ) = books.findBooks(id, ContentAccess.All, USER, query, limit = limit, offset = offset)
            find().books.ids() shouldBe listOf("A", "b", "c")
            find(LibraryQuery(LibrarySort.ARTIST)).books.ids() shouldBe listOf("A", "b", "c")
            find(limit = 1, offset = 1).run {
                this.books.ids() shouldBe listOf("b")
                total shouldBe 3
            }
        }

        test("a series has its books in their order") {
            library.addBook("ten", author = "a", series = "Series", number = "10")
            library.addBook("two", author = "a", series = "Series", number = "2")
            library.addBook("without", author = "a", series = "Series")
            library.addBook("single")
            val id = library.libraryId(MediaKind.BOOK)
            books.findBooks(id, ContentAccess.All, USER, series = "Series").books.ids() shouldBe listOf("two", "ten", "without")
            books.findSeries(id, ContentAccess.All).run {
                total shouldBe 1
                series.single().run { listOf(name, author, bookCount) shouldBe listOf("Series", "a", 3) }
            }
            books.findBook(MetadataId("ten"), ContentAccess.All, USER)?.series?.ids() shouldBe listOf("two", "ten", "without")
        }

        test("only what the user can see is found") {
            library.addBook("shown", series = "Series", minAge = 6)
            library.addBook("adult", series = "Series", minAge = 18)
            val id = library.libraryId(MediaKind.BOOK)
            val access = ContentAccess(setOf(id), maxAge = 12)
            books.findBooks(id, access, USER).books.ids() shouldBe listOf("shown")
            books
                .findSeries(id, access)
                .series
                .single()
                .bookCount shouldBe 1
            books.findBook(MetadataId("shown"), access, USER)?.series?.ids() shouldBe listOf("shown")
            books.findBook(MetadataId("adult"), access, USER).shouldBeNull()
            books.findRecentBooks(10, access, USER).ids() shouldBe listOf("shown")
            books.setFinished(USER, MetadataId("adult"), isFinished = true)
            books.findCurrentlyReading(10, access, USER).shouldBeEmpty()

            suspend fun search(text: String) = SearchableContentDao(db).search("\"$text\"*", MediaType.BOOK, 10, access).map { it.value }
            search("shown") shouldBe listOf("shown")
            search("adult").shouldBeEmpty()
        }

        test("every user has their own progress") {
            val id = library.addBook("epub", length = 4)
            val comic = library.addBook("comic", format = BookFormat.COMIC, length = 4)

            suspend fun save(
                book: MetadataId,
                position: Int,
                part: Float = 0f,
            ) = books.saveProgress(USER, book, books.findFiles(book, ContentAccess.All).first(), position, part)

            suspend fun progress(
                book: MetadataId,
                user: UserId = USER,
            ) = books
                .findBook(book, ContentAccess.All, user)
                .shouldNotBeNull()
                .book.progress
            progress(id).shouldBeNull()
            save(id, position = 1, part = 0.5f).progress shouldBe 0.375f
            progress(id).shouldNotBeNull().run { listOf(position, part, isFinished) shouldBe listOf(1, 0.5f, false) }
            progress(id, UserId("other")).shouldBeNull()
            save(comic, position = 1).progress shouldBe 0.5f
            books.findCurrentlyReading(10, ContentAccess.All, USER).ids().toSet() shouldBe setOf("epub", "comic")
            books.findCurrentlyReading(10, ContentAccess.All, UserId("other")).shouldBeEmpty()

            // Nobody scrolls to the last line, but the last page of a comic is the end.
            save(id, position = 3, part = 0.2f).isFinished shouldBe false
            save(id, position = 3, part = 0.95f).isFinished shouldBe true
            save(comic, position = 99).run { listOf(position, isFinished) shouldBe listOf(3, true) }
            books.findCurrentlyReading(10, ContentAccess.All, USER).shouldBeEmpty()

            books.setFinished(USER, id, isFinished = false)
            progress(id).shouldBeNull()
            books.setFinished(USER, id, isFinished = true)
            progress(id)?.isFinished shouldBe true
        }

        test("the progress follows a file that is replaced by its copy in another book") {
            val old = library.addBook("old", format = BookFormat.PDF)
            val copy = library.addBook("copy", format = BookFormat.PDF)
            val oldFile = books.findFiles(old, ContentAccess.All).single()
            val newFile = books.findFiles(copy, ContentAccess.All).single()
            val other = UserId("other")
            listOf(USER, other).forEach { books.saveProgress(it, old, oldFile, position = 5, part = 0f) }
            books.saveProgress(other, copy, newFile, position = 7, part = 0f)

            MediaLinkDao(db).mergeInto(oldFile.mediaLinkId, newFile.mediaLinkId, RenamedTitle.CHECK) shouldBe true

            suspend fun position(user: UserId) =
                books
                    .findBook(copy, ContentAccess.All, user)
                    ?.book
                    ?.progress
                    ?.position
            position(USER) shouldBe 5
            position(other) shouldBe 7
            books.findCurrentlyReading(10, ContentAccess.All, USER).ids() shouldBe listOf("copy")
        }

        test("the best file comes first and the progress outlives its file") {
            val id = library.addBook("book", format = BookFormat.PDF, length = 100)
            val epub = library.addBookFile(id, BookFormat.EPUB, length = 2)
            val files = books.findFiles(id, ContentAccess.All)
            files.map { it.format } shouldBe listOf(BookFormat.EPUB, BookFormat.PDF)
            books.saveProgress(USER, id, files.first(), position = 1, part = 0f)
            db.execute("DELETE FROM media_link WHERE id = ?", epub.value)
            books.findBook(id, ContentAccess.All, USER)?.book?.progress.shouldNotBeNull().run {
                mediaLinkId.shouldBeNull()
                progress shouldBe 0.5f
            }
        }
    })
