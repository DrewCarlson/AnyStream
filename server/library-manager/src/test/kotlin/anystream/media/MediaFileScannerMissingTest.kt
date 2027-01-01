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

import anystream.db.DeletedTitleDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.observability.testMediaChangeNotifier
import anystream.media.scanner.MediaFileScanner
import anystream.models.ContentAccess
import anystream.models.Directory
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.UserId
import anystream.models.api.MediaScanResult
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteRecursively
import kotlin.io.path.moveTo
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class MediaFileScannerMissingTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val statesDao by bindForTest({ PlaybackStatesDao(db) })
        val titles by bindForTest({ TestLibrary(db) })
        val fs by bindFileSystem()
        val scanner by bindForTest({ MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, testMediaChangeNotifier()) })

        suspend fun addRoot(
            path: String,
            kind: MediaKind = MediaKind.MOVIE,
        ): Directory {
            fs.getPath(path).createDirectories()
            return libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first { it.mediaKind == kind }.id, path)
        }

        /** Files with the same content have the same time, like copies. */
        fun write(
            path: String,
            content: String = path,
            time: Long = content.hashCode().toLong(),
        ): Path =
            fs.getPath(path).apply {
                parent.createDirectories()
                writeText(content)
                setLastModifiedTime(FileTime.fromMillis(time))
            }

        suspend fun find(path: String): MediaLink? = mediaLinkDao.findByFilePath(path)

        /** Matches the file at [path] to a new title, which was played until [position]. */
        suspend fun match(
            path: String,
            title: String,
            user: UserId,
        ): MediaLink {
            val link = find(path).shouldNotBeNull()
            val id = titles.addMovie(title, hasFile = false)
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(link.id, id, id))
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.READY)
            titles.addPosition(user, id)
            return find(path).shouldNotBeNull()
        }

        suspend fun Directory.scan(): MediaScanResult.Success = scanner.scan(this).shouldBeInstanceOf<MediaScanResult.Success>()

        beforeTest { libraryDao.insertDefaultLibraries() }

        listOf("its folder", "the library folder").forEachIndexed { index, scanned ->
            test("a deleted file is hidden by a scan of $scanned, and returns with its position") {
                val root = addRoot("/movies")
                val file = write("/movies/A/A.mkv")
                write("/movies/B/B.mkv")
                root.scan()
                val user = titles.addUser("user")
                val link = match("/movies/A/A.mkv", "A", user)
                val directory = if (index == 0) libraryDao.fetchDirectoryByPath("/movies/A").shouldNotBeNull() else root

                file.deleteExisting()
                directory.scan().mediaLinks.removedIds shouldBe listOf(link.id.value)
                directory
                    .scan()
                    .mediaLinks.removedIds
                    .shouldBeEmpty()

                find("/movies/A/A.mkv").shouldNotBeNull().missingSince.shouldNotBeNull()
                mediaLinkDao.findByMetadataId(MetadataId("A"), ContentAccess.All).shouldBeEmpty()
                mediaLinkDao.findByBasePath("/movies").map { it.filePath } shouldBe listOf("/movies/B/B.mkv")
                statesDao.findWithShowByUserId(user, ContentAccess.All).shouldBeEmpty()

                write("/movies/A/A.mkv")
                directory
                    .scan()
                    .mediaLinks.addedIds
                    .shouldBeEmpty()
                find("/movies/A/A.mkv") shouldBe link
                statesDao
                    .findWithShowByUserId(user, ContentAccess.All)
                    .single()
                    .first.position shouldBe 50.minutes
            }
        }

        test("a deleted folder hides the files below it, but not those of a library folder in it") {
            val root = addRoot("/movies")
            val nested = addRoot("/movies/Collection/Nested")
            write("/movies/A.mkv")
            write("/movies/Collection/B.mkv")
            write("/movies/Collection/Nested/C.mkv")
            root.scan()
            nested.scan()

            fs.getPath("/movies/Collection").deleteRecursively()
            root.scan()

            mediaLinkDao.findMissing().map { it.filePath } shouldBe listOf("/movies/Collection/B.mkv")
            scanner.scan(nested).shouldBeInstanceOf<MediaScanResult.ErrorFileNotFound>()
            find("/movies/Collection/Nested/C.mkv").shouldNotBeNull().missingSince.shouldBeNull()
        }

        test("nothing changes below a folder that can't be listed, its siblings are scanned") {
            val folder = Files.createTempDirectory("scanner").toRealPath()
            val realFs = folder.fileSystem
            val realScanner = MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), realFs, testMediaChangeNotifier())
            try {
                listOf("A", "B").forEach { name ->
                    folder
                        .resolve(name)
                        .createDirectory()
                        .resolve("$name.mkv")
                        .writeText(name)
                }
                // Nobody has to know about these.
                Files.setPosixFilePermissions(folder.resolve("lost+found").createDirectory(), emptySet())
                folder.resolve("Loop").createSymbolicLinkPointingTo(folder)
                val root = libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first().id, folder.toString())
                realScanner
                    .scan(root)
                    .shouldBeInstanceOf<MediaScanResult.Success>()
                    .unreadPaths
                    .shouldBeEmpty()

                folder.resolve("A/A.mkv").deleteExisting()
                folder.resolve("B/B.mkv").deleteExisting()
                Files.setPosixFilePermissions(folder.resolve("A"), emptySet())
                runCatching { Files.newDirectoryStream(folder.resolve("A")).close() }
                    .exceptionOrNull()
                    .shouldBeInstanceOf<AccessDeniedException>()
                realScanner.scan(root).shouldBeInstanceOf<MediaScanResult.Success>().unreadPaths shouldBe listOf("$folder/A")
                mediaLinkDao.findMissing().map { it.filePath } shouldBe listOf("$folder/B/B.mkv")

                val unreadable = libraryDao.fetchDirectoryByPath("$folder/A").shouldNotBeNull()
                realScanner.scan(unreadable).shouldBeInstanceOf<MediaScanResult.ErrorFileNotFound>()
                find("$folder/A/A.mkv").shouldNotBeNull().missingSince.shouldBeNull()
            } finally {
                listOf("A", "lost+found").forEach {
                    Files.setPosixFilePermissions(folder.resolve(it), PosixFilePermissions.fromString("rwx------"))
                }
                folder.deleteRecursively()
            }
        }

        test("an empty library folder keeps its files, also when only hidden files are left") {
            val root = addRoot("/mnt/usb")
            write("/mnt/usb/A/A.mkv")
            root.scan()
            fs.getPath("/mnt/usb/A").deleteRecursively()

            scanner.scan(root).shouldBeInstanceOf<MediaScanResult.ErrorFileNotFound>()
            write("/mnt/usb/.DS_Store")
            scanner.scan(root).shouldBeInstanceOf<MediaScanResult.ErrorFileNotFound>()
            scanner.scan(fs.getPath("/mnt/usb/A/A.mkv")).shouldBeInstanceOf<MediaScanResult.ErrorFileNotFound>()

            find("/mnt/usb/A/A.mkv").shouldNotBeNull().missingSince.shouldBeNull()
        }

        test("files of a disconnected disk in a library folder are hidden, but never removed or taken for moved ones") {
            val mounts = mutableSetOf("/movies/usb")
            scanner.isOnOtherDisk = { path, _ -> path.toString() in mounts }
            val root = addRoot("/movies")
            write("/movies/A.mkv")
            write("/movies/usb/B/B.mkv", "B")
            root.scan()
            val link = find("/movies/usb/B/B.mkv").shouldNotBeNull()

            mounts.clear()
            fs.getPath("/movies/usb/B").deleteRecursively()
            // A backup with the same time.
            write("/movies/Backup.mkv", "B")
            root.scan()
            root.scan()

            mediaLinkDao.findMissing().map { it.id } shouldBe listOf(link.id)
            scanner.removeMissing(mediaLinkDao.findMissing(), force = false) shouldBe 0
            find("/movies/Backup.mkv").shouldNotBeNull().id shouldNotBe link.id

            // The mount point itself is removed by some systems.
            fs.getPath("/movies/usb").deleteRecursively()
            root.scan()
            scanner.removeMissing(mediaLinkDao.findMissing(), force = false) shouldBe 0

            mounts += "/movies/usb"
            write("/movies/usb/B/B.mkv", "B")
            root.scan()
            find("/movies/usb/B/B.mkv") shouldBe link

            mounts.clear()
            fs.getPath("/movies/usb/B").deleteRecursively()
            root.scan()
            scanner.removeMissing(mediaLinkDao.findMissing(), force = true) shouldBe 1
        }

        listOf(
            "found at its new place first" to listOf("/movies/New", "/movies/Old"),
            "missed at its old place first" to listOf("/movies/Old", "/movies/New"),
        ).forEach { (order, directories) ->
            test("a moved file keeps its title and position when it is $order") {
                val root = addRoot("/movies")
                val file = write("/movies/Old/A.mkv")
                fs.getPath("/movies/New").createDirectory()
                root.scan()
                val link = match("/movies/Old/A.mkv", "A", titles.addUser("user"))

                file.moveTo(fs.getPath("/movies/New/A (2020).mkv"))
                directories.forEach { libraryDao.fetchDirectoryByPath(it).shouldNotBeNull().scan() }

                val moved = mediaLinkDao.all().single()
                moved.id shouldBe link.id
                moved.filePath shouldBe "/movies/New/A (2020).mkv"
                moved.metadataId shouldBe MetadataId("A")
                moved.lifecycleState shouldBe LifecycleState.READY.name
                moved.directoryId shouldBe libraryDao.fetchDirectoryByPath("/movies/New")?.id
                mediaLinkDao.findMissing().shouldBeEmpty()
                statesDao.all().single().mediaLinkId shouldBe link.id
            }
        }

        test("a changed case keeps the title where the case is ignored") {
            Jimfs.newFileSystem(Configuration.osX()).use { macFs ->
                val macScanner = MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), macFs, testMediaChangeNotifier())
                val folder = macFs.getPath("/movies/first").createDirectories()
                val file = folder.resolve("a.mkv").apply { writeText("a") }
                folder.resolve("other.mkv").writeText("other")
                val root = libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first().id, "/movies")
                macScanner.scan(root).shouldBeInstanceOf<MediaScanResult.Success>()
                val ids = mediaLinkDao.all().map { it.id }.toSet()

                file.moveTo(folder.resolve("tmp")).moveTo(folder.resolve("A.mkv"))
                macScanner.scan(root).shouldBeInstanceOf<MediaScanResult.Success>()
                find("/movies/first/A.mkv").shouldNotBeNull()

                folder.moveTo(macFs.getPath("/movies/tmp")).moveTo(macFs.getPath("/movies/First"))
                macScanner.scan(root).shouldBeInstanceOf<MediaScanResult.Success>()

                mediaLinkDao.all().map { it.id }.toSet() shouldBe ids
                mediaLinkDao.all().map { it.filePath }.toSet() shouldBe setOf("/movies/First/A.mkv", "/movies/First/other.mkv")
                mediaLinkDao.findMissing().shouldBeEmpty()
            }
        }

        test("a file that could be one of two missing files is a new one") {
            val root = addRoot("/movies")
            val files = listOf("A", "B").map { write("/movies/$it/$it.mkv", content = "same") }
            write("/movies/Other.mkv")
            root.scan()
            val ids = mediaLinkDao.all().map { it.id }

            files.forEach { it.deleteExisting() }
            write("/movies/C.mkv", content = "same")
            root.scan()

            ids shouldNotContain find("/movies/C.mkv").shouldNotBeNull().id
            mediaLinkDao.findMissing().shouldHaveSize(2)
        }

        test("a copy of an existing file is a new one, and gets the position when the original is deleted") {
            val root = addRoot("/movies")
            val other = addRoot("/more")
            val file = write("/movies/A.mkv")
            write("/movies/B.mkv")
            root.scan()
            val user = titles.addUser("user")
            val link = match("/movies/A.mkv", "A", user)

            write("/more/A.mkv", content = "/movies/A.mkv")
            other
                .scan()
                .mediaLinks.addedIds
                .shouldHaveSize(1)
            val copy = find("/more/A.mkv").shouldNotBeNull()
            mediaLinkDao.setLifecycleState(copy.id, LifecycleState.SCANNED)

            file.deleteExisting()
            val result = root.scan()

            // The copy has to be processed again with its title.
            result.mediaLinks.existingIds shouldContain copy.id.value
            find("/movies/A.mkv").shouldBeNull()
            val merged = find("/more/A.mkv").shouldNotBeNull()
            merged.id shouldBe copy.id
            merged.metadataId shouldBe link.metadataId
            merged.lifecycleState shouldBe LifecycleState.NEW.name
            statesDao
                .findWithShowByUserId(user, ContentAccess.All)
                .single()
                .first.mediaLinkId shouldBe copy.id
        }

        listOf(true, false).forEach { isMoved ->
            test(
                "files that were ${if (isMoved) "moved" else "copied"} to a new library folder keep everything when the old one is removed",
            ) {
                val old = addRoot("/old")
                val new = addRoot("/new")
                val nested = addRoot("/old/Nested")
                val files = listOf("A", "B").map { write("/old/$it/$it.mkv") }
                write("/old/Nested/C.mkv")
                old.scan()
                nested.scan()
                val user = titles.addUser("user")
                match("/old/A/A.mkv", "Chosen by hand", user)

                write("/new/A/A.mkv", content = "/old/A/A.mkv")
                if (isMoved) files.forEach { it.parent.deleteRecursively() }
                if (isMoved) fs.getPath("/old/Nested").deleteRecursively()
                new.scan()
                val copy = find("/new/A/A.mkv").shouldNotBeNull()
                if (isMoved) scanner.scan(old)

                val result = scanner.remove(old)

                result.mediaLinks.existingIds shouldBe listOf(copy.id.value)
                libraryDao.fetchDirectory(old.id).shouldBeNull()
                find("/new/A/A.mkv").shouldNotBeNull().run {
                    id shouldBe copy.id
                    metadataId shouldBe MetadataId("Chosen by hand")
                }
                statesDao
                    .findByUserIdAndMetadataId(
                        user,
                        MetadataId("Chosen by hand"),
                        ContentAccess.All,
                    ).shouldNotBeNull()
                    .mediaLinkId shouldBe
                    copy.id
                mediaLinkDao.all().map { it.filePath }.toSet() shouldBe setOf("/new/A/A.mkv", "/old/Nested/C.mkv")
            }
        }

        test("hidden files of a removed library folder give their positions to a copy or another version too") {
            val mounts = mutableSetOf("/old/usb")
            scanner.isOnOtherDisk = { path, _ -> path.toString() in mounts }
            val old = addRoot("/old")
            val new = addRoot("/new")
            listOf("usb/A", "usb/B", "Other").forEach { write("/old/$it.mkv") }
            old.scan()
            val user = titles.addUser("user")
            match("/old/usb/A.mkv", "A", user)
            match("/old/usb/B.mkv", "B", user)
            write("/new/A.mkv", content = "/old/usb/A.mkv")
            write("/new/B 4K.mkv")
            new.scan()
            val better = find("/new/B 4K.mkv").shouldNotBeNull().id
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(better, MetadataId("B"), MetadataId("B")))
            mounts.clear()
            fs.getPath("/old/usb").deleteRecursively()
            old.scan()
            mediaLinkDao.findMissing().shouldHaveSize(2)

            scanner.remove(old)

            statesDao.findByUserIdAndMetadataId(user, MetadataId("B"), ContentAccess.All).shouldNotBeNull().mediaLinkId shouldBe better
            statesDao.findByUserIdAndMetadataId(user, MetadataId("A"), ContentAccess.All).shouldNotBeNull().mediaLinkId shouldBe
                find("/new/A.mkv").shouldNotBeNull().id
        }

        test("the position of a deleted file goes to another version, but not while its disk is disconnected") {
            val mounts = mutableSetOf("/movies/usb")
            scanner.isOnOtherDisk = { path, _ -> path.toString() in mounts }
            val root = addRoot("/movies")
            val file = write("/movies/A WEBDL-1080p.mkv")
            write("/movies/A Bluray-2160p.mkv")
            write("/movies/usb/B.mkv")
            write("/movies/B Bluray-2160p.mkv")
            root.scan()
            val user = titles.addUser("user")
            listOf("A" to file.toString(), "B" to "/movies/usb/B.mkv").forEach { (title, path) ->
                match(path, title, user)
                val better = find("/movies/$title Bluray-2160p.mkv").shouldNotBeNull().id
                mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(better, MetadataId(title), MetadataId(title)))
            }
            val usb = find("/movies/usb/B.mkv").shouldNotBeNull()

            file.deleteExisting()
            mounts.clear()
            fs.getPath("/movies/usb/B.mkv").deleteExisting()
            root.scan()

            statesDao.findByUserIdAndMetadataId(user, MetadataId("A"), ContentAccess.All).shouldNotBeNull().mediaLinkId shouldBe
                find("/movies/A Bluray-2160p.mkv").shouldNotBeNull().id
            statesDao.all().single { it.metadataId == MetadataId("B") }.mediaLinkId shouldBe usb.id

            // Before the entry is removed for good.
            scanner.removeMissing(mediaLinkDao.findMissing(), force = true) shouldBe 2
            statesDao.findByUserIdAndMetadataId(user, MetadataId("B"), ContentAccess.All).shouldNotBeNull().position shouldBe 50.minutes
        }

        test("a file with other episodes doesn't get the position") {
            val root = addRoot("/tv", MediaKind.TV)
            val file = write("/tv/Show/Show S01E01-E02.mkv")
            write("/tv/Show/Show S01E01.mkv")
            root.scan()
            val show = titles.addShow("show", mapOf(1 to 2), hasFile = { _, _ -> false })
            val (first, second) = listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2"))
            val double = find(file.toString()).shouldNotBeNull().id
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(double, first, show, listOf(second)))
            titles.addPosition(titles.addUser("user"), first)
            mediaLinkDao.updateMetadataIds(
                MediaLinkMetadataUpdate(find("/tv/Show/Show S01E01.mkv").shouldNotBeNull().id, first, show),
            )

            file.deleteExisting()
            root.scan()

            statesDao.all().single().mediaLinkId shouldBe double
        }

        test("a file is recognized on a disk that stores its time less precisely") {
            val root = addRoot("/movies")
            val files = listOf("A" to 1_001L, "B" to 2_441L).map { (name, time) -> write("/movies/$name.mkv", "same", time) }
            write("/movies/Other.mkv")
            root.scan()
            val user = titles.addUser("user")
            val ids = listOf("A", "B").map { match("/movies/$it.mkv", it, user).id }

            files.forEach { it.deleteExisting() }
            root.scan()
            // Both could be this one, but only one has exactly its time.
            write("/movies/usb/A.mkv", "same", time = 1_001)
            root.scan()
            find("/movies/usb/A.mkv").shouldNotBeNull().id shouldBe ids[0]

            write("/movies/usb/B.mkv", "same", time = 2_440)
            root.scan()
            root.scan()
            find("/movies/usb/B.mkv").shouldNotBeNull().run {
                id shouldBe ids[1]
                modifiedAt shouldBe 2_440
                lifecycleState shouldBe LifecycleState.READY.name
            }
        }

        test("a movie that gets another name is looked up again, not when only its tags change") {
            val root = addRoot("/movies")
            val names = listOf("Alien", "xyz", "abc", "abc 1080p", "Alien 1080p")
            names.forEach { write("/movies/$it/$it.mkv") }
            root.scan()
            val user = titles.addUser("user")
            match("/movies/Alien/Alien.mkv", "Alien", user)
            names.drop(1).forEach { name ->
                val id = find("/movies/$name/$name.mkv").shouldNotBeNull().id
                mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(id, MetadataId("Alien"), MetadataId("Alien")))
                if (name.startsWith("abc")) {
                    db.execute(
                        """INSERT INTO media_link_problem (media_link_id, stage, target, code, first_at, last_at, cause)
                        VALUES (?, 'IDENTIFY', 'match', 'UNCERTAIN_MATCH', 1, 1, 'SCAN')""",
                        id.value,
                    )
                }
            }

            /** Whether the new name has to be looked up. */
            suspend fun rename(
                name: String,
                newName: String,
            ): Boolean {
                val id = find("/movies/$name/$name.mkv").shouldNotBeNull().id
                val folder = fs.getPath("/movies/$newName").createDirectory()
                fs.getPath("/movies/$name/$name.mkv").moveTo(folder.resolve("$newName.mkv"))
                root.scan()
                return find("/movies/$newName/$newName.mkv").shouldNotBeNull().run {
                    this.id shouldBe id
                    metadataId shouldBe MetadataId("Alien")
                    renamedAt != null
                }
            }
            rename("Alien 1080p", "Alien Bluray-2160p") shouldBe false
            // The title could have been chosen by hand, a lookup only replaces it when another one fits better.
            rename("xyz", "zyx (1986)") shouldBe true
            rename("abc", "Aliens") shouldBe true
            rename("abc 1080p", "abc 2160p") shouldBe false
            rename("Alien", "Aliens (1986)") shouldBe true
            // It can still be played.
            find("/movies/Aliens (1986)/Aliens (1986).mkv").shouldNotBeNull().lifecycleState shouldBe LifecycleState.READY.name
        }

        listOf(
            Triple("Alien", "Aliens", "Alien (1979)"),
            Triple("Alien", "Alien Romulus", "Alien (1979)"),
            Triple("Dune", "Dune Part Two", "Dune (1984)"),
        ).forEach { (name, title, newName) ->
            test("$name.mkv, which was matched to $title, is looked up again as $newName") {
                val root = addRoot("/movies")
                val file = write("/movies/$name.mkv")
                write("/movies/Other.mkv")
                root.scan()
                val link = match(file.toString(), title, titles.addUser("user"))

                file.moveTo(fs.getPath("/movies/$newName.mkv"))
                root.scan()

                find("/movies/$newName.mkv").shouldNotBeNull().run {
                    id shouldBe link.id
                    metadataId shouldBe MetadataId(title)
                    renamedAt.shouldNotBeNull()
                    lifecycleState shouldBe LifecycleState.READY.name
                }
            }
        }

        test("the show of episodes is looked up again when its folder gets the name of another one, or when they are moved there") {
            val root = addRoot("/tv", MediaKind.TV)
            val folder = fs.getPath("/tv/Kingdom/Season 1")
            (1..3).forEach { write("$folder/S01E0$it.mkv") }
            write("/tv/xyz/S01E01.mkv")
            root.scan()
            val show = titles.addShow("Kingdom", mapOf(1 to 3), hasFile = { _, _ -> false })
            db.execute("UPDATE metadata SET first_available_at = '2012-06-01T00:00:00Z' WHERE id = 'Kingdom'")
            MetadataDao(db)
                .find(show)
                .shouldNotBeNull()
                .firstAvailableAt
                .shouldNotBeNull()

            suspend fun link(
                path: String,
                episode: Int,
            ) = mediaLinkDao.updateMetadataIds(
                MediaLinkMetadataUpdate(find(path).shouldNotBeNull().id, MetadataId("Kingdom-s1e$episode"), show),
            )
            (1..3).forEach { link("$folder/S01E0$it.mkv", it) }
            link("/tv/xyz/S01E01.mkv", 1)

            /** Whether the show of the files has to be looked up. */
            suspend fun isRenamed(path: String): Boolean {
                val links = mediaLinkDao.findByBasePath(path)
                links.map { it.rootMetadataId }.distinct() shouldBe listOf(show)
                return links.map { it.renamedAt != null }.distinct().single()
            }

            fs.getPath("/tv/Dark").createDirectory()
            fs.getPath("$folder/S01E03.mkv").moveTo(fs.getPath("/tv/Dark/S01E03.mkv"))
            fs.getPath("/tv/xyz").moveTo(fs.getPath("/tv/zyx"))
            root.scan()
            isRenamed("/tv/Dark") shouldBe true
            isRenamed("/tv/zyx") shouldBe true

            fs.getPath("/tv/Kingdom").moveTo(fs.getPath("/tv/Kingdom {tvdb-1}"))
            root.scan()
            isRenamed("/tv/Kingdom {tvdb-1}") shouldBe false

            fs.getPath("/tv/Kingdom {tvdb-1}").moveTo(fs.getPath("/tv/Kingdom (2019)"))
            root.scan()
            isRenamed("/tv/Kingdom (2019)") shouldBe true
            mediaLinkDao.all().size shouldBe 4
        }

        test("the later position is kept when a file and its copy were both played") {
            val root = addRoot("/movies")
            val file = write("/movies/A.mkv", "same")
            write("/movies/B.mkv", "same")
            root.scan()
            val (first, second) = listOf("user", "other").map { titles.addUser(it) }
            match("/movies/A.mkv", "A", first)
            titles.addPosition(second, MetadataId("A"), 20.minutes)
            val copy = find("/movies/B.mkv").shouldNotBeNull()
            val b = titles.addMovie("B", hasFile = false)
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(copy.id, b, b))
            titles.addPosition(first, b, 70.minutes, Clock.System.now() + 1.minutes)

            file.deleteExisting()
            root.scan()

            statesDao.all().associate { it.userId to it.position } shouldBe mapOf(first to 70.minutes, second to 20.minutes)
            statesDao.all().map { it.mediaLinkId }.toSet() shouldBe setOf(copy.id)
        }

        test("an episode that gets another number is matched again, other names keep the title") {
            val root = addRoot("/tv", MediaKind.TV)
            val file = write("/tv/Show/Season 01/Show S01E01.mkv")
            root.scan()
            titles.addShow("show", mapOf(1 to 2), hasFile = { _, _ -> false })
            val episode = MetadataId("show-s1e1")
            val id = find(file.toString()).shouldNotBeNull().id
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(id, episode, MetadataId("show")))
            mediaLinkDao.setLifecycleState(id, LifecycleState.READY)

            val renamed = file.moveTo(file.resolveSibling("Show S01E01 Pilot.mkv"))
            root.scan()
            find(renamed.toString()).shouldNotBeNull().run {
                this.id shouldBe id
                metadataId shouldBe episode
            }

            val corrected = renamed.moveTo(file.resolveSibling("Show S01E02.mkv"))
            root.scan()
            find(corrected.toString()).shouldNotBeNull().run {
                this.id shouldBe id
                metadataId.shouldBeNull()
                lifecycleState shouldBe LifecycleState.NEW.name
            }
        }

        test("a file with several episodes keeps them when it is moved, until its name has others") {
            val root = addRoot("/tv", MediaKind.TV)
            val file = write("/tv/Show/Show S01E01-E02.mkv")
            root.scan()
            val show = titles.addShow("show", mapOf(1 to 2), hasFile = { _, _ -> false })
            val (first, second) = listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2"))
            val id = find(file.toString()).shouldNotBeNull().id
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(id, first, show, listOf(second)))

            val moved = fs.getPath("/tv/Show/Season 01").createDirectory().resolve("Show - 1x01-02.mkv")
            file.moveTo(moved)
            root.scan()
            find(moved.toString()).shouldNotBeNull().run {
                this.id shouldBe id
                metadataId shouldBe first
            }
            mediaLinkDao.findByMetadataId(second, ContentAccess.All).single().id shouldBe id

            val single = moved.moveTo(moved.resolveSibling("Show - S01E01.mkv"))
            root.scan()
            find(single.toString()).shouldNotBeNull().run {
                this.id shouldBe id
                metadataId.shouldBeNull()
            }
            mediaLinkDao.findByMetadataId(second, ContentAccess.All).shouldBeEmpty()
        }

        test("a copy gets all episodes of the deleted original") {
            val root = addRoot("/tv", MediaKind.TV)
            val file = write("/tv/Show/Show S01E01-E02.mkv", "same")
            root.scan()
            val show = titles.addShow("show", mapOf(1 to 2), hasFile = { _, _ -> false })
            val (first, second) = listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2"))
            val original = find(file.toString()).shouldNotBeNull().id
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(original, first, show, listOf(second)))
            val user = titles.addUser("user")
            titles.addPosition(user, first)

            write("/tv/Show/Season 01/Show S01E01-E02.mkv", "same")
            root.scan()
            // Linked by hand to the first one only.
            val copy = find("/tv/Show/Season 01/Show S01E01-E02.mkv").shouldNotBeNull().id
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(copy, first, show))
            file.deleteExisting()
            root.scan()

            find(file.toString()).shouldBeNull()
            mediaLinkDao.findAdditionalEpisodeIds(copy) shouldBe listOf(second)
            statesDao.findByUserIdAndMetadataId(user, second, ContentAccess.All).shouldNotBeNull().mediaLinkId shouldBe copy
        }

        test("a numbered file in the folder of another season is matched again") {
            val root = addRoot("/tv", MediaKind.TV)
            val file = write("/tv/Show/Season 1/05 - Title.mkv")
            root.scan()
            val show = titles.addShow("show", mapOf(1 to 5, 2 to 5), hasFile = { _, _ -> false })
            val episode = MetadataId("show-s1e5")
            val id = find(file.toString()).shouldNotBeNull().id
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(id, episode, show))

            val renamed = fs.getPath("/tv/Show/Staffel 1").createDirectory().resolve("05.mkv")
            file.moveTo(renamed)
            root.scan()
            find(renamed.toString()).shouldNotBeNull().metadataId shouldBe episode

            val corrected = fs.getPath("/tv/Show/Season 2").createDirectory().resolve("05.mkv")
            renamed.moveTo(corrected)
            root.scan()
            find(corrected.toString()).shouldNotBeNull().run {
                this.id shouldBe id
                metadataId.shouldBeNull()
            }
        }

        test("a replaced file is processed again and keeps its title and position, a first scan only stores the time") {
            val root = addRoot("/movies")
            write("/movies/A.mkv", "old")
            root.scan()
            val link = match("/movies/A.mkv", "A", titles.addUser("user"))
            mediaLinkDao.insertStreamDetails(
                listOf(
                    StreamEncoding(
                        id = StreamEncodingId("stream"),
                        mediaLinkId = link.id,
                        codecName = "h264",
                        type = StreamEncodingType.VIDEO,
                        default = true,
                    ),
                ),
            )
            // As stored before the time was.
            db.execute("UPDATE media_link SET modified_at = NULL, size_bytes = NULL")

            root.scan()
            find("/movies/A.mkv") shouldBe link
            mediaLinkDao.countStreamDetails(link.id) shouldBe 1

            write("/movies/A.mkv", "newer", time = 2_000)
            root.scan().mediaLinks.existingIds shouldBe listOf(link.id.value)
            find("/movies/A.mkv").shouldNotBeNull().run {
                metadataId shouldBe link.metadataId
                sizeBytes shouldBe 5
                modifiedAt shouldBe 2_000
                lifecycleState shouldBe LifecycleState.NEW.name
            }
            mediaLinkDao.countStreamDetails(link.id) shouldBe 0
            statesDao.all().single().mediaLinkId shouldBe link.id
        }

        test("removing missing files keeps watched marks and titles, and files that exist again") {
            val root = addRoot("/movies")
            val files = listOf("A", "B", "C").map { write("/movies/$it/$it.mkv") }
            root.scan()
            val user = titles.addUser("user")
            val link = match("/movies/A/A.mkv", "A", user)
            WatchedMediaDao(db).markWatched(user, MetadataId("A"))
            files.take(2).forEach { it.parent.deleteRecursively() }
            root.scan()
            write("/movies/B/B.mkv")

            scanner.removeMissing(mediaLinkDao.findMissing(), force = false) shouldBe 1

            mediaLinkDao.findById(link.id).shouldBeNull()
            libraryDao.fetchDirectoryByPath("/movies/A").shouldBeNull()
            find("/movies/B/B.mkv").shouldNotBeNull()
            WatchedMediaDao(db).findWatchedAt(user, listOf(MetadataId("A"))).keys shouldBe setOf(MetadataId("A"))

            fs.getPath("/movies/C").deleteRecursively()
            root.scan()
            fs.getPath("/movies").deleteRecursively()
            scanner.removeMissing(mediaLinkDao.findMissing(), force = true) shouldBe 0
        }

        test("a title is remembered as deleted with its file, but not when it was moved or its library folder is taken out") {
            val root = addRoot("/movies")
            val other = addRoot("/other")
            val files = listOf("A", "B", "C").map { write("/movies/$it/$it.mkv") }
            write("/other/D.mkv")
            listOf(root, other).forEach { it.scan() }
            val user = titles.addUser("user")
            val names = listOf("A", "B", "C", "D")
            files.zip(names).forEach { (file, name) -> match("$file", name, user) }
            match("/other/D.mkv", "D", user)
            val deleted = DeletedTitleDao(db)

            suspend fun findDeleted() =
                deleted
                    .find(names.map(::MetadataId))
                    .deleted
                    .map { it.value }
                    .toSet()

            files[0].parent.deleteRecursively()
            files[1].moveTo(fs.getPath("/movies/B.mkv"))
            root.scan()
            findDeleted().shouldBeEmpty()
            scanner.removeMissing(mediaLinkDao.findMissing(), force = false) shouldBe 1
            findDeleted() shouldBe setOf("A")
            scanner.remove(other)
            findDeleted() shouldBe setOf("A")
            scanner.remove(find("/movies/C/C.mkv").shouldNotBeNull())
            findDeleted() shouldBe setOf("A", "C")
        }
    })
