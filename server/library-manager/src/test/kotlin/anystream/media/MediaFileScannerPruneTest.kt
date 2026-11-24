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
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.observability.testMediaChangeNotifier
import anystream.media.scanner.MediaFileScanner
import anystream.models.ContentAccess
import anystream.models.Directory
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.MediaScanResult
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toSet
import org.jooq.DSLContext
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.time.Clock

@OptIn(ExperimentalPathApi::class)
class MediaFileScannerPruneTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val fs by bindFileSystem()
        val notifier by bindForTest({ testMediaChangeNotifier() })
        val scanner by bindForTest({ MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, notifier) })

        /** Create and scan a library root with one movie, which has a nested `Extras/Deleted` folder. */
        suspend fun scannedRoot(path: String): Directory {
            fs.getPath("$path/A (2000)/Extras/Deleted").createDirectories()
            fs.getPath("$path/A (2000)/A (2000).mkv").createFile()
            fs.getPath("$path/A (2000)/Extras/Deleted/Scene.mkv").createFile()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val root = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = path)
            scanner.scan(root).shouldBeInstanceOf<MediaScanResult.Success>()
            mediaLinkDao.findByBasePath(path).shouldHaveSize(2)
            return root
        }

        beforeTest { libraryDao.insertDefaultLibraries() }

        test("records are kept when the library root is missing") {
            val root = scannedRoot("/mnt/usb/Movies")
            fs.getPath("/mnt/usb").deleteRecursively()

            scanner.scan(root).shouldBeInstanceOf<MediaScanResult.ErrorFileNotFound>()

            libraryDao.fetchDirectory(root.id).shouldNotBeNull()
            mediaLinkDao.findByBasePath(root.filePath).shouldHaveSize(2)
        }

        test("records in a folder are kept when unmounting left an empty library root") {
            val root = scannedRoot("/mnt/usb")
            val movie = libraryDao.fetchDirectoryByPath("/mnt/usb/A (2000)").shouldNotBeNull()
            fs.getPath("/mnt/usb").deleteRecursively()
            fs.getPath("/mnt/usb").createDirectory()

            scanner.scan(movie).shouldBeInstanceOf<MediaScanResult.ErrorFileNotFound>()
            scanner.scan(fs.getPath("/mnt/usb/A (2000)/A (2000).mkv")).shouldBeInstanceOf<MediaScanResult.ErrorFileNotFound>()

            mediaLinkDao.findByBasePath(root.filePath).shouldHaveSize(2)
        }

        test("removing the files of a deleted folder removes nested folders but not siblings with the same prefix") {
            val root = scannedRoot("/media/Movies")
            fs.getPath("/media/Movies/A (2000) Remake").createDirectory()
            fs.getPath("/media/Movies/A (2000) Remake/Remake.mkv").createFile()
            scanner.scan(root)
            val movie = libraryDao.fetchDirectoryByPath("/media/Movies/A (2000)").shouldNotBeNull()
            fs.getPath(movie.filePath).deleteRecursively()

            val result = scanner.scan(movie).shouldBeInstanceOf<MediaScanResult.Success>()

            result.mediaLinks.removedIds.shouldHaveSize(2)
            result.directories.removedIds.shouldHaveSize(0)
            scanner.removeMissing(mediaLinkDao.findMissing(), force = false) shouldBe 2
            libraryDao.fetchDirectory(movie.id).shouldBeNull()
            libraryDao.fetchDirectoryByPath("/media/Movies/A (2000)/Extras/Deleted").shouldBeNull()
            mediaLinkDao.findByBasePath(root.filePath).map { it.filePath } shouldBe
                listOf("/media/Movies/A (2000) Remake/Remake.mkv")
        }

        test("removing a library root keeps its files and other roots") {
            val root = scannedRoot("/media/Movies")
            val other = scannedRoot("/media/Movies 4K")
            val links = mediaLinkDao.findByBasePath(root.filePath).map { it.id }

            coroutineScope {
                val removed = async(start = CoroutineStart.UNDISPATCHED) { scanner.removedLinks.take(2).toSet() }
                scanner.remove(root)
                removed.await() shouldBe links.toSet()
            }

            libraryDao.fetchDirectory(root.id).shouldBeNull()
            mediaLinkDao.findByBasePath(root.filePath).shouldHaveSize(0)
            fs.getPath("/media/Movies/A (2000)/A (2000).mkv").exists() shouldBe true
            libraryDao.fetchDirectory(other.id).shouldNotBeNull()
            mediaLinkDao.findByBasePath(other.filePath).shouldHaveSize(2)
        }

        test("removing a library root keeps roots nested inside it") {
            val nested = scannedRoot("/media/TV")
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val root = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = "/media")
            fs.getPath("/media/B (2001)").createDirectory()
            fs.getPath("/media/B (2001)/B (2001).mkv").createFile()
            scanner.scan(root).shouldBeInstanceOf<MediaScanResult.Success>()
            mediaLinkDao.findByBasePath("/media").shouldHaveSize(3)

            scanner.remove(root)

            libraryDao.fetchDirectory(root.id).shouldBeNull()
            libraryDao.fetchDirectoryByPath("/media/B (2001)").shouldBeNull()
            libraryDao.fetchDirectory(nested.id).shouldNotBeNull()
            mediaLinkDao.findByBasePath("/media").shouldHaveSize(2)
        }

        test("a library root stored with an untidy path can be removed") {
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val root = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = "/media//Movies")

            scanner.remove(root)

            libraryDao.fetchDirectory(root.id).shouldBeNull()
        }

        test("removing the only video of a title also unlinks its subtitles") {
            libraryDao.insertDefaultLibraries()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val folder = fs.getPath("/movies/A (2000)").createDirectories()
            val root = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = "/movies")
            listOf("A.mkv", "A 4K.mkv", "A.srt").forEach { folder.resolve(it).createFile() }
            scanner.scan(root).shouldBeInstanceOf<MediaScanResult.Success>()
            val now = Clock.System.now()
            val movie = MetadataId(ObjectId.next())
            MetadataDao(db).insertMetadata(
                Metadata(id = movie, mediaKind = MediaKind.MOVIE, mediaType = MediaType.MOVIE, createdAt = now, updatedAt = now),
            )
            mediaLinkDao.all().forEach { mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(it.id, movie, movie)) }

            suspend fun find(name: String) = mediaLinkDao.findByFilePath("/movies/A (2000)/$name")

            scanner.remove(find("A.mkv").shouldNotBeNull())
            find("A.mkv").shouldBeNull()
            find("A.srt").shouldNotBeNull().metadataId shouldBe movie

            scanner.remove(find("A 4K.mkv").shouldNotBeNull())
            find("A.srt").shouldNotBeNull().metadataId.shouldBeNull()
            mediaLinkDao.findByRootMetadataIds(listOf(movie), ContentAccess.All).shouldHaveSize(0)
            folder.resolve("A.mkv").exists() shouldBe true
        }
    })
