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
package anystream.acquisition.wanted

import anystream.acquisition.importing.ImportFixture
import anystream.db.DeletedTitleDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.MEDIA_LINK
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull

class DeletedTitlesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val fixture by bindForTest({ ImportFixture(db, fs) })

        test("a missing file was only deleted when its disk is there") {
            val library = TestLibrary(db)
            val movies = listOf("deleted", "missing", "present", "never").map { library.addMovie(it, hasFile = false) }

            suspend fun setMissing(id: MediaLinkId) =
                db
                    .update(MEDIA_LINK)
                    .set(MEDIA_LINK.MISSING_SINCE, 1L)
                    .where(MEDIA_LINK.ID.eq(id))
                    .awaitFirstOrNull()
            fixture.links.deleteById(library.addFile(movies[0]))
            setMissing(library.addFile(movies[1]))
            setMissing(library.addFile(movies[2]))
            library.addFile(movies[2])
            val titles = DeletedTitles(DeletedTitleDao(db), fixture.libraries, fixture.library, fs)

            titles.find(movies).map { it.value }.toSet() shouldBe setOf("deleted", "missing")
            fixture.library.isConnected = false
            titles.find(movies) shouldBe setOf(MetadataId("deleted"))
            titles.find(emptyList()).shouldBeEmpty()
        }
    })
