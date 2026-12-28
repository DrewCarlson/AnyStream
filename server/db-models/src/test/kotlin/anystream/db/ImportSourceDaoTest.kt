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

import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.MediaKind
import anystream.models.SuggestReason
import anystream.models.WantedVersionRow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.jooq.exception.DataAccessException
import kotlin.time.Duration.Companion.hours

class ImportSourceDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        val now = ACQUISITION_TIME

        test("a program is found by its address and can be forgotten") {
            val dao = ImportSourceDao(db)
            val radarr = createImportSource()
            val prowlarr = createImportSource(ImportProgram.PROWLARR).copy(createdAt = now + 1.hours)
            dao.save(prowlarr)
            dao.save(radarr)
            val changed = radarr.copy(version = "5.1", startedAt = now, importedAt = now, folders = emptyList())
            dao.save(changed)
            dao.findAll() shouldBe listOf(changed, prowlarr)
            dao.find(radarr.id) shouldBe changed
            dao.find(ImportProgram.RADARR, radarr.address) shouldBe changed
            dao.find(ImportProgram.PROWLARR, radarr.address).shouldBeNull()

            dao.delete(radarr.id) shouldBe true
            dao.delete(radarr.id) shouldBe false
            dao.findAll() shouldBe listOf(prowlarr)
        }

        test("what was taken over is replaced and goes with its program") {
            val dao = ImportSourceDao(db)
            val source = createImportSource()
            dao.save(source)
            val movie = ImportRecordRow(source.id, ImportRecordKind.MOVIE, "603", "version", "{}", null, now)
            val file = movie.copy(kind = ImportRecordKind.FILE, localId = null, value = null, problem = "It's gone.")
            dao.saveRecords(listOf(movie, file))
            dao.saveRecords(listOf(movie.copy(localId = "other", updatedAt = now + 1.hours)))
            dao.findRecords(source.id) shouldContainExactlyInAnyOrder listOf(movie.copy(localId = "other", updatedAt = now + 1.hours), file)
            dao.delete(source.id) shouldBe true
            dao.findRecords(source.id).shouldBeEmpty()
        }

        test("titles are handed over and back, and never lose their program by accident") {
            val dao = ImportSourceDao(db)
            val wanted = WantedTitleDao(db)
            val items = WantedItemDao(db)
            val library = TestLibrary(db)
            val source = createImportSource()
            dao.save(source)

            suspend fun add(name: String) =
                createWantedVersion(library.addMovie(name, hasFile = false), library.libraryId(MediaKind.MOVIE))
                    .copy(managedBy = source.id.takeIf { name == "taken" })
                    .also { wanted.add(createWantedTitle(it.metadataId), it) }
            val taken = add("taken")
            val own = add("own")
            dao.saveRecords(listOf(ImportRecordRow(source.id, ImportRecordKind.MOVIE, "603", taken.id.value, updatedAt = now)))
            dao.findManaged(source.id) shouldBe listOf(taken)
            dao.delete(source.id) shouldBe false
            shouldThrow<DataAccessException> { db.execute("DELETE FROM import_source") }

            val item = createWantedItem(taken).copy(suggestsBecause = SuggestReason.EXISTING)
            dao.handOver(source.id, now, listOf(item))
            dao.findManaged(source.id).shouldBeEmpty()
            dao.find(source.id)?.handedOverAt shouldBe now
            items.find(taken.id, taken.metadataId) shouldBe item

            dao.handBack(source.id)
            dao.findManaged(source.id) shouldBe listOf(taken)
            wanted.findVersion(own.id) shouldBe own
            dao.find(source.id)?.handedOverAt.shouldBeNull()
        }

        test("shows are handed back as well") {
            val dao = ImportSourceDao(db)
            val wanted = WantedTitleDao(db)
            val library = TestLibrary(db)
            val source = createImportSource(ImportProgram.SONARR)
            dao.save(source)

            suspend fun add(name: String): WantedVersionRow {
                val show = library.addShow(name, mapOf(1 to 1), hasFile = { _, _ -> false })
                return createWantedVersion(show, library.libraryId(MediaKind.TV)).also { wanted.add(createWantedTitle(show), it) }
            }
            val taken = add("taken")
            val own = add("own")
            // Files have their own ids there, which must never be taken for those of a version.
            dao.saveRecords(
                listOf(
                    ImportRecordRow(source.id, ImportRecordKind.SHOW, "81189", taken.id.value, updatedAt = now),
                    ImportRecordRow(source.id, ImportRecordKind.FILE, "81189", own.id.value, updatedAt = now),
                ),
            )
            dao.handBack(source.id)
            dao.findManaged(source.id) shouldBe listOf(taken.copy(managedBy = source.id))
            wanted.findVersion(own.id) shouldBe own
        }
    })
