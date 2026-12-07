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
package anystream.media

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.observability.testMediaChangeNotifier
import anystream.media.file.titleFile
import anystream.media.scanner.MediaFileScanner
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.api.MediaScanResult
import anystream.models.filename
import anystream.models.isDisc
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.moveTo
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText

@OptIn(ExperimentalPathApi::class)
class MediaFileScannerDiscTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val fs by bindFileSystem()
        val scanner by bindForTest({ MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, testMediaChangeNotifier()) })

        suspend fun addRoot(): Directory {
            libraryDao.insertDefaultLibraries()
            fs.getPath("/movies").createDirectories()
            return libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }.id, "/movies")
        }

        fun write(
            path: String,
            content: String = path,
        ): Path =
            fs.getPath(path).apply {
                parent.createDirectories()
                writeText(content)
                setLastModifiedTime(FileTime.fromMillis(content.hashCode().toLong()))
            }

        fun writeDvd(folder: String) =
            listOf("VIDEO_TS.IFO", "VTS_01_0.IFO", "VTS_01_1.VOB", "VTS_01_2.VOB").forEach { write("$folder/VIDEO_TS/$it") }

        suspend fun Directory.scan(): MediaScanResult.Success = scanner.scan(this).shouldBeInstanceOf<MediaScanResult.Success>()

        suspend fun links(): List<MediaLink> = mediaLinkDao.findByBasePath("/movies")

        test("a disc is one video, called like its folder") {
            val root = addRoot()
            writeDvd("/movies/Dune (2021)")
            write("/movies/Alien (1979)/BDMV/PLAYLIST/00001.mpls")
            write("/movies/Alien (1979)/BDMV/STREAM/00001.m2ts")
            root.scan()

            links().sortedBy { it.filePath }.map { listOf(it.filePath, it.filename, it.descriptor, it.isDisc) } shouldBe listOf(
                listOf("/movies/Alien (1979)/BDMV", "Alien (1979)", Descriptor.VIDEO, true),
                listOf("/movies/Dune (2021)/VIDEO_TS", "Dune (2021)", Descriptor.VIDEO, true),
            )
            libraryDao.fetchDirectoryByPath("/movies/Dune (2021)/VIDEO_TS") shouldBe null
        }

        test("a disc keeps its record when it is scanned again, moved or gone for a while") {
            val root = addRoot()
            writeDvd("/movies/Dune")
            root.scan()
            val link = links().single()
            root.scan()
            links().single() shouldBe link

            write("/movies/Dune/VIDEO_TS/VTS_01_3.VOB")
            root.scan()
            val changed = links().single()
            changed.id shouldBe link.id
            changed.sizeBytes shouldNotBe link.sizeBytes

            fs.getPath("/movies/Dune").moveTo(fs.getPath("/movies/Dune (2021)"))
            root.scan()
            links().single().run { id to filePath } shouldBe (link.id to "/movies/Dune (2021)/VIDEO_TS")

            write("/movies/Alien.mkv")
            fs.getPath("/movies/Dune (2021)").deleteRecursively()
            root.scan()
            links().map { it.filePath } shouldBe listOf("/movies/Alien.mkv")
            mediaLinkDao.findMissing().map { it.id } shouldBe listOf(link.id)
        }

        test("the parts of a disc that an older version added are replaced by it") {
            val root = addRoot()
            write("/movies/Dune/BDMV/STREAM/00001.m2ts")
            root.scan()
            links().map { it.filePath } shouldBe listOf("/movies/Dune/BDMV/STREAM/00001.m2ts")

            write("/movies/Dune/BDMV/PLAYLIST/00001.mpls")
            root.scan()
            links().map { it.filePath } shouldBe listOf("/movies/Dune/BDMV")
            libraryDao.fetchDirectoryByPath("/movies/Dune/BDMV") shouldBe null
        }

        test("a folder that is only called like a disc is scanned like any other") {
            val root = addRoot()
            write("/movies/BDMV/Dune.mkv")
            root.scan()
            links().map { it.filePath } shouldBe listOf("/movies/BDMV/Dune.mkv")
        }

        test("a disc in a folder with its number still has the name of the movie") {
            val folder = fs.getPath("/movies/Dune (2021)/Disc 1")
            folder.resolve("BDMV").titleFile() shouldBe folder.resolve("Dune (2021).disc")
            folder.resolve("Dune.mkv").run { titleFile() shouldBe this }
        }

        test("music for a title is found next to its files or in a folder, and forgotten with it") {
            val root = addRoot()
            write("/movies/theme.mp3")
            write("/movies/A/A.mkv")
            write("/movies/A/Theme.MP3")
            write("/movies/B/B.mkv")
            write("/movies/B/theme-music/2.ogg")
            write("/movies/B/theme-music/1.mp3")
            write("/movies/C/C.mkv")
            write("/movies/C/theme.txt")
            root.scan()

            fun themes(): List<String> =
                db.fetch("SELECT file_path FROM theme_music ORDER BY file_path").map { it.get(0, String::class.java) }
            themes() shouldBe listOf("/movies/A/Theme.MP3", "/movies/B/theme-music/1.mp3")
            links().map { it.filePath }.sortedBy { it.orEmpty() } shouldBe listOf("/movies/A/A.mkv", "/movies/B/B.mkv", "/movies/C/C.mkv")

            fs.getPath("/movies/A/Theme.MP3").moveTo(fs.getPath("/movies/A/other.mp3"))
            fs.getPath("/movies/B/theme-music/1.mp3").moveTo(fs.getPath("/movies/B/1.mp3"))
            root.scan()
            themes() shouldBe listOf("/movies/B/theme-music/2.ogg")

            write("/movies/B/theme-music/1.mp3")
            scanner.scan(libraryDao.fetchDirectoryByPath("/movies/B/theme-music").shouldNotBeNull())
            themes() shouldBe listOf("/movies/B/theme-music/1.mp3")
        }
    })
