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

import anystream.db.BookDetails
import anystream.db.BookDetailsDao
import anystream.db.StoredBookAuthor
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.music.MusicCoverReader
import anystream.util.RemovedFiles
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

class BookAuthorImagesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val coverReader = mockk<MusicCoverReader> { coEvery { read(any()) } answers { firstArg<Path>().readBytes() } }

        test("the pictures of authors without a book are deleted") {
            val dao = BookDetailsDao(db)
            val images = BookAuthorImages(fs.getPath("/data"), coverReader, dao)
            val book = TestLibrary(db).addBook("book")

            fun Path.makeOld() = setLastModifiedTime(FileTime.fromMillis((Clock.System.now() - 2.days).toEpochMilliseconds()))

            suspend fun addAuthor(
                id: String,
                pictureId: Int,
            ): Path {
                images.save(id, pictureId, "photo".encodeToByteArray()) shouldBe true
                dao.saveAuthor(StoredBookAuthor(id, id, pictureId = pictureId))
                return images.find(id, pictureId).shouldNotBeNull().apply { makeOld() }
            }

            fun Path.addSibling(name: String): Path =
                resolveSibling(name).apply {
                    writeText("12")
                    makeOld()
                }

            val used = addAuthor("OL1A", 7)
            val scaled = used.addSibling("7-300.jpg")
            val replaced = used.addSibling("6.jpg")
            val unfinished = used.addSibling("author123.tmp")
            val unknown = used.addSibling("notes.txt")
            val unused = addAuthor("OL2A", 8)
            unused.addSibling("8-180.jpg")
            dao.save(book, BookDetails(lookedUp = "book"), listOf("OL1A"))

            images.removeUnused(Clock.System.now() - 3.days, allowsMany = false) shouldBe RemovedFiles()
            images.removeUnused(Clock.System.now() - 1.days, allowsMany = false) shouldBe RemovedFiles(4, 11)
            listOf(used, scaled, unknown).all { it.exists() } shouldBe true
            listOf(replaced, unfinished, unused.parent).none { it.exists() } shouldBe true
            images.find("OL2A", 8).shouldBeNull()
        }
    })
