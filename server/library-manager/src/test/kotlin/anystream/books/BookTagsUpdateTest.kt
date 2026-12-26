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
package anystream.books

import anystream.audiobook.AudiobookLibrary
import anystream.audiobook.AudiobookTagReader
import anystream.db.AudiobookFileDao
import anystream.db.AudiobookTags
import anystream.db.BookFileDao
import anystream.db.BookInfo
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.BookFormat
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.nio.file.Path

class BookTagsUpdateTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        test("the files of existing books are read again once") {
            val titles = TestLibrary(db)
            val mediaLinkDao = MediaLinkDao(db)
            val libraryDao = LibraryDao(db)
            val bookFiles = BookFileDao(db)
            val audiobookFiles = AudiobookFileDao(db)
            val good = titles.addBook("good")
            val damaged = titles.addBook("damaged")
            val audiobook = titles.addAudiobook("audiobook")
            db.execute("UPDATE book_link SET reader_version = 0")
            db.execute("UPDATE audiobook_file SET reader_version = 0")
            // Added after the update.
            titles.addBook("new")

            suspend fun pathOf(id: MetadataId) = mediaLinkDao.findByMetadataId(id, ContentAccess.All).single().filePath
            val damagedPath = pathOf(damaged)
            val reader = mockk<BookReader> {
                coEvery { read(any(), any()) } answers {
                    if (firstArg<Path>().toString() == damagedPath) throw BookException("The file is damaged")
                    ReadBook(BookInfo(BookFormat.EPUB, "Other", publisher = "Publisher", language = "deu"), cover = null)
                }
            }
            val tagReader = mockk<AudiobookTagReader> {
                coEvery { read(any(), any()) } returns AudiobookTags("Other", publisher = "Publisher", language = "fra")
            }

            suspend fun update() =
                BookTagsUpdate(
                    bookFiles = bookFiles,
                    audiobookFiles = audiobookFiles,
                    mediaLinkDao = mediaLinkDao,
                    books = BookLibrary(bookFiles, mediaLinkDao, libraryDao, reader, mockk(), mockk(), fs),
                    audiobooks = AudiobookLibrary(audiobookFiles, mediaLinkDao, libraryDao, tagReader, mockk(), fs),
                ).run()

            update()
            db.fetch("SELECT metadata_id, publisher, language FROM book_title ORDER BY metadata_id").map { it.intoList() } shouldBe
                listOf(listOf("damaged", null, null), listOf("good", "Publisher", "deu"), listOf("new", null, null))
            db.fetch("SELECT metadata_id, publisher, language FROM audiobook_title").map { it.intoList() } shouldBe
                listOf(listOf(audiobook.value, "Publisher", "fra"))
            // They stay the same books.
            mediaLinkDao.findByMetadataId(good, ContentAccess.All).size shouldBe 1
            MetadataDao(db)
                .findLibraryFilters(MediaType.BOOK, titles.libraryId(MediaKind.BOOK), ContentAccess.All)
                .audioLanguages shouldBe listOf("deu")

            // Only what couldn't be read is tried again after a restart.
            update()
            coVerify(exactly = 3) { reader.read(any(), any()) }
            coVerify(exactly = 1) { tagReader.read(any(), any()) }
        }
    })
