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
package anystream.library

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.util.RECYCLE_BIN
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile

class LibraryReaderTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val reader by bindForTest({ LibraryReader(MediaLinkDao(db), LibraryDao(db), fs) })

        test("the recycle bin and unfinished files aren't offered") {
            val root = fs.getPath("/movies")
            root.resolve(RECYCLE_BIN).createDirectories()
            root.resolve("Movie").createDirectories()
            root.resolve("movie.mkv").createFile()
            root.resolve("movie.mkv.tmp").createFile()

            val list = reader.listFiles("/movies", showFiles = true)
            list.folders shouldBe listOf("/movies/Movie")
            list.files shouldBe listOf("/movies/movie.mkv")
        }
    })
