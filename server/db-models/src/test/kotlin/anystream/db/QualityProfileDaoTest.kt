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

import anystream.models.MediaKind
import anystream.models.QualityProfileId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

class QualityProfileDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        test("four profiles are included") {
            val dao = QualityProfileDao(db)
            dao.findAll().map { it.name } shouldContainExactly listOf("1080p", "4K", "720p", "Any")
            dao.findDefault()?.name shouldBe "1080p"
        }

        test("only one profile is the default, and it can't be removed") {
            val dao = QualityProfileDao(db)
            val own = checkNotNull(dao.findDefault()).copy(id = QualityProfileId("own"), name = "Own")
            dao.save(own)
            dao.findDefault() shouldBe own
            dao.findAll().filter { it.isDefault }.map { it.id } shouldContainExactly listOf(own.id)

            dao.delete(own.id) shouldBe false
            dao.save(own.copy(isDefault = false))
            dao.delete(own.id) shouldBe true
            dao.find(own.id) shouldBe null
        }

        test("a profile in use can't be removed") {
            val dao = QualityProfileDao(db)
            val libraryDao = LibraryDao(db)
            libraryDao.insertDefaultLibraries()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val movie = TestLibrary(db).addMovie("title", hasFile = false)
            val profile = dao.findAll().last()
            db.execute(
                "INSERT INTO wanted_title (metadata_id, is_monitored, added_at) VALUES (?, TRUE, ?)",
                movie.value,
                "2026-12-27T10:00:00Z",
            )
            db.execute(
                "INSERT INTO wanted_version (id, metadata_id, library_id, quality_profile_id, created_at) VALUES ('v', ?, ?, ?, ?)",
                movie.value,
                library.id.value,
                profile.id.value,
                "2026-12-27T10:00:00Z",
            )
            dao.delete(profile.id) shouldBe false

            db.execute("DELETE FROM wanted_title")
            dao.delete(profile.id) shouldBe true
        }
    })
