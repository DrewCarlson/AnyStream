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

import anystream.commands.JobId
import anystream.db.*
import anystream.db.WantedTitleDao
import anystream.db.pojos.toMediaLink
import anystream.models.*
import anystream.models.ProblemCode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.io.path.createFile

class LibraryRunStorageTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val fs by bindFileSystem()
        val day = 24L * 60 * 60 * 1000

        test("task targets are labelled with file names and folder paths") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val item = fs.getPath("/Memento (2000).mkv").createFile().toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
            MediaLinkDao(db).insertLink(item)
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(
                testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, directory.id.value, "/movies", 0, library.id, directory.id),
            )
            dao.enqueue(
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
            dao.enqueue(
                testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, "gone", "/movies/gone", 0, library.id, directory.id, rootJobId = root),
            )
            val tasks = dao.scanTasksPage(root, 10)
            val labels = dao.targetLabels(tasks)
            tasks.map { labels[it.id] } shouldBe listOf(null, "Memento (2000).mkv", "/movies")
        }

        test("settled tasks disappear immediately while current file errors survive") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val links = MediaLinkDao(db)
            val item = fs.getPath("/broken.mp4").createFile().toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
            links.insertLink(item)
            links.setLifecycleState(item.id, LifecycleState.FAILED)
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
            dao.get(root).shouldBeNull()
            dao.get(child).shouldBeNull()
            dao.operationSummary(root)!!.itemsFailed shouldBe 1
            dao.operationSummary(root)!!.diagnosticsAvailable shouldBe false
            dao
                .findItemSummary(item.id)!!
                .problems
                .single()
                .message shouldBe "File unavailable"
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
            dao.reconcileRuns(100 * day)
            dao.operationSummary(root).shouldBeNull()
            dao.get(next).shouldNotBeNull()
            libraries.fetchDirectory(directory.id)!!.lastScannedAt shouldBe 2L
        }

        test("only a scan of the whole library folder counts as its last scan") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val root = libraries.insertDirectory(null, library.id, "/movies")
            val folder = libraries.insertDirectory(root.id, library.id, "/movies/Alien")
            val dao = SqliteJobDao(db)

            suspend fun scan(
                directory: Directory,
                completedAt: Long,
            ) {
                val path = "/${library.id.value}/${directory.id.value}"
                val job = testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, directory.id.value, path, 0, library.id, directory.id)
                dao.complete(dao.enqueue(job), completedAt)
            }

            scan(folder, completedAt = 2)
            libraries.fetchDirectory(root.id)!!.lastScannedAt.shouldBeNull()
            scan(root, completedAt = 3)
            libraries.fetchDirectory(root.id)!!.lastScannedAt shouldBe 3L
            scan(folder, completedAt = 4)
            libraries.fetchDirectory(root.id)!!.lastScannedAt shouldBe 3L
        }

        test("artwork keeps its live dependencies until it settles") {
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
            dao.reconcileRuns(100 * day)
            dao.get(root).shouldNotBeNull()
            dao.get(image).shouldNotBeNull()
            dao.complete(image, 100 * day)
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
            dao.get(root).shouldBeNull()
            dao.operationSummary(root)!!.state shouldBe ScanState.Cancelled
        }

        test("repeated scans replace the previous state without accumulating records") {
            val dao = SqliteJobDao(db)
            repeat(105) {
                val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", it.toLong()))
                dao.complete(root, it + 1L)
            }
            dao.listOperations(limit = 200).size shouldBe 1
            db.fetchCount(anystream.db.tables.references.JOB) shouldBe 0
            db.fetchCount(
                org.jooq.impl.DSL
                    .table("library_run_item"),
            ) shouldBe 0
            db.fetchCount(
                org.jooq.impl.DSL
                    .table("library_run"),
            ) shouldBe 1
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
            dao.get(waiting).shouldBeNull()
            dao.operationSummary(root)!!.state shouldBe ScanState.Failed
        }
        test("completion preserves millisecond timestamps beyond the integer range") {
            val dao = SqliteJobDao(db)
            val startedAt = 1_792_806_409_847L
            val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", startedAt))
            dao.complete(root, startedAt + 15_000)
            dao.operationSummary(root)!!.startedAt shouldBe startedAt
            dao.operationSummary(root)!!.completedAt shouldBe startedAt + 15_000
            dao.reconcileRuns(startedAt + 8 * day)
            dao.operationSummary(root)!!.completedAt shouldBe startedAt + 15_000
        }

        test("an older run finishing late cannot replace the latest state") {
            val dao = SqliteJobDao(db)
            val row = testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", 0)
            val older = dao.enqueue(row)
            val newer = dao.enqueue(row.copy(nextAttemptAt = 1))
            dao.complete(newer, 10)
            dao.listOperations().size shouldBe 2
            dao.complete(older, 20)
            dao.listOperations().map { it.rootJobId } shouldBe listOf(newer)
            dao.operationSummary(newer)!!.completedAt shouldBe 10L
            dao.get(older).shouldBeNull()
        }

        test("latest state is separate for each library folder and operation type") {
            val dao = SqliteJobDao(db)
            val row = testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", 0)
            val scopes = listOf(
                row,
                row.copy(directoryId = DirectoryId("another-folder")),
                row.copy(libraryId = LibraryId("another-library")),
                row.copy(stage = Stage.REFRESH_METADATA),
                row.copy(stage = Stage.IDENTIFY, targetKind = TargetKind.LIBRARY),
            )
            repeat(3) {
                scopes.forEach { dao.complete(dao.enqueue(it), 10) }
            }
            dao.listOperations().size shouldBe scopes.size
            db.fetchCount(anystream.db.tables.references.JOB) shouldBe 0
        }

        test("a completed dependency survives until another run releases it") {
            val dao = SqliteJobDao(db)
            val parent = dao.enqueue(testNewJobRow(Stage.REFRESH_METADATA, TargetKind.METADATA, "show", "/show", 0))
            val child = dao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, "episode", "/episode", 0, parentJobId = parent))
            dao.complete(parent, 1)
            dao.get(parent).shouldNotBeNull()
            dao
                .claim(Stage.IDENTIFY, "worker", 2)
                .shouldNotBeNull()
                .row.id shouldBe child
            dao.complete(child, 3)
            dao.get(parent).shouldBeNull()
            dao.get(child).shouldBeNull()
            dao.operationSummary(parent)!!.state shouldBe ScanState.Completed
        }

        test("background failures survive task compaction in the latest summary") {
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", 0))
            val image = dao.enqueue(testNewJobRow(Stage.FETCH_IMAGE, TargetKind.IMAGE, "poster", "/poster", 0, rootJobId = root))
            dao.complete(root, 1)
            dao.fail(image, "Image service unavailable", 2, terminal = true)
            dao.get(image).shouldBeNull()
            val summary = dao.operationSummary(root)!!
            summary.state shouldBe ScanState.Completed
            summary.failedCount shouldBe 1
            summary.lastError shouldBe "Image service unavailable"
        }

        test("startup compacts old settled task history without a retention clock") {
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", 0))
            db.execute("UPDATE job SET state = 'DONE', completed_at = 1, updated_at = 1 WHERE id = ?", root.value)
            dao.reconcileRuns(2)
            dao.get(root).shouldBeNull()
            dao.operationSummary(root)!!.completedAt shouldBe 1L
            dao.reconcileRuns(1000 * day)
            dao.operationSummary(root)!!.completedAt shouldBe 1L
            db.fetchCount(
                org.jooq.impl.DSL
                    .table("library_run"),
            ) shouldBe 1
        }

        test("removing a folder also removes its latest run state") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(
                testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, directory.id.value, "/movies", 0, library.id, directory.id),
            )
            dao.complete(root, 1)
            db.execute("DELETE FROM directory WHERE id = ?", directory.id.value)
            dao.operationSummary(root).shouldBeNull()
        }

        test("cancellation settles dependent runs without a scheduled sweep") {
            val dao = SqliteJobDao(db)
            val parent = dao.enqueue(testNewJobRow(Stage.REFRESH_METADATA, TargetKind.METADATA, "show", "/show", 0))
            val child = dao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, "episode", "/episode", 0, parentJobId = parent))
            dao.cancelRun(parent, 1)
            dao.get(parent).shouldBeNull()
            dao.get(child).shouldBeNull()
            dao.operationSummary(parent)!!.state shouldBe ScanState.Cancelled
            dao.operationSummary(child)!!.state shouldBe ScanState.Failed
        }

        test("a job fails at once when the one it waits for has failed already") {
            val dao = SqliteJobDao(db)
            // Keeps the failed job, the work of a settled run is deleted.
            val run = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.LIBRARY, "library", "/library", 0))
            val parent = dao.enqueue(testNewJobRow(Stage.REFRESH_METADATA, TargetKind.METADATA, "show", "/show", 0, rootJobId = run))
            dao.fail(parent, "Not found", 1, terminal = true)
            dao.get(parent)!!.state shouldBe JobState.FAILED

            val child = dao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, "episode", "/episode", 2, parentJobId = parent))
            dao.operationSummary(child)!!.state shouldBe ScanState.Failed
        }

        test("resolving an unmatched file replaces its issue rather than retaining error history") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val links = MediaLinkDao(db)
            val item = fs.getPath("/unmatched.mp4").createFile().toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
            links.insertLink(item)
            val dao = SqliteJobDao(db)
            val row = testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, item.id.value, "/unmatched.mp4", 0, library.id, directory.id)
            val unmatched = dao.enqueue(row)
            links.setLifecycleState(item.id, LifecycleState.SCANNED)
            dao.complete(unmatched, 1, JobResult(problem = JobProblem(ProblemCode.NO_MATCH, "Choose a match")))
            dao.get(unmatched).shouldBeNull()
            dao
                .listItems(verbState = anystream.models.api.ItemVerbState.UNMATCHED)
                .single()
                .problems
                .single()
                .message shouldBe
                "Choose a match"
            val retry = dao.enqueue(row.copy(nextAttemptAt = 2))
            links.setLifecycleState(item.id, LifecycleState.READY)
            dao.complete(retry, 3)
            dao.findItemSummary(item.id)!!.problems.size shouldBe 0
            dao.itemDetail(item.id)!!.lastChange!!.kind shouldBe ItemChangeKind.RESOLVED
            dao.listOperations().single().rootJobId shouldBe retry
            dao.listOperations().single().itemsFailed shouldBe 0
            db.fetchCount(anystream.db.tables.references.JOB) shouldBe 0
        }

        test("library rescans replace each folder scan without a separate library history") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val folders = listOf("/movies", "/more-movies").map { libraries.insertDirectory(null, library.id, it) }
            val dao = SqliteJobDao(db)
            val coordinator = anystream.library.LibraryCoordinator(
                anystream.library.CommandCoordinator(
                    dao,
                    anystream.library.NoOpPolicyResolver(),
                    DaoJobScopeResolver(libraries, MediaLinkDao(db), MetadataDao(db), WantedTitleDao(db)),
                ),
                libraries,
            )
            repeat(3) { round ->
                val acceptances = coordinator.rescanLibrary(library.id)
                acceptances.size shouldBe 2
                acceptances.forEach { acceptance ->
                    val id = (acceptance as anystream.commands.CommandAcceptance.Accepted).jobId
                    val job = dao.get(id)!!
                    job.targetKind shouldBe TargetKind.DIRECTORY
                    job.trigger shouldBe JobTrigger.MANUAL
                    dao.folderActivity(library.id, job.directoryId)!!.latestScan!!.rootJobId shouldBe id
                    dao.complete(id, System.currentTimeMillis())
                }
                dao.listOperations().size shouldBe 2
                folders.forEach { folder ->
                    val status = dao.folderActivity(library.id, folder.id)!!
                    status.activeOperation.shouldBeNull()
                    status.latestScan!!.directoryId shouldBe folder.id
                    status.latestScan.state shouldBe ScanState.Completed
                }
                db.fetchCount(anystream.db.tables.references.JOB) shouldBe 0
            }
            val legacy = dao.enqueue(
                testNewJobRow(Stage.DISCOVER, TargetKind.LIBRARY, library.id.value, "/library", 0, library.id, folders.first().id),
            )
            dao.complete(legacy, 10)
            dao.operationSummary(legacy).shouldBeNull()
            dao.listOperations().size shouldBe 2
        }

        test("a folder that can't be read stays the last problem of a run") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val folder = libraries.insertDirectory(null, library.id, "/movies")
            val dao = SqliteJobDao(db)

            suspend fun enqueue(
                stage: Stage,
                target: String,
                root: JobId? = null,
            ) = dao.enqueue(testNewJobRow(stage, TargetKind.DIRECTORY, target, "/movies", 0, library.id, folder.id, rootJobId = root))
            val root = enqueue(Stage.DISCOVER, folder.id.value)
            val (first, second, last) = List(3) { enqueue(Stage.DISCOVER, "folder$it", root) }
            dao.fail(first, "timeout", 1, terminal = true, problem = JobProblem(ProblemCode.PROVIDER_UNAVAILABLE, "timeout"))
            dao.fail(second, "gone", 2, terminal = true, problem = JobProblem(ProblemCode.PATH_UNAVAILABLE, "gone"))
            dao.fail(last, "unknown", 3, terminal = true, problem = JobProblem(ProblemCode.NO_MATCH, "unknown"))
            dao.operationSummary(root)!!.lastProblemCode shouldBe ProblemCode.PATH_UNAVAILABLE
        }

        test("a successful scan tells which folders it couldn't read") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val folder = libraries.insertDirectory(null, library.id, "/movies")
            val dao = SqliteJobDao(db)
            val root = dao.enqueue(
                testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, folder.id.value, "/movies", 0, library.id, folder.id),
            )
            dao.complete(root, 1, JobResult(problem = JobProblem(ProblemCode.PATH_UNAVAILABLE, "Couldn't read /movies/A")))
            val run = dao.operationSummary(root).shouldNotBeNull()
            run.state shouldBe ScanState.Completed
            run.lastProblemCode shouldBe ProblemCode.PATH_UNAVAILABLE
            run.lastError shouldBe "Couldn't read /movies/A"
        }

        test("folder status retains current non-scan errors until that operation succeeds") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val folder = libraries.insertDirectory(null, library.id, "/movies")
            val dao = SqliteJobDao(db)
            val row = testNewJobRow(Stage.FETCH_IMAGE, TargetKind.IMAGE, "poster", "/poster", 0, library.id, folder.id)
            val failed = dao.enqueue(row)
            dao.fail(failed, "Image provider unavailable", 1, terminal = true)
            dao
                .folderActivity(library.id, folder.id)!!
                .operationErrors
                .single()
                .lastError shouldBe "Image provider unavailable"
            dao.get(failed).shouldBeNull()
            val retry = dao.enqueue(row.copy(nextAttemptAt = 2))
            dao.complete(retry, 3)
            dao.folderActivity(library.id, folder.id)!!.operationErrors.size shouldBe 0
        }
    })
