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
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.api.MediaScanResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.io.path.notExists
import kotlin.io.path.writeText

class MediaFileScannerDeleteTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val fs by bindFileSystem()
        val notifier by bindForTest({ testMediaChangeNotifier() })
        val scanner by bindForTest({ MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, notifier) })

        fun path(name: String) = fs.getPath("/movies/$name")

        fun create(vararg names: String) =
            names.forEach {
                path(it).parent.createDirectories()
                path(it).createFile()
            }

        suspend fun link(name: String): MediaLink? = mediaLinkDao.findByFilePath("/movies/$name")

        suspend fun scan(
            folder: String = "/movies",
            kind: MediaKind = MediaKind.MOVIE,
        ) {
            val library = libraryDao.fetchLibraries().first { it.mediaKind == kind }
            val root = libraryDao.fetchDirectoryByPath(folder)
                ?: libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = folder)
            scanner.scan(root).shouldBeInstanceOf<MediaScanResult.Success>()
        }

        suspend fun delete(name: String): Boolean = scanner.delete(link(name).shouldNotBeNull())

        beforeTest { libraryDao.insertDefaultLibraries() }

        test("a video is deleted with its subtitles and the folders that are empty then") {
            create("Set/A/A.mkv", "Set/A/A.en.srt", "B/B.mkv")
            scan()

            delete("Set/A/A.mkv") shouldBe true

            path("Set").notExists() shouldBe true
            mediaLinkDao.all().map { it.filePath } shouldBe listOf("/movies/B/B.mkv")
            libraryDao.fetchDirectoryByPath("/movies/Set/A").shouldBeNull()
            path("B/B.mkv").exists() shouldBe true
        }

        test("everything else in the folder stays") {
            create("A/A.mkv", "A/A.mp4", "A/A.srt", "A/A 4K.mkv", "A/A 4K.srt", "A/English.srt", "A/notes.txt")
            scan()

            delete("A/A.mkv") shouldBe true
            listOf("A.mp4", "A.srt", "A 4K.mkv", "A 4K.srt", "English.srt", "notes.txt").forEach {
                path("A/$it").exists() shouldBe true
            }

            delete("A/A.mp4") shouldBe true
            path("A/A.srt").notExists() shouldBe true
            path("A/A 4K.srt").exists() shouldBe true
            link("A/A 4K.srt").shouldNotBeNull()

            delete("A/A 4K.mkv") shouldBe true
            path("A/English.srt").exists() shouldBe true
            path("A/notes.txt").exists() shouldBe true
        }

        test("the library folder stays when its last video is deleted") {
            create("A.mkv")
            scan()

            delete("A.mkv") shouldBe true

            fs.getPath("/movies").exists() shouldBe true
            libraryDao.fetchDirectoryByPath("/movies").shouldNotBeNull()
        }

        test("a disc is deleted as a whole") {
            create("A/VIDEO_TS/VTS_01_0.IFO", "A/VIDEO_TS/VTS_01_1.VOB", "B/B.mkv")
            scan()

            delete("A/VIDEO_TS") shouldBe true

            path("A").notExists() shouldBe true
            path("B/B.mkv").exists() shouldBe true
        }

        test("links are deleted, but not what they lead to") {
            create("B/B.mkv")
            val outside = fs
                .getPath("/outside")
                .createDirectories()
                .resolve("A.mkv")
                .createFile()
            path("A").createDirectories()
            path("A/A.mkv").createSymbolicLinkPointingTo(outside)
            scan()

            delete("A/A.mkv") shouldBe true

            path("A").notExists() shouldBe true
            outside.exists() shouldBe true
        }

        test("a file in a linked folder is deleted, but the link stays") {
            create("B/B.mkv")
            val outside = fs.getPath("/outside").createDirectories()
            outside.resolve("A.mkv").createFile()
            path("A").createSymbolicLinkPointingTo(outside)
            scan()

            delete("A/A.mkv") shouldBe true

            outside.resolve("A.mkv").notExists() shouldBe true
            outside.exists() shouldBe true
            path("A").exists() shouldBe true
        }

        test("records are kept while the disk is disconnected") {
            create("A/A.mkv")
            scan()
            fs.getPath("/movies").moveTo(fs.getPath("/elsewhere"))
            fs.getPath("/movies").createDirectories()

            delete("A/A.mkv") shouldBe false

            link("A/A.mkv").shouldNotBeNull()
        }

        test("the record of a file that is already gone is removed") {
            create("A/A.mkv", "B/B.mkv")
            scan()
            path("A/A.mkv").deleteExisting()

            delete("A/A.mkv") shouldBe true

            link("A/A.mkv").shouldBeNull()
        }

        test("a file that was replaced since the last scan stays") {
            create("A/A.mkv")
            scan()
            path("A/A.mkv").writeText("better")

            delete("A/A.mkv") shouldBe false
            path("A/A.mkv").exists() shouldBe true

            scan()
            delete("A/A.mkv") shouldBe true
        }

        test("a file that another record leads to stays") {
            create("A/A.mkv")
            path("A/A.mkv").writeText("video")
            path("Linked").createSymbolicLinkPointingTo(path("A"))
            path("B").createDirectories()
            path("B/B.mkv").createSymbolicLinkPointingTo(path("A/A.mkv"))
            scan()

            delete("A/A.mkv") shouldBe false
            delete("Linked/A.mkv") shouldBe false
            path("A/A.mkv").exists() shouldBe true

            delete("B/B.mkv") shouldBe true
            path("A/A.mkv").exists() shouldBe true
        }

        test("a file that a library of another kind leads to stays") {
            create("A/A.mkv", "D/VIDEO_TS/VTS_01_0.IFO", "D/VIDEO_TS/VTS_01_1.VOB")
            fs.getPath("/tv/Show").createDirectories()
            fs.getPath("/tv/Show/Specials").createSymbolicLinkPointingTo(path("A"))
            fs.getPath("/tv/Show/Disc").createSymbolicLinkPointingTo(path("D"))
            scan()
            scan("/tv", MediaKind.TV)
            mediaLinkDao.findByFilePath("/tv/Show/Specials/A.mkv").shouldNotBeNull()
            mediaLinkDao.findByFilePath("/tv/Show/Disc/VIDEO_TS").shouldNotBeNull()

            delete("A/A.mkv") shouldBe false
            delete("D/VIDEO_TS") shouldBe false

            path("A/A.mkv").exists() shouldBe true
            path("D/VIDEO_TS/VTS_01_1.VOB").exists() shouldBe true
        }

        test("subtitles of a video that wasn't scanned yet stay") {
            create("A/A.mkv", "A/A.en.srt")
            scan()
            create("A/A.mp4")

            delete("A/A.mkv") shouldBe true

            path("A/A.en.srt").exists() shouldBe true
        }

        test("subtitles that were changed since the last scan stay") {
            create("A/A.mkv", "A/A.en.srt", "A/A.de.srt", "B/B.mkv")
            scan()
            path("A/A.en.srt").writeText("corrected")

            delete("A/A.mkv") shouldBe true

            path("A/A.mkv").notExists() shouldBe true
            path("A/A.de.srt").notExists() shouldBe true
            path("A/A.en.srt").exists() shouldBe true
            link("A/A.de.srt").shouldBeNull()
            link("A/A.en.srt").shouldNotBeNull()
        }

        test("a folder that replaced the file stays") {
            create("A/A.mkv")
            scan()
            path("A/A.mkv").deleteExisting()
            create("A/A.mkv/other.mkv")

            delete("A/A.mkv") shouldBe false

            path("A/A.mkv/other.mkv").exists() shouldBe true
        }

        test("files outside of the library folders are never deleted") {
            create("A/A.mkv", "B/B.mkv")
            scan()
            val link = link("A/A.mkv").shouldNotBeNull()
            val outside = fs
                .getPath("/outside")
                .createDirectories()
                .resolve("A.mkv")
                .createFile()

            scanner.delete(link.copy(filePath = "/outside/A.mkv")) shouldBe false
            scanner.delete(link.copy(filePath = "/movies/../outside/A.mkv")) shouldBe false
            scanner.delete(link.copy(filePath = "/movies")) shouldBe false

            outside.exists() shouldBe true
            path("A/A.mkv").exists() shouldBe true
        }
    })
