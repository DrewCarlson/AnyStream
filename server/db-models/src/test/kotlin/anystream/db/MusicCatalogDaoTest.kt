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

import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe

class MusicCatalogDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val catalog by bindForTest({ MusicCatalogDao(db) })
        val children = ContentAccess(maxAge = 12)

        suspend fun ids(
            access: ContentAccess = ContentAccess.All,
            limit: Int = 10,
            offset: Int = 0,
        ) = catalog.findTrackIds(access, limit, offset).map(MetadataId::value)

        test("all tracks with a file that the user can see are read in pages") {
            library.addAlbum("album", tracks = 2, minAge = 6)
            library.addAlbum("adult", minAge = 18)
            library.addAudiobook("book")
            library.addMovie("movie")
            ids() shouldContainExactlyInAnyOrder listOf("album-1", "album-2", "adult-1")
            (0..3).flatMap { ids(limit = 1, offset = it) } shouldBe ids()
            ids(children) shouldBe listOf("album-1", "album-2")
            ids(ContentAccess(setOf(library.libraryId(MediaKind.MOVIE)))).shouldBeEmpty()

            db.execute("UPDATE media_link SET missing_since = '2026-01-01T00:00:00Z' WHERE metadata_id = 'album-1'")
            ids(children) shouldBe listOf("album-2")
        }

        test("genres count the albums and tracks that the user can see") {
            library.addAlbum("album", tracks = 2, minAge = 6)
            library.addAlbum("adult", minAge = 18)
            val files = MusicFileDao(db)
            files.addGenres(MetadataId("album"), listOf("Rock", "Pop"))
            files.addGenres(MetadataId("adult"), listOf("Rock", "Metal"))

            suspend fun genres(access: ContentAccess) = catalog.findGenres(access).map { Triple(it.name, it.albumCount, it.trackCount) }
            genres(ContentAccess.All) shouldBe listOf(Triple("Metal", 1, 1), Triple("Pop", 1, 2), Triple("Rock", 2, 3))
            genres(children) shouldBe listOf(Triple("Pop", 1, 2), Triple("Rock", 1, 2))
        }

        test("genres don't count tracks without a file") {
            library.addAlbum("album", tracks = 2)
            MusicFileDao(db).addGenres(MetadataId("album"), listOf("Rock"))
            db.execute("UPDATE media_link SET missing_since = '2026-01-01T00:00:00Z' WHERE metadata_id = 'album-1'")
            catalog.findGenres(ContentAccess.All).map { Triple(it.name, it.albumCount, it.trackCount) } shouldBe
                listOf(Triple("Rock", 1, 1))
        }
    })
