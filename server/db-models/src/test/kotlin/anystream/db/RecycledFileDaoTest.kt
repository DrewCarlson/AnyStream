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
package anystream.db

import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionEventRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReplacedFileRow
import anystream.models.ContentAccess
import anystream.models.ImportStep
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.RecycledFileId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class RecycledFileDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val now = ACQUISITION_TIME

        test("only files that were moved can be restored, the newest first and without their subtitles") {
            val library = TestLibrary(db)
            val dao = RecycledFileDao(db)
            val movie = library.addMovie("movie")
            val libraryId = library.libraryId(MediaKind.MOVIE)
            dao.insert(createRecycledFile("first", libraryId, movie))
            dao.insert(createRecycledFile("second", libraryId, movie))
            dao.insert(createRecycledFile("subtitle", libraryId, movie).copy(parentId = RecycledFileId("first")))
            dao.findAll(ContentAccess.All).shouldBeEmpty()
            dao.findUnfinished().map { it.id.value }.toSet() shouldBe setOf("first", "second", "subtitle")

            dao.finish(RecycledFileId("first"), now, now + 7.days)
            dao.finish(RecycledFileId("subtitle"), now, now + 7.days)
            dao.finish(RecycledFileId("second"), now + 1.minutes, now + 8.days)
            dao.findAll(ContentAccess.All).map { it.id.value } shouldContainExactly listOf("second", "first")
            dao.findAll(ContentAccess(libraryIds = emptySet())).shouldBeEmpty()
            dao.findSubtitles(RecycledFileId("first")).map { it.id.value } shouldContainExactly listOf("subtitle")
            dao.findUnfinished().shouldBeEmpty()
            dao.findExpired(now + 7.days).map { it.id.value }.toSet() shouldBe setOf("first", "subtitle")
        }

        test("the history doesn't offer a file that is gone") {
            val library = TestLibrary(db)
            val dao = RecycledFileDao(db)
            val acquisitions = AcquisitionDao(db)
            val movie = library.addMovie("movie")
            val file = createRecycledFile("file", library.libraryId(MediaKind.MOVIE), movie)
            dao.insert(file)
            acquisitions.addEvent(
                AcquisitionEventRow(
                    happenedAt = now,
                    kind = AcquisitionEventKind.REPLACED,
                    libraryId = file.libraryId,
                    rootMetadataId = movie,
                    recycledId = file.id,
                ),
            )
            dao.delete(file.id)
            dao.find(file.id).shouldBeNull()
            acquisitions
                .findEvents(ContentAccess.All, 10)
                .events
                .single()
                .recycledId
                .shouldBeNull()
        }

        test("the file that came instead is known as long as its download is") {
            val library = TestLibrary(db)
            val dao = RecycledFileDao(db)
            val acquisitions = AcquisitionDao(db)
            val movie = library.addMovie("movie")
            val id = AcquisitionId("a")
            val new = library.addFile(movie)
            acquisitions.insert(createAcquisition("a", movie), listOf(movie))
            acquisitions.saveFiles(id, listOf(createAcquisitionFile(id, 0, listOf(movie), ImportStep.REPLACING).copy(mediaLinkId = new)))
            acquisitions.addReplaced(listOf(AcquisitionReplacedFileRow(id, MediaLinkId("old"), 0, recycledId = null, isDone = false)))
            dao.findReplacement(RecycledFileId("file")).shouldBeNull()
            acquisitions.finishReplaced(id, MediaLinkId("old"), RecycledFileId("file"))
            dao.findReplacement(RecycledFileId("file")) shouldBe new
        }
    })
