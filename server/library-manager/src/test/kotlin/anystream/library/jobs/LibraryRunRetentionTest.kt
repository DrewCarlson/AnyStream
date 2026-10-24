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
package anystream.library.jobs

import anystream.db.*
import anystream.db.pojos.toMediaLink
import anystream.models.*
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.io.path.createFile

class LibraryRunRetentionTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val fs by bindFileSystem()
        val day = 24L * 60 * 60 * 1000

        test("diagnostics expire without deleting summaries or latest item errors") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val links = MediaLinkDao(db)
            val item = fs.getPath("/broken.mp4").createFile().toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
            links.insertLink(item)
            links.setLifecycleState(item.id, LifecycleState.FAILED, "File unavailable")
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(
                testNewJobRow(
                    Stage.DISCOVER,
                    TargetKind.DIRECTORY,
                    directory.id.value,
                    "/movies",
                    0,
                    library.id,
                    directory.id,
                ),
            )
            val child = dao.enqueue(
                testNewJobRow(
                    Stage.IDENTIFY,
                    TargetKind.MEDIA_LINK,
                    item.id.value,
                    "/movies/file",
                    0,
                    library.id,
                    directory.id,
                    rootJobId = root,
                ),
            )
            dao.fail(child, "File unavailable", 1, terminal = true)
            dao.complete(root, 2)
            val summary = dao.operationSummary(root)!!
            summary.itemsAdded shouldBe 0
            summary.itemsFailed shouldBe 1
            dao.maintainHistory(8 * day)
            dao.get(root).shouldBeNull()
            dao.get(child).shouldBeNull()
            dao.jobLog(child).size shouldBe 0
            dao.operationSummary(root)!!.itemsFailed shouldBe 1
            dao.operationSummary(root)!!.diagnosticsAvailable shouldBe false
            dao.findItemSummary(item.id)!!.lifecycleError shouldBe "File unavailable"
            val next = dao.enqueue(
                testNewJobRow(
                    Stage.DISCOVER,
                    TargetKind.DIRECTORY,
                    directory.id.value,
                    "/movies",
                    8 * day,
                    library.id,
                    directory.id,
                ),
            )
            (next.value > child.value) shouldBe true
            dao.maintainHistory(100 * day)
            dao.operationSummary(root).shouldBeNull()
            dao.get(next).shouldNotBeNull()
            libraries.fetchDirectory(directory.id)!!.lastScannedAt shouldBe 2L
        }

        test("artwork does not hold file completion open and active diagnostics survive retention") {
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", 0))
            val image = dao.enqueue(
                testNewJobRow(
                    Stage.FETCH_IMAGE,
                    TargetKind.IMAGE,
                    "poster",
                    "/movies/poster",
                    0,
                    rootJobId = root,
                ),
            )
            dao.complete(root, 10)
            dao.operationSummary(root)!!.state shouldBe ScanState.Completed
            dao.operationSummary(root)!!.backgroundTasks shouldBe 1
            dao.maintainHistory(100 * day)
            dao.get(root).shouldNotBeNull()
            dao.get(image).shouldNotBeNull()
            dao.complete(image, 100 * day)
            dao.maintainHistory(108 * day)
            dao.get(image).shouldBeNull()
        }

        test("cancellation rejects late children and settles after worker acknowledgement") {
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", 0))
            dao.claim(Stage.DISCOVER, "worker", 1)
            dao.cancelRun(root, 2) shouldBe 1
            val late = dao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, "late", "/movies/late", 3, rootJobId = root))
            dao.get(late)!!.state shouldBe JobState.CANCELLED
            dao.complete(root, 4)
            dao.get(root)!!.state shouldBe JobState.CANCELLED
            dao.operationSummary(root)!!.state shouldBe ScanState.Cancelled
        }

        test("completed run retention is capped per library") {
            val dao = SqliteJobDao(db)
            repeat(105) {
                val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", it.toLong()))
                dao.complete(root, it + 1L)
            }
            dao.maintainHistory(200)
            dao.listOperations(limit = 200).size shouldBe 100
        }

        test("whole library work has no arbitrary first folder scope") {
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.LIBRARY, "library", "/library", 0))
            dao.operationSummary(root)!!.directoryId.shouldBeNull()
            dao.operationSummary(root)!!.targetPath shouldBe "All folders"
        }
        test("ready outcomes count files once and survive task compaction") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val links = MediaLinkDao(db)
            val item = fs.getPath("/new.mp4").createFile().toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
            links.insertLink(item)
            links.setLifecycleState(item.id, LifecycleState.SCANNED)
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(
                testNewJobRow(
                    Stage.DISCOVER,
                    TargetKind.DIRECTORY,
                    directory.id.value,
                    "/movies",
                    0,
                    library.id,
                    directory.id,
                ),
            )
            dao.recordScanFiles(root, emptyList(), listOf(item.id))
            val identify = dao.enqueue(
                testNewJobRow(
                    Stage.IDENTIFY,
                    TargetKind.MEDIA_LINK,
                    item.id.value,
                    "/movies/new",
                    0,
                    library.id,
                    directory.id,
                    rootJobId = root,
                ),
            )
            val enrich = dao.enqueue(
                testNewJobRow(
                    Stage.ENRICH,
                    TargetKind.MEDIA_LINK,
                    item.id.value,
                    "/movies/new",
                    0,
                    library.id,
                    directory.id,
                    rootJobId = root,
                ),
            )
            dao.complete(identify, 1)
            dao.operationSummary(root)!!.itemsAdded shouldBe 0
            links.setLifecycleState(item.id, LifecycleState.READY)
            dao.complete(enrich, 2)
            dao.complete(root, 3)
            dao.operationSummary(root)!!.itemsAdded shouldBe 1
            dao.operationSummary(root)!!.filesTotal shouldBe 1
            dao.maintainHistory(8 * day)
            dao.operationSummary(root)!!.itemsAdded shouldBe 1
            val second = dao.enqueue(
                testNewJobRow(
                    Stage.DISCOVER,
                    TargetKind.DIRECTORY,
                    directory.id.value,
                    "/movies",
                    8 * day,
                    library.id,
                    directory.id,
                ),
            )
            dao.recordScanFiles(second, listOf(item.id), listOf(item.id))
            dao.complete(second, 8 * day + 1)
            dao.operationSummary(second)!!.itemsAdded shouldBe 0
            dao.operationSummary(second)!!.itemsSkipped shouldBe 1
        }

        test("failed dependencies settle waiting work instead of keeping runs forever") {
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(testNewJobRow(Stage.REFRESH_METADATA, TargetKind.METADATA, "show", "/show", 0))
            val waiting = dao.enqueue(
                testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, "episode", "/episode", 0, parentJobId = root, rootJobId = root),
            )
            dao.fail(root, "Provider unavailable", 1, terminal = true)
            dao.get(waiting)!!.state shouldBe JobState.FAILED
            dao.operationSummary(root)!!.state shouldBe ScanState.Failed
        }
        test("completion preserves millisecond timestamps beyond the integer range") {
            val dao = SqliteJobDao(db)
            val startedAt = 1_792_806_409_847L
            val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", startedAt))
            dao.complete(root, startedAt + 15_000)
            dao.operationSummary(root)!!.startedAt shouldBe startedAt
            dao.operationSummary(root)!!.completedAt shouldBe startedAt + 15_000
            dao.maintainHistory(startedAt + 8 * day)
            dao.operationSummary(root)!!.completedAt shouldBe startedAt + 15_000
        }

    })
