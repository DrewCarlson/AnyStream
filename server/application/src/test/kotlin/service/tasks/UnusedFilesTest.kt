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
package anystream.service.tasks

import anystream.books.BookAuthorImages
import anystream.books.ConvertedBooks
import anystream.books.PdfPages
import anystream.db.MediaLinkDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.jobs.PreviewStore
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.PersonImageStore
import anystream.models.api.BackupReason
import anystream.models.api.BackupsResponse
import anystream.models.api.DatabaseBackup
import anystream.service.backup.DatabaseBackups
import anystream.service.stream.subtitle.SubtitleExtractor
import anystream.util.RemovedFiles
import anystream.util.TooManyUnusedFilesException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

class UnusedFilesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val images = mockk<MetadataImageStore>()
        val people = mockk<PersonImageStore>()
        val authors = mockk<BookAuthorImages>()
        val subtitles = mockk<SubtitleExtractor>()
        val backups = mockk<DatabaseBackups>()
        val files by bindForTest({
            val data = fs.getPath("/data")
            val books = ConvertedBooks(data)
            UnusedFiles(images, people, authors, books, PdfPages(data), PreviewStore(data), subtitles, MediaLinkDao(db), backups, db, fs)
        })

        beforeTest {
            clearMocks(images, people, authors, subtitles, backups)
            coEvery { images.removeUnused(any(), any()) } returns RemovedFiles(1, 1)
            coEvery { people.removeUnused(any(), any()) } returns RemovedFiles()
            coEvery { authors.removeUnused(any(), any()) } returns RemovedFiles()
            coEvery { subtitles.removeUnused(any(), any(), any()) } returns RemovedFiles()
            coEvery { backups.get() } returns BackupsResponse(emptyList(), "/backups")
        }

        fun verifyRuns(count: Int) {
            coVerify(exactly = count) {
                images.removeUnused(any(), any())
                people.removeUnused(any(), any())
                authors.removeUnused(any(), any())
                subtitles.removeUnused(any(), any(), any())
            }
        }

        test("a failure doesn't stop the others") {
            TestLibrary(db).addMovie("movie")
            files.remove(isRequested = false)
            verifyRuns(1)

            coEvery { images.removeUnused(any(), any()) } throws IOException("secret path")
            coEvery { people.removeUnused(any(), any()) } throws TooManyUnusedFilesException(60, 100)
            coEvery { authors.removeUnused(any(), any()) } returns RemovedFiles(2, 1)
            coEvery { subtitles.removeUnused(any(), any(), any()) } returns RemovedFiles(3, 1)
            var removed = 0
            val message = shouldThrow<IllegalStateException> { files.remove(isRequested = false) { removed += it } }.message.orEmpty()
            removed shouldBe 5
            message shouldContain "Couldn't delete unused title artwork."
            message shouldContain "60 of 100 files with images of people are unused."
            message shouldNotContain "secret"
            verifyRuns(2)
        }

        test("nothing is deleted while the database is empty") {
            files.remove(isRequested = true)
            verifyRuns(0)
        }

        test("nothing is deleted soon after a backup was restored, unless a user wants that") {
            TestLibrary(db).addMovie("movie")

            fun restore(age: Int) {
                val backup = DatabaseBackup("a", Clock.System.now() - age.days, 1, BackupReason.BEFORE_RESTORE)
                coEvery { backups.get() } returns BackupsResponse(listOf(backup), "/backups")
            }
            restore(age = 1)
            files.remove(isRequested = false)
            verifyRuns(0)
            files.remove(isRequested = true)
            verifyRuns(1)
            restore(age = 8)
            files.remove(isRequested = false)
            verifyRuns(2)
        }
    })
