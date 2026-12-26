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
package anystream.media

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.observability.testMediaChangeNotifier
import anystream.media.scanner.MediaFileScanner
import anystream.models.Directory
import anystream.models.MediaKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText

class SkippedFilesTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val fs by bindFileSystem()
        val scanner by bindForTest({ MediaFileScanner(MediaLinkDao(db), libraryDao, MetadataDao(db), fs, testMediaChangeNotifier()) })

        suspend fun addRoot(
            kind: MediaKind,
            files: List<String>,
        ): Directory {
            libraryDao.insertDefaultLibraries()
            val path = "/${kind.name.lowercase()}"
            fs.getPath(path).createDirectories()
            files.forEach { file -> fs.getPath("$path/$file").apply { parent.createDirectories() }.writeText(file) }
            return libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first { it.mediaKind == kind }.id, path)
        }

        test("the files with unsupported types are counted for the folder of the library") {
            val files = listOf("A/Book.epub", "A/Extra.ZIP", "A/B/Old.zip", "Notes.docx", "Sound.mp3") +
                listOf("cover.jpg", "metadata.opf", "read.txt", "book.nfo", ".hidden.zip", "Thumbs.db", "no extension")
            val root = addRoot(MediaKind.BOOK, files)
            val movies = addRoot(MediaKind.MOVIE, listOf("Movie/Movie.mkv"))
            scanner.scan(root)
            scanner.scan(movies)
            libraryDao.findSkippedFiles() shouldBe mapOf(root.id to mapOf("zip" to 2, "docx" to 1, "mp3" to 1))

            fs.getPath("/book/Notes.docx").deleteExisting()
            fs.getPath("/book/A/B").deleteRecursively()
            scanner.scan(root)
            libraryDao.findSkippedFiles() shouldBe mapOf(root.id to mapOf("zip" to 1, "mp3" to 1))
        }

        test("music for the page of a title and booklets are expected") {
            val movies = addRoot(MediaKind.MOVIE, listOf("A/A.mkv", "A/theme.mp3", "A/B/theme-music/one.mp3", "A/A.flv", "A/A.srt"))
            val music = addRoot(MediaKind.MUSIC, listOf("A/01.flac", "A/Booklet.pdf", "A/A.cue", "A/01.dsf"))
            scanner.scan(movies)
            scanner.scan(music)
            libraryDao.findSkippedFiles() shouldBe mapOf(movies.id to mapOf("flv" to 1), music.id to mapOf("dsf" to 1))
        }
    })
