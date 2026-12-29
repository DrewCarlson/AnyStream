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
package anystream.library.workers

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.RenamedTitle
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.observability.NotificationBus
import anystream.library.observability.testNotificationBus
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.StoredImage
import anystream.metadata.core.USER_IMAGE
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.testing.testPicture
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.api.MAX_IMAGE_BYTES
import anystream.util.ObjectId
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import java.nio.file.FileSystem
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.time.Clock

fun testLocalArtwork(
    db: DSLContext,
    fs: FileSystem,
    bus: NotificationBus = testNotificationBus(),
) = LocalArtwork(LibraryDao(db), MediaLinkDao(db), MetadataDao(db), MetadataImageStore(fs.getPath("/data"), db), bus, fs)

class LocalArtworkTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val titles by bindForTest({ TestLibrary(db) })
        val store by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })
        val artwork by bindForTest({ testLocalArtwork(db, fs) })

        beforeTest { libraryDao.insertDefaultLibraries() }

        suspend fun addRoot(kind: MediaKind): Directory {
            val path = if (kind == MediaKind.MOVIE) "/movies" else "/tv"
            fs.getPath(path).createDirectories()
            return libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first { it.mediaKind == kind }.id, path)
        }

        suspend fun addFile(
            root: Directory,
            path: String,
            id: MetadataId,
            showId: MetadataId? = null,
        ) {
            fs.getPath(path).parent.createDirectories()
            val now = Clock.System.now()
            mediaLinkDao.insertLink(
                MediaLink(
                    id = MediaLinkId(ObjectId.next()),
                    metadataId = id,
                    rootMetadataId = showId ?: id,
                    directoryId = root.id,
                    filePath = path,
                    descriptor = Descriptor.VIDEO,
                    mediaKind = if (showId == null) MediaKind.MOVIE else MediaKind.TV,
                    type = MediaLinkType.LOCAL,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }

        /** Returns the content as it is stored. */
        fun draw(
            path: String,
            color: Int,
            time: Long = 1_000,
        ): String {
            val file = fs.getPath(path)
            file.parent.createDirectories()
            val picture = testPicture(color, format = if (path.endsWith("png", ignoreCase = true)) "png" else "jpeg")
            file.writeBytes(picture)
            file.setLastModifiedTime(FileTime.fromMillis(time))
            return MetadataImageStore.sha256Hex(picture)
        }

        suspend fun scan(root: Directory) {
            artwork.removeMissing(root.filePath)
            artwork.update(mediaLinkDao.findByBasePath(root.filePath))
        }

        suspend fun shown(
            id: MetadataId,
            type: ImageType = ImageType.POSTER,
        ): StoredImage? = store.get(id, type)

        test("a movie gets the pictures of its folder") {
            val root = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Alien", hasFile = false)
            addFile(root, "/movies/Alien/Alien.mkv", movie)
            store.save(movie, ImageType.POSTER, ProviderImageBytes(byteArrayOf(1), "image/png"), ProviderId("wire"), "https://x")
            val poster = draw("/movies/Alien/Poster.JPG", 1)
            val fanart = draw("/movies/Alien/fanart.png", 2)
            scan(root)
            shown(movie)?.hash shouldBe poster
            shown(movie)?.width shouldBe 100
            shown(movie, ImageType.BACKDROP)?.hash shouldBe fanart
            shown(movie, ImageType.BACKDROP)?.mimeType shouldBe "image/png"
        }

        test("movies and shows get their logo, which only counts with transparency") {
            val movies = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Alien", hasFile = false)
            addFile(movies, "/movies/Alien/Alien.mkv", movie)
            draw("/movies/Alien/logo.jpg", 1)
            scan(movies)
            shown(movie, ImageType.LOGO) shouldBe null
            draw("/movies/Alien/logo.png", 2)
            val clear = draw("/movies/Alien/clearlogo.png", 3)
            scan(movies)
            shown(movie, ImageType.LOGO)?.hash shouldBe clear
            fs.getPath("/movies/Alien/logo.png").exists() shouldBe true

            val shows = addRoot(MediaKind.TV)
            val show = titles.addShow("Show", mapOf(1 to 1, 2 to 1), hasFile = { _, _ -> false })
            (1..2).forEach { addFile(shows, "/tv/Show/Season $it/Show S0${it}E01.mkv", MetadataId("Show-s${it}e1"), show) }
            val logo = draw("/tv/Show/logo.png", 4)
            draw("/tv/Show/Season 1/logo.png", 5)
            scan(shows)
            shown(show, ImageType.LOGO)?.hash shouldBe logo
            shown(MetadataId("Show-s1"), ImageType.LOGO) shouldBe null
        }

        test("pictures are replaced and removed together with their files") {
            val root = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Alien", hasFile = false)
            addFile(root, "/movies/Alien/Alien.mkv", movie)
            draw("/movies/Alien/poster.jpg", 1)
            scan(root)
            val changed = draw("/movies/Alien/poster.jpg", 2, time = System.currentTimeMillis() + 1_000)
            scan(root)
            shown(movie)?.hash shouldBe changed
            store.findAll(movie).size shouldBe 1

            fs.getPath("/movies/Alien/poster.jpg").deleteExisting()
            val renamed = draw("/movies/Alien/poster.png", 3)
            scan(root)
            shown(movie)?.hash shouldBe renamed
            fs.getPath("/movies/Alien").moveTo(fs.getPath("/movies/away"))
            scan(root)
            withClue("the disk could be missing") { shown(movie)?.hash shouldBe renamed }
            fs.getPath("/movies/away").moveTo(fs.getPath("/movies/Alien"))
            fs.getPath("/movies/Alien/poster.png").deleteExisting()
            scan(root)
            shown(movie) shouldBe null
        }

        test("a picture that a user chose stays") {
            val root = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Alien", hasFile = false)
            addFile(root, "/movies/Alien/Alien.mkv", movie)
            store.save(movie, ImageType.POSTER, ProviderImageBytes(byteArrayOf(1), "image/png"), USER_IMAGE, null)
            val chosen = MetadataImageStore.sha256Hex(byteArrayOf(1))
            store.select(movie, ImageType.POSTER, chosen)
            draw("/movies/Alien/poster.jpg", 1)
            scan(root)
            shown(movie)?.hash shouldBe chosen
        }

        test("a renamed or moved folder takes its pictures along") {
            val root = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Alien", hasFile = false)
            addFile(root, "/movies/Alien/Alien.mkv", movie)
            val old = draw("/movies/Alien/poster.jpg", 1)
            scan(root)

            suspend fun moveTo(
                folder: String,
                directory: Directory,
            ) {
                val link = mediaLinkDao.findByMetadataId(movie, ContentAccess.All).single()
                val from = fs.getPath(link.filePath!!).parent
                fs.getPath(folder).parent.createDirectories()
                from.moveTo(fs.getPath(folder))
                val moved = link.copy(filePath = "$folder/Alien.mkv", directoryId = directory.id)
                mediaLinkDao.moveFile(link, moved, RenamedTitle.KEEP) shouldBe true
            }
            moveTo("/movies/Alien (1979)", root)
            scan(root)
            shown(movie)?.hash shouldBe old
            val changed = draw("/movies/Alien (1979)/poster.jpg", 2, time = System.currentTimeMillis() + 1_000)
            scan(root)
            shown(movie)?.hash shouldBe changed

            // The old folder isn't scanned again.
            val disk = libraryDao.insertDirectory(null, root.libraryId, "/disk")
            moveTo("/disk/Alien", disk)
            val moved = draw("/disk/Alien/poster.jpg", 3)
            scan(disk)
            shown(movie)?.hash shouldBe moved
            fs.getPath("/disk/Alien/poster.jpg").deleteExisting()
            scan(disk)
            shown(movie) shouldBe null
        }

        test("a picture that stays behind when the files are moved away is forgotten") {
            val root = addRoot(MediaKind.TV)
            val show = titles.addShow("24", mapOf(1 to 1), hasFile = { _, _ -> false })
            addFile(root, "/tv/24/Season 1/24 S01E01.mkv", MetadataId("24-s1e1"), show)
            draw("/tv/24/poster.jpg", 1)
            draw("/tv/24/Season 1/poster.jpg", 2)
            scan(root)
            val link = mediaLinkDao.findByFilePath("/tv/24/Season 1/24 S01E01.mkv")!!
            mediaLinkDao.markMissing(listOf(link.filePath!!), 1)
            scan(root)
            withClue("missing files keep their title") {
                listOf(show, MetadataId("24-s1")).map { shown(it) != null } shouldBe listOf(true, true)
            }
            mediaLinkDao.deleteById(link.id)
            scan(root)
            listOf(show, MetadataId("24-s1")).mapNotNull { shown(it) } shouldBe emptyList()
        }

        test("copies of a movie show the first picture whose file is there") {
            val root = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Alien", hasFile = false)
            addFile(root, "/movies/A/Alien.mkv", movie)
            val first = draw("/movies/A/poster.jpg", 1)
            scan(root)
            addFile(root, "/movies/B/Alien.mkv", movie)
            val second = draw("/movies/B/poster.jpg", 2)
            scan(root)
            shown(movie)?.hash shouldBe first
            fs.getPath("/movies/A").moveTo(fs.getPath("/away"))
            scan(root)
            shown(movie)?.hash shouldBe second
        }

        test("a file with the same picture as the provider doesn't take it away") {
            val root = addRoot(MediaKind.MOVIE)
            val movie = titles.addMovie("Alien", hasFile = false)
            addFile(root, "/movies/Alien/Alien.mkv", movie)
            val provider = ProviderId("wire")
            val same = ProviderImageBytes(testPicture(1), "image/jpeg")
            store.save(movie, ImageType.POSTER, same, provider, "https://x/old")
            store.save(movie, ImageType.POSTER, ProviderImageBytes(byteArrayOf(1), "image/png"), provider, "https://x/new")
            val newest = shown(movie)?.hash
            val poster = draw("/movies/Alien/poster.jpg", 1)
            scan(root)
            shown(movie)?.hash shouldBe poster
            shown(movie)?.sourceUrl shouldBe "https://x/old"
            store.existingTypes(listOf(movie)) shouldBe mapOf(movie to setOf(ImageType.POSTER))

            fs.getPath("/movies/Alien/poster.jpg").deleteExisting()
            scan(root)
            shown(movie)?.hash shouldBe newest
            store.get(movie, ImageType.POSTER, poster)?.source shouldBe provider
        }

        test("folders with several movies and files that aren't pictures are left alone") {
            val root = addRoot(MediaKind.MOVIE)
            val (alien, aliens, dune) = listOf("Alien", "Aliens", "Dune").map { titles.addMovie(it, hasFile = false) }
            addFile(root, "/movies/Space/Alien.mkv", alien)
            draw("/movies/Space/poster.jpg", 1)
            scan(root)
            shown(alien)?.localPath shouldBe "/movies/Space/poster.jpg"
            addFile(root, "/movies/Space/Aliens.mkv", aliens)
            addFile(root, "/movies/Dune.mkv", dune)
            draw("/movies/poster.jpg", 1)
            scan(root)
            listOf(alien, aliens, dune).mapNotNull { shown(it) } shouldBe emptyList()

            addFile(root, "/movies/Dune/Dune.mkv", dune)
            fs.getPath("/movies/Dune/poster.jpg").writeBytes("<html>".encodeToByteArray())
            fs.getPath("/movies/Dune/fanart.jpg").writeBytes(testPicture() + ByteArray(MAX_IMAGE_BYTES))
            fs.getPath("/movies/Dune/poster.png").createDirectories()
            scan(root)
            store.findAll(dune) shouldBe emptyList()
        }

        test("a file that gets another title takes its picture along") {
            val root = addRoot(MediaKind.MOVIE)
            val (wrong, right) = listOf("Aliens", "Alien").map { titles.addMovie(it, hasFile = false) }
            addFile(root, "/movies/Alien/Alien.mkv", wrong)
            draw("/movies/Alien/poster.jpg", 1)
            scan(root)
            val link = mediaLinkDao.findByFilePath("/movies/Alien/Alien.mkv")!!
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(link.id, right, right))
            scan(root)
            shown(wrong) shouldBe null
            shown(right)?.localPath shouldBe "/movies/Alien/poster.jpg"
        }

        test("shows and seasons get the pictures of their own folders") {
            val root = addRoot(MediaKind.TV)
            val show = titles.addShow("24", mapOf(1 to 2, 2 to 1), hasFile = { _, _ -> false })
            val other = titles.addShow("Dark", mapOf(1 to 1, 2 to 1), hasFile = { _, _ -> false })
            addFile(root, "/tv/Drama/24/Season 1/24 S01E01.mkv", MetadataId("24-s1e1"), show)
            addFile(root, "/tv/Drama/24/Season 1/24.S01E02.1080p/24 S01E02.mkv", MetadataId("24-s1e2"), show)
            addFile(root, "/tv/Drama/24/Staffel 2/24 S02E01.mkv", MetadataId("24-s2e1"), show)
            addFile(root, "/tv/Dark S01 1080p/Dark S01E01.mkv", MetadataId("Dark-s1e1"), other)
            addFile(root, "/tv/Dark S02 1080p/Dark S02E01.mkv", MetadataId("Dark-s2e1"), other)
            listOf(
                "Drama",
                "Drama/24",
                "Drama/24/Season 1",
                "Drama/24/Season 1/24.S01E02.1080p",
                "Drama/24/Staffel 2",
                "Dark S01 1080p",
                "Dark S02 1080p",
            ).forEachIndexed { index, folder -> draw("/tv/$folder/poster.jpg", index) }
            scan(root)
            val ids = listOf("24", "24-s1", "24-s1e2", "24-s2", "Dark", "Dark-s1", "Dark-s2")
            ids.associateWith { shown(MetadataId(it))?.localPath } shouldBe mapOf(
                "24" to "/tv/Drama/24/poster.jpg",
                "24-s1" to "/tv/Drama/24/Season 1/poster.jpg",
                "24-s1e2" to null,
                "24-s2" to "/tv/Drama/24/Staffel 2/poster.jpg",
                "Dark" to null,
                "Dark-s1" to "/tv/Dark S01 1080p/poster.jpg",
                "Dark-s2" to "/tv/Dark S02 1080p/poster.jpg",
            )
        }
    })
