/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
import io.kotest.matchers.shouldBe

class ThemeMusicTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })

        test("a show has the music of a folder above its files, but not the one of the library") {
            val root = library.addDirectory(MediaKind.TV)
            val show = libraryDao.insertDirectory(root.id, root.libraryId, "${root.filePath}/Show")
            val season = libraryDao.insertDirectory(show.id, root.libraryId, "${root.filePath}/Show/Season 1")
            val showId = library.addShow("show", mapOf(1 to 1), hasFile = { _, _ -> false })
            library.addFile(MetadataId("show-s1e1"), showId, directory = season)

            libraryDao.saveTheme(root.id, "/library.mp3")
            libraryDao.findTheme(showId, ContentAccess.All) shouldBe null
            libraryDao.saveTheme(show.id, "/show.mp3")
            libraryDao.findTheme(showId, ContentAccess.All) shouldBe "/show.mp3"
            libraryDao.saveTheme(season.id, "/season.mp3")
            libraryDao.saveTheme(season.id, "/other.mp3")
            libraryDao.findTheme(showId, ContentAccess.All) shouldBe "/other.mp3"
            libraryDao.saveTheme(season.id, null)
            libraryDao.findTheme(showId, ContentAccess.All) shouldBe "/show.mp3"
        }

        test("the music of a movie is only for those who may see one of its files") {
            val root = library.addDirectory(MediaKind.MOVIE)
            val folder = libraryDao.insertDirectory(root.id, root.libraryId, "${root.filePath}/Movie")
            val movie = library.addMovie("movie", hasFile = false, minAge = 16)
            val file = library.addFile(movie, directory = folder)
            val other = library.addDirectory(MediaKind.MOVIE)
            libraryDao.saveTheme(folder.id, "/movie.mp3")

            libraryDao.findTheme(movie, ContentAccess(libraryIds = setOf(root.libraryId))) shouldBe "/movie.mp3"
            libraryDao.findTheme(movie, ContentAccess(libraryIds = setOf(other.libraryId))) shouldBe null
            libraryDao.findTheme(movie, ContentAccess(maxAge = 16)) shouldBe "/movie.mp3"
            libraryDao.findTheme(movie, ContentAccess(maxAge = 12)) shouldBe null

            mediaLinkDao.deleteByBasePath("/media/$file")
            libraryDao.findTheme(movie, ContentAccess.All) shouldBe null
        }
    })
