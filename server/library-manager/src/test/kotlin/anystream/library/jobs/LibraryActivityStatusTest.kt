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
import anystream.db.pojos.toMediaLink
import anystream.models.*
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.random.Random

class LibraryActivityStatusTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val fs by bindFileSystem()

        data class Folder(
            val library: LibraryId,
            val directory: DirectoryId,
            val links: MediaLinkDao,
        )

        suspend fun folder(): Folder {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            return Folder(library.id, directory.id, MediaLinkDao(db))
        }

        suspend fun Folder.file(
            name: String,
            state: LifecycleState = LifecycleState.SCANNED,
        ): MediaLinkId {
            val link = fs.getPath("/$name.mkv").createFile().toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory)
            links.insertLink(link)
            links.setLifecycleState(link.id, state)
            return link.id
        }

        fun Folder.row(
            stage: Stage,
            target: MediaLinkId? = null,
            root: JobId? = null,
            parent: JobId? = null,
            at: Long = 0,
        ) = testNewJobRow(
            stage,
            if (target == null) TargetKind.DIRECTORY else TargetKind.MEDIA_LINK,
            target?.value ?: directory.value,
            "/movies",
            at,
            library,
            directory,
            rootJobId = root,
            parentJobId = parent,
            maxAttempts = 2,
        )

        test("incremental run counters always match a rebuild from job rows") {
            repeat(25) { seed ->
                db.execute("DELETE FROM job")
                db.execute("DELETE FROM library_run")
                db.execute("DELETE FROM media_link")
                db.execute("DELETE FROM directory")
                db.execute("DELETE FROM library")
                val random = Random(seed)
                val folder = folder()
                val files = (0 until 6).map { folder.file("seed-$seed-$it") }
                val dao = SqliteJobDao(db)
                val root = dao.enqueue(folder.row(Stage.DISCOVER))
                dao.recordScanFiles(root, files.take(3), files.drop(1))
                val jobs = mutableListOf(root)
                var now = 1L
                repeat(60) {
                    if (dao.operationSummary(root)?.diagnosticsAvailable != true) return@repeat
                    now += 1
                    val pending = jobs.mapNotNull { dao.get(it) }.filter { !it.state.terminal }
                    when (random.nextInt(6)) {
                        0 -> {
                            val parent = pending.randomOrNull(random)?.id?.takeIf { random.nextBoolean() }
                            jobs += dao.enqueue(folder.row(Stage.entries.random(random), files.random(random), root, parent, now))
                        }

                        1 -> {
                            dao.claim(Stage.entries.random(random), "worker", now)
                        }

                        2 -> {
                            pending.randomOrNull(random)?.let {
                                val result = if (random.nextBoolean()) {
                                    JobResult.None
                                } else {
                                    JobResult(
                                        ItemChange(ItemChangeKind.MATCHED, "Title"),
                                    )
                                }
                                dao.complete(it.id, now, result)
                            }
                        }

                        3 -> {
                            pending.randomOrNull(random)?.let {
                                dao.fail(
                                    it.id,
                                    "nope",
                                    now,
                                    terminal = random.nextBoolean(),
                                    problem = JobProblem(ProblemCode.entries.random(random)),
                                )
                            }
                        }

                        4 -> {
                            pending.randomOrNull(random)?.let { dao.cancel(it.id, now) }
                        }

                        else -> {
                            if (random.nextInt(10) == 0) dao.cancelRun(root, now)
                        }
                    }
                    val incremental = dao.operationSummary(root)?.takeIf { it.diagnosticsAvailable } ?: return@repeat
                    dao.reconcileRuns(now)
                    dao.operationSummary(root) shouldBe incremental
                }
            }
        }

        test("a retried problem shows its retry time, then resolves with the run's cause and user") {
            val folder = folder()
            val file = folder.file("dune")
            val dao = SqliteJobDao(db)
            val user = UserId("user-1")
            val root = dao.enqueue(folder.row(Stage.IDENTIFY, file).copy(cause = RunCause.USER, requestedBy = user))
            dao.claim(Stage.IDENTIFY, "worker", 1)
            dao.fail(root, "timeout", 2, retryAt = 50, problem = JobProblem(ProblemCode.PROVIDER_UNAVAILABLE, "timeout"))
            val problem = dao.findItemSummary(file)!!.problems.single()
            problem.code shouldBe ProblemCode.PROVIDER_UNAVAILABLE
            problem.retryAt shouldBe 50L
            problem.cause shouldBe RunCause.USER
            dao.claim(Stage.IDENTIFY, "worker", 60).shouldNotBeNull()
            dao.complete(root, 61, JobResult(ItemChange(ItemChangeKind.MATCHED, "Dune")))
            dao.findItemSummary(file)!!.problems.size shouldBe 0
            val change = dao.itemDetail(file)!!.lastChange!!
            change.kind shouldBe ItemChangeKind.MATCHED
            change.title shouldBe "Dune"
            change.cause shouldBe RunCause.USER
            change.userId shouldBe user
            dao.operationSummary(root)!!.requestedBy shouldBe user
        }

        test("a provider that can't be reached is asked again later with growing pauses, without an active job") {
            val folder = folder()
            fs.getPath("/movies").createDirectory()
            val file = folder.file("movies/dune")
            val dao = SqliteJobDao(db)
            val retries = ProviderRetries(db, dao)
            val down = JobProblem(ProblemCode.PROVIDER_UNAVAILABLE, "down")
            val minute = 60_000L

            /** Fails all quick attempts and returns when the next one follows. */
            suspend fun fail(at: Long): Long? {
                repeat(QUICK_ATTEMPTS) {
                    val job = dao.claim(Stage.IDENTIFY, "worker", at).shouldNotBeNull()
                    dao.fail(job.row.id, "down", at, retryAt = at, problem = down)
                }
                dao.claim(Stage.IDENTIFY, "worker", at) shouldBe null
                dao.activeOperations().size shouldBe 0
                folder.links.getLifecycleState(file) shouldBe LifecycleState.FAILED
                return dao
                    .findItemSummary(file)!!
                    .problems
                    .single()
                    .retryAt
            }

            dao.enqueue(folder.row(Stage.IDENTIFY, file, at = 1).copy(maxAttempts = 5))
            val start = 1L
            var next = fail(start).shouldNotBeNull()
            next shouldBe start + 15 * minute
            retries.tick(next - 1)
            dao.claim(Stage.IDENTIFY, "worker", next) shouldBe null
            val pauses = mutableListOf<Long>()
            while (true) {
                val at = next
                // A restart doesn't lose the time.
                ProviderRetries(db, SqliteJobDao(db)).tick(at)
                retries.tick(at)
                next = fail(at) ?: break
                pauses += (next - at) / minute
            }
            pauses.take(4) shouldBe listOf(60L, 360L, 1440L, 1440L)
            pauses.drop(2).toSet() shouldBe setOf(1440L)

            // Another attempt of the user starts from the beginning.
            dao.enqueue(folder.row(Stage.IDENTIFY, file, at = next).copy(maxAttempts = 5))
            fail(next) shouldBe next + 15 * minute
        }

        test("a cancelled run isn't started again soon while a provider can't be reached") {
            val folder = folder()
            fs.getPath("/movies").createDirectory()
            val file = folder.file("movies/dune")
            val dao = SqliteJobDao(db)
            val retries = ProviderRetries(db, dao)
            val hour = 60 * 60_000L
            val run = dao.enqueue(folder.row(Stage.IDENTIFY, file, at = 1))
            dao.claim(Stage.IDENTIFY, "worker", 1).shouldNotBeNull()
            dao.fail(run, "down", 1, retryAt = 30_000, problem = JobProblem(ProblemCode.PROVIDER_UNAVAILABLE, "down"))
            dao.cancelRun(run, 2)
            retries.tick(hour)
            dao.claim(Stage.IDENTIFY, "worker", hour) shouldBe null

            // The next one is cancelled before it fails.
            retries.tick(25 * hour)
            val next = dao.claim(Stage.IDENTIFY, "worker", 25 * hour).shouldNotBeNull()
            dao.cancelRun(next.rootJobIdForChildren, 25 * hour)
            dao.complete(next.row.id, 25 * hour)
            retries.tick(26 * hour)
            dao.claim(Stage.IDENTIFY, "worker", 26 * hour) shouldBe null
        }

        test("a choice of the user isn't repeated later") {
            val folder = folder()
            val file = folder.file("dune")
            val dao = SqliteJobDao(db)
            val payload = JobPayload.ManualMatch(RemoteId.parseOrThrow("wire:movie:1")).encode()
            val job = dao.enqueue(folder.row(Stage.IDENTIFY, file).copy(payload = payload))
            dao.fail(job, "down", 1, terminal = true, problem = JobProblem(ProblemCode.PROVIDER_UNAVAILABLE))
            dao
                .findItemSummary(file)!!
                .problems
                .single()
                .retryAt shouldBe null
        }

        test("a problem isn't solved while the file waits for its title") {
            val folder = folder()
            val file = folder.file("dune")
            val dao = SqliteJobDao(db)
            val failed = dao.enqueue(folder.row(Stage.IDENTIFY, file))
            dao.fail(failed, "", 1, terminal = true, problem = JobProblem(ProblemCode.NEEDS_EPISODE))
            val retry = dao.enqueue(folder.row(Stage.IDENTIFY, file, at = 2))
            val refresh = dao.enqueue(
                testNewJobRow(Stage.REFRESH_METADATA, TargetKind.METADATA, "wire:tv:1", "/metadata", 2, folder.library, folder.directory),
            )
            val held = dao.enqueue(folder.row(Stage.IDENTIFY, file, root = retry, parent = refresh, at = 2))
            dao.complete(retry, 3)
            dao.findItemSummary(file)!!.problems.map { it.code } shouldBe listOf(ProblemCode.NEEDS_EPISODE)
            dao.complete(refresh, 4)
            dao.complete(held, 5, JobResult(ItemChange(ItemChangeKind.MATCHED, "Dune")))
            dao.findItemSummary(file)!!.problems.size shouldBe 0
        }

        test("problems from different stages are raised and cleared independently") {
            val folder = folder()
            val file = folder.file("arrival")
            val dao = SqliteJobDao(db)
            val identify = dao.enqueue(folder.row(Stage.IDENTIFY, file))
            dao.complete(identify, 1, JobResult(problem = JobProblem(ProblemCode.UNCERTAIN_MATCH, "Arrival", target = "match")))
            val analyze = dao.enqueue(folder.row(Stage.ANALYZE, file, at = 2))
            dao.fail(analyze, "probe", 3, terminal = true, problem = JobProblem(ProblemCode.PROBE_FAILED))
            dao.findItemSummary(file)!!.problems.map { it.code } shouldContainExactlyInAnyOrder
                listOf(ProblemCode.UNCERTAIN_MATCH, ProblemCode.PROBE_FAILED)
            dao.listItems(problem = ProblemCode.PROBE_FAILED).map { it.mediaLinkId } shouldBe listOf(file)
            dao.problemCounts(folder.library) shouldBe mapOf(ProblemCode.UNCERTAIN_MATCH to 1, ProblemCode.PROBE_FAILED to 1)

            val retry = dao.enqueue(folder.row(Stage.ANALYZE, file, at = 4))
            dao.complete(retry, 5)
            dao.findItemSummary(file)!!.problems.map { it.code } shouldBe listOf(ProblemCode.UNCERTAIN_MATCH)

            val uncertain = dao.findItemSummary(file)!!.problems.single()
            dao.dismissProblem(uncertain.id, UserId("user-1"), 6) shouldBe true
            dao.findItemSummary(file)!!.problems.size shouldBe 0
        }

        test("work held under a failed metadata refresh inherits a provider problem") {
            val folder = folder()
            val file = folder.file("show-episode")
            val dao = SqliteJobDao(db)
            val refresh = dao.enqueue(
                testNewJobRow(Stage.REFRESH_METADATA, TargetKind.METADATA, "wire:tv:1", "/metadata", 0, folder.library, folder.directory),
            )
            val held = dao.enqueue(folder.row(Stage.IDENTIFY, file, parent = refresh))
            dao.fail(refresh, "down", 1, terminal = true, problem = JobProblem(ProblemCode.PROVIDER_UNAVAILABLE, "Provider is down"))
            dao.get(held)?.state shouldBe null
            val problem = dao.findItemSummary(file)!!.problems.single()
            problem.code shouldBe ProblemCode.PROVIDER_UNAVAILABLE
            problem.stage shouldBe Stage.IDENTIFY
            folder.links.getLifecycleState(file) shouldBe LifecycleState.FAILED
        }

        test("scan outcomes are counted once per file as each file finishes") {
            val folder = folder()
            val ready = folder.file("ready", LifecycleState.READY)
            val broken = folder.file("broken")
            val removed = folder.file("removed", LifecycleState.READY)
            val new = folder.file("new")
            val dao = SqliteJobDao(db)
            val brokenRun = dao.enqueue(folder.row(Stage.ANALYZE, broken))
            dao.fail(brokenRun, "probe", 1, terminal = true, problem = JobProblem(ProblemCode.PROBE_FAILED))

            val scan = dao.enqueue(folder.row(Stage.DISCOVER, at = 10))
            dao.recordScanFiles(scan, listOf(ready, broken, removed), listOf(ready, broken, new))
            val identify = dao.enqueue(folder.row(Stage.IDENTIFY, new, scan, at = 11))
            dao.operationSummary(scan)!!.filesProcessed shouldBe 3
            folder.links.setLifecycleState(new, LifecycleState.READY)
            dao.complete(identify, 12, JobResult(ItemChange(ItemChangeKind.MATCHED, "New")))
            dao.complete(scan, 13)
            val summary = dao.operationSummary(scan)!!
            summary.filesTotal shouldBe 4
            summary.filesProcessed shouldBe 4
            summary.itemsAdded shouldBe 1
            summary.itemsSkipped shouldBe 1
            summary.itemsFailed shouldBe 1
            summary.itemsRemoved shouldBe 1
            summary.state shouldBe ScanState.Partial
        }
    })
