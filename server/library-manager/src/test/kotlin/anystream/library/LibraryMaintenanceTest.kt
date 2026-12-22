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

import anystream.commands.LibraryCommand
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.TargetKind
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testMediaChangeNotifier
import anystream.media.scanner.MediaFileScanner
import anystream.models.Directory
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coVerify
import io.mockk.mockk
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.moveTo
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class LibraryMaintenanceTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val fs by bindFileSystem()
        val scanner by bindForTest({ MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, testMediaChangeNotifier()) })
        val coordinator by bindForTest({ mockk<LibraryCoordinator>(relaxed = true) })
        val maintenance by bindForTest({
            LibraryMaintenance(mediaLinkDao, libraryDao, MetadataDao(db), SettingsDao(db), scanner, coordinator, fs)
        })

        suspend fun scannedRoot(): Directory {
            libraryDao.insertDefaultLibraries()
            val folder = fs.getPath("/movies").createDirectories()
            listOf("A.mkv", "B.mkv").forEachIndexed { index, name -> folder.resolve(name).writeText(name.repeat(index + 1)) }
            val root = libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first().id, "/movies")
            scanner.scan(root)
            return root
        }

        fun set(
            key: String,
            value: String,
        ) = db.execute("UPDATE setting SET value = ? WHERE key = ?", value, key)

        fun verifyScans(
            root: Directory,
            count: Int,
        ) = coVerify(exactly = count) {
            coordinator.submit(LibraryCommand.RescanDirectory(root.id), any(), RunCause.SCHEDULE)
        }

        val now = System.currentTimeMillis()
        val later = now + 31.days.inWholeMilliseconds

        test("files that a refresh of an earlier version left behind can be played again") {
            val titles = TestLibrary(db)
            val movie = titles.addMovie("movie", hasFile = false)

            suspend fun addMatchedFile(isAnalyzed: Boolean): MediaLinkId {
                val file = titles.addFile(movie)
                val stream = StreamEncoding(
                    id = StreamEncodingId(file.value),
                    mediaLinkId = file,
                    codecName = "h264",
                    type = StreamEncodingType.VIDEO,
                    default = true,
                )
                if (isAnalyzed) mediaLinkDao.insertStreamDetails(listOf(stream))
                mediaLinkDao.setLifecycleState(file, LifecycleState.MATCHED)
                return file
            }
            val left = addMatchedFile(isAnalyzed = true)
            val new = addMatchedFile(isAnalyzed = false)
            val working = addMatchedFile(isAnalyzed = true)
            SqliteJobDao(db).enqueue(testNewJobRow(Stage.ANALYZE, TargetKind.MEDIA_LINK, working.value, "/movie", nextAttemptAt = 0))

            maintenance.tick(now)
            mediaLinkDao.getLifecycleState(left) shouldBe LifecycleState.READY
            mediaLinkDao.getLifecycleState(new) shouldBe LifecycleState.MATCHED
            mediaLinkDao.getLifecycleState(working) shouldBe LifecycleState.MATCHED
        }

        test("missing files are removed once they are missing for the configured days") {
            val root = scannedRoot()
            fs.getPath("/movies/A.mkv").deleteExisting()
            scanner.scan(root)
            val libraryId = root.libraryId

            maintenance.tick(now + 29.days.inWholeMilliseconds)
            maintenance.findMissingFiles(libraryId).run {
                files.single().path shouldBe "/movies/A.mkv"
                total shouldBe 1
                keptDays shouldBe 30
            }

            set("libraries.trash_days", "0")
            maintenance.tick(later)
            mediaLinkDao.findByFilePath("/movies/A.mkv").shouldNotBeNull()

            set("libraries.trash_days", "30")
            // It isn't known whether it was on another disk.
            db.execute("UPDATE media_link SET modified_at = NULL")
            maintenance.tick(later)
            mediaLinkDao.findByFilePath("/movies/A.mkv").shouldNotBeNull()

            db.execute("UPDATE media_link SET modified_at = 1")
            fs.getPath("/movies").moveTo(fs.getPath("/unplugged"))
            maintenance.tick(later)
            fs.getPath("/movies").createDirectory()
            maintenance.tick(later)
            mediaLinkDao.findByFilePath("/movies/A.mkv").shouldNotBeNull()
            maintenance.removeMissingFiles(libraryId).run { removed to kept } shouldBe (0 to 1)

            fs.getPath("/movies").deleteExisting()
            fs.getPath("/unplugged").moveTo(fs.getPath("/movies"))
            maintenance.tick(later)
            mediaLinkDao.findByFilePath("/movies/A.mkv").shouldBeNull()
            mediaLinkDao.findByFilePath("/movies/B.mkv").shouldNotBeNull()
        }

        test("library folders are scanned in the configured interval") {
            val root = scannedRoot()
            maintenance.tick(now)
            maintenance.tick(now + 23.hours.inWholeMilliseconds)
            verifyScans(root, 0)
            maintenance.tick(now + 24.hours.inWholeMilliseconds)
            maintenance.tick(now + 25.hours.inWholeMilliseconds)
            verifyScans(root, 1)

            set("libraries.scan_interval", "\"0\"")
            maintenance.tick(later)
            verifyScans(root, 1)
            set("libraries.scan_interval", "2h")
            maintenance.tick(now + 27.hours.inWholeMilliseconds)
            verifyScans(root, 2)
        }

        test("files without a stored version are scanned once after the start") {
            val root = scannedRoot()
            db.execute("UPDATE media_link SET size_bytes = NULL, modified_at = NULL WHERE file_path LIKE '%A.mkv'")
            mediaLinkDao.hasUnknownVersion("/mov") shouldBe false
            maintenance.tick(now)
            maintenance.tick(now + 1.hours.inWholeMilliseconds)
            verifyScans(root, 1)

            scanner.scan(root)
            fs.getPath("/movies/A.mkv").moveTo(fs.getPath("/movies/Other.mkv"))
            val id = mediaLinkDao.findByFilePath("/movies/A.mkv")?.id.shouldNotBeNull()
            scanner.scan(root)
            mediaLinkDao.findByFilePath("/movies/Other.mkv")?.id shouldBe id
        }

        test("all library folders are scanned when a user asks for it") {
            val root = scannedRoot()
            set("libraries.scan_interval", "\"0\"")
            maintenance.tick(now, scansAll = true)
            coVerify(exactly = 1) { coordinator.submit(LibraryCommand.RescanDirectory(root.id), any(), RunCause.USER) }
        }

        test("a library folder is scanned when a missing file is back") {
            val root = scannedRoot()
            val file = fs.getPath("/movies/A.mkv")
            file.deleteExisting()
            scanner.scan(root)
            maintenance.tick(now)
            verifyScans(root, 0)

            file.writeText("A.mkv")
            maintenance.tick(now)
            verifyScans(root, 1)
        }
    })
