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
package anystream.books

import anystream.db.BookDao
import anystream.db.BookFileDao
import anystream.db.BookInfo
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.metadata.core.MetadataImageStore
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.Book
import anystream.models.api.BookFormat
import anystream.music.MusicCoverReader
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeText

private val USER = UserId("user")

class BookLibraryTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val bookDao by bindForTest({ BookDao(db, MetadataDao(db), TagsDao(db), mediaLinkDao) })
        val images by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })
        val books = mutableMapOf<String, ReadBook>()
        val library by bindForTest({
            val reader = mockk<BookReader> {
                coEvery { read(any(), any()) } answers {
                    books[firstArg<Path>().name] ?: throw BookException("The file is damaged")
                }
            }
            val coverReader = mockk<MusicCoverReader> {
                coEvery { read(any()) } answers { firstArg<Path>().readBytes() }
            }
            BookLibrary(BookFileDao(db), mediaLinkDao, libraryDao, reader, images, coverReader, fs)
        })
        var libraryId = LibraryId("")

        beforeTest {
            books.clear()
            libraryDao.insertDefaultLibraries()
            libraryId = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.BOOK }.id
            fs.getPath("/books").createDirectories()
            libraryDao.insertDirectory(null, libraryId, "/books")
            TestLibrary(db).addUser(USER.value)
        }

        suspend fun link(name: String): MediaLink {
            val path = "/books/$name"
            mediaLinkDao.findByFilePath(path)?.let { return it }
            val file = fs.getPath(path).apply { writeText(name) }
            val link = file.toMediaLink(MediaKind.BOOK, Descriptor.BOOK, libraryDao.fetchDirectoryByPath("/books").shouldNotBeNull().id)
            mediaLinkDao.insertLink(link)
            return link
        }

        /** Adds a file, or reads it again. */
        suspend fun add(
            name: String,
            info: BookInfo,
            cover: String? = null,
        ): MetadataId {
            books[name] = ReadBook(info, cover?.encodeToByteArray())
            return library.add(link(name)).shouldBeInstanceOf<BookFileResult.Added>().bookId
        }

        suspend fun all(): List<Book> = bookDao.findBooks(libraryId, ContentAccess.All, USER).books

        suspend fun formats(id: MetadataId) = bookDao.findFiles(id, ContentAccess.All).map { it.format }

        test("a MOBI file of a book that is also there as EPUB comes after it") {
            val mobi = BookInfo(BookFormat.EPUB, "Teh Title", "An Author", description = "About it", isConverted = true)
            val id = add("a.mobi", mobi)
            add("a.epub", mobi.copy(title = "The Title", description = "", isConverted = false)) shouldBe id
            add("b.azw3", mobi.copy(title = "The Title")) shouldBe id
            all().single().title shouldBe "The Title"
            bookDao.findFiles(id, ContentAccess.All).map { it.label } shouldBe listOf("EPUB", "MOBI", "AZW3")
        }

        test("the files of a book in several formats belong together") {
            val epub = BookInfo(BookFormat.EPUB, "The Title", "An Author", "Series", "2", 1999, listOf("Fantasy"), length = 12)
            val pdf = add("a.pdf", BookInfo(BookFormat.PDF, "a", description = "About it", length = 300), cover = "pdf")
            // The PDF says nothing about itself, but has the same name.
            add("a.epub", epub, cover = "epub") shouldBe pdf
            // The same names in another file.
            add("b.pdf", epub.copy(format = BookFormat.PDF)) shouldBe pdf
            formats(pdf) shouldBe listOf(BookFormat.EPUB, BookFormat.PDF, BookFormat.PDF)

            val book = all().single()
            mediaLinkDao.findByFilePath("/books/a.epub")?.rootMetadataId shouldBe pdf
            book.run { listOf(title, author, series, number, year) } shouldBe listOf("The Title", "An Author", "Series", "2", 1999)
            bookDao.findBook(pdf, ContentAccess.All, USER).shouldNotBeNull().run {
                description shouldBe "About it"
                genres.map { it.name } shouldBe listOf("Fantasy")
            }
            images
                .get(pdf, ImageType.POSTER)
                ?.path
                ?.readBytes()
                ?.decodeToString() shouldBe "epub"
        }

        test("a book keeps where it was read when its names are corrected") {
            val id = add("a.epub", BookInfo(BookFormat.EPUB, "Teh Title", length = 10))
            bookDao.saveProgress(USER, id, bookDao.findFiles(id, ContentAccess.All).single(), position = 4, part = 0.5f)
            add("a.epub", BookInfo(BookFormat.EPUB, "The Title", length = 10)) shouldBe id
            all().single().run {
                title shouldBe "The Title"
                progress?.position shouldBe 4
            }
        }

        test("a file that turns out to be another book moves there") {
            val one = add("a.epub", BookInfo(BookFormat.EPUB, "One"))
            val two = add("b.epub", BookInfo(BookFormat.EPUB, "Two"))
            add("a.epub", BookInfo(BookFormat.EPUB, "Two")) shouldBe two
            all().map { it.id } shouldBe listOf(two)
            MetadataDao(db).find(one).shouldBeNull()
        }

        test("users go on in the book that a file moves to, unless they have read that one later") {
            TestLibrary(db).addUser("other")

            suspend fun MetadataId.readTo(
                position: Int,
                user: UserId = USER,
            ) = bookDao.saveProgress(user, this, bookDao.findFiles(this, ContentAccess.All).first(), position, part = 0f)

            val wrong = BookInfo(BookFormat.EPUB, "Wrong", length = 10)
            val right = wrong.copy(title = "Right")
            val book = add("b.epub", right)
            book.readTo(2)
            add("a.epub", wrong).run {
                readTo(6)
                readTo(7, UserId("other"))
            }
            add("a.epub", right) shouldBe book
            all().single().progress?.position shouldBe 6
            bookDao
                .findBooksById(listOf(book), UserId("other"))
                .single()
                .progress
                ?.position shouldBe 7

            add("c.epub", wrong).readTo(1)
            book.readTo(8)
            add("c.epub", right) shouldBe book
            all().single().progress?.position shouldBe 8
        }

        test("the issues of a comic are sorted by their number") {
            listOf("10", "9", "1.5").forEach { number ->
                add("$number.cbz", BookInfo(BookFormat.COMIC, "Saga #$number", series = "Saga", number = number))
            }
            all().map { it.number } shouldBe listOf("1.5", "9", "10")
            bookDao.findSeries(libraryId, ContentAccess.All).series.single().run {
                name shouldBe "Saga"
                bookCount shouldBe 3
            }
        }

        test("another run of a comic with the same number is another title") {
            val issue = BookInfo(BookFormat.COMIC, "Batman #1", series = "Batman", number = "1", year = 1940)
            val old = add("old.cbz", issue)
            add("new.cbz", issue.copy(year = 2011)) shouldNotBe old
            add("copy.cbz", issue) shouldBe old
        }

        test("damaged and changed files add nothing") {
            library.add(link("broken.pdf")) shouldBe BookFileResult.Unreadable("The file is damaged")
            val gone = link("gone.epub")
            books["gone.epub"] = ReadBook(BookInfo(BookFormat.EPUB, "Gone"), null)
            fs.getPath("/books/gone.epub").deleteExisting()
            library.add(gone.copy(filePath = "/books/old/gone.epub")) shouldBe BookFileResult.Outdated
            all() shouldHaveSize 0
        }
    })
