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

import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class LibraryImportDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        test("the settings of a library are replaced and deleted") {
            val libraryId = TestLibrary(db).libraryId(MediaKind.MOVIE)
            val dao = LibraryImportDao(db)
            val settings = LibraryImportRow(
                libraryId = libraryId,
                titleFolderPattern = "folder",
                filePattern = "file",
                dailyFilePattern = "daily",
                colonStyle = ColonStyle.SMART,
                episodeStyle = EpisodeStyle.PREFIXED_RANGE,
            )
            dao.save(settings)
            val changed = settings.copy(filePattern = "other", dailyFilePattern = null)
            dao.save(changed)
            dao.find(libraryId) shouldBe changed
            dao.delete(libraryId) shouldBe true
            dao.delete(libraryId) shouldBe false
            dao.findAll().shouldBeEmpty()
        }

        test("a movie has the name of its collection") {
            val dao = LibraryImportDao(db)
            val movie = TestLibrary(db).addMovie("movie")
            db.execute("UPDATE metadata SET remote_id = 'tmdb:movie:1' WHERE id = 'movie'")
            dao.findCollectionName(movie).shouldBeNull()
            db.execute("INSERT INTO metadata_collection (id, remote_id, name) VALUES ('c', 'tmdb:collection:1', 'Collection')")
            db.execute("INSERT INTO metadata_collection_item (collection_id, remote_id) VALUES ('c', 'tmdb:movie:1')")
            dao.findCollectionName(movie) shouldBe "Collection"
            dao.findCollectionName(MetadataId("missing")).shouldBeNull()
        }
    })
