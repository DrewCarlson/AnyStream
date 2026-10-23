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
package anystream.library.observability

import anystream.commands.JobId
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.db.tables.references.JOB
import anystream.db.tables.references.JOB_LOG
import anystream.library.jobs.JobState
import anystream.library.jobs.testNewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.models.Descriptor
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.time.Duration

/**
 * `ActivityQueries` is a thin wrapper over `JobDao` + `MediaLinkDao` that
 * powers the admin "Activity" tab. Each test seeds the DB through
 * `SqliteJobDao` / `MediaLinkDao` and asserts the aggregates the UI will
 * read.
 */
class ActivityQueriesTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val fs by bindFileSystem()

        fun newRow(
            stage: Stage,
            target: String,
            nextAt: Long = 0L,
        ) = testNewJobRow(
            stage = stage,
            targetKind = TargetKind.LIBRARY,
            targetId = target,
            targetPath = "/$target",
            nextAttemptAt = nextAt,
        )

        suspend fun seedDirectory() =
            run {
                // First call inserts the defaults; subsequent calls no-op (returns
                // false). Either way we need at least one library row.
                libraryDao.insertDefaultLibraries()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val moviesRoot = fs.getPath("/movies-${java.util.UUID.randomUUID()}").createDirectory()
                libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
            }

        suspend fun seedMediaLink(state: LifecycleState) {
            val dir = seedDirectory()
            val path = fs.getPath(dir.filePath).resolve("file-${java.util.UUID.randomUUID()}.mkv").createFile()
            val link = path.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, dir.id)
            mediaLinkDao.insertLink(link).shouldBeTrue()
            mediaLinkDao.setLifecycleState(link.id, state).shouldBeTrue()
        }

        fun setJobState(
            id: JobId,
            state: JobState,
        ) {
            db
                .update(JOB)
                .set(JOB.STATE, state.name)
                .where(JOB.ID.eq(id.value.toInt()))
                .execute()
        }

        test("jobCountsByState returns counts grouped by (state, stage)")
            .config(timeout = Duration.parse("10s")) {
                val dao = SqliteJobDao(db)
                // Two PENDING DISCOVER, one RUNNING IDENTIFY, one DONE ANALYZE,
                // one FAILED ENRICH.
                val a = dao.enqueue(newRow(Stage.DISCOVER, "a"))
                val b = dao.enqueue(newRow(Stage.DISCOVER, "b"))
                val c = dao.enqueue(newRow(Stage.IDENTIFY, "c"))
                val d = dao.enqueue(newRow(Stage.ANALYZE, "d"))
                val e = dao.enqueue(newRow(Stage.ENRICH, "e"))
                // a + b stay PENDING.
                setJobState(c, JobState.RUNNING)
                setJobState(d, JobState.DONE)
                setJobState(e, JobState.FAILED)

                val queries = ActivityQueries(dao, SqliteJobQueue(dao), LibraryDao(db))
                val counts = queries.jobCountsByState()

                counts[JobState.PENDING to Stage.DISCOVER] shouldBe 2
                counts[JobState.RUNNING to Stage.IDENTIFY] shouldBe 1
                counts[JobState.DONE to Stage.ANALYZE] shouldBe 1
                counts[JobState.FAILED to Stage.ENRICH] shouldBe 1
            }

        test("lifecycleStateCounts returns histogram across media_link")
            .config(timeout = Duration.parse("10s")) {
                seedMediaLink(LifecycleState.NEW)
                seedMediaLink(LifecycleState.SCANNED)
                seedMediaLink(LifecycleState.SCANNED)
                seedMediaLink(LifecycleState.MATCHED)

                val dao = SqliteJobDao(db)
                val queries = ActivityQueries(dao, SqliteJobQueue(dao), LibraryDao(db))
                val counts = queries.lifecycleStateCounts()

                counts[LifecycleState.NEW] shouldBe 1
                counts[LifecycleState.SCANNED] shouldBe 2
                counts[LifecycleState.MATCHED] shouldBe 1
            }

        test("recentJobs returns newest-first up to limit")
            .config(timeout = Duration.parse("10s")) {
                val dao = SqliteJobDao(db)
                val ids = (1..7).map { i ->
                    dao.enqueue(newRow(Stage.DISCOVER, "t$i", nextAt = i * 1000L))
                }
                val queries = ActivityQueries(dao, SqliteJobQueue(dao), LibraryDao(db))
                val rows = queries.recentJobs(limit = 5)
                rows shouldHaveSize 5
                // Newest first: ids[6], ids[5], ids[4], ids[3], ids[2]
                rows.map { it.id } shouldContainExactly listOf(ids[6], ids[5], ids[4], ids[3], ids[2])
            }

        test("jobLog returns log entries ordered by at")
            .config(timeout = Duration.parse("10s")) {
                val dao = SqliteJobDao(db)
                val id = dao.enqueue(newRow(Stage.DISCOVER, "logtest"))
                // Insert 3 log entries out-of-order by `at` to verify sorting.
                // job_log.event has a CHECK constraint restricting values to:
                // CLAIMED, HEARTBEAT, SUCCEEDED, FAILED, CANCELLED, RETRY.
                db
                    .insertInto(JOB_LOG)
                    .columns(JOB_LOG.JOB_ID, JOB_LOG.AT, JOB_LOG.EVENT, JOB_LOG.DETAIL)
                    .values(id.value.toInt(), 300L, "SUCCEEDED", "third")
                    .execute()
                db
                    .insertInto(JOB_LOG)
                    .columns(JOB_LOG.JOB_ID, JOB_LOG.AT, JOB_LOG.EVENT, JOB_LOG.DETAIL)
                    .values(id.value.toInt(), 100L, "CLAIMED", "first")
                    .execute()
                db
                    .insertInto(JOB_LOG)
                    .columns(JOB_LOG.JOB_ID, JOB_LOG.AT, JOB_LOG.EVENT, JOB_LOG.DETAIL)
                    .values(id.value.toInt(), 200L, "HEARTBEAT", "second")
                    .execute()

                val queries = ActivityQueries(dao, SqliteJobQueue(dao), LibraryDao(db))
                val log = queries.jobLog(id)
                log.map { it.event } shouldContainExactly listOf("CLAIMED", "HEARTBEAT", "SUCCEEDED")
                log.map { it.at } shouldContainExactly listOf(100L, 200L, 300L)
            }

        test("snapshot aggregates counts and recent completions")
            .config(timeout = Duration.parse("10s")) {
                val dao = SqliteJobDao(db)
                // 1 PENDING, 2 RUNNING (different stages), 3 DONE.
                dao.enqueue(newRow(Stage.DISCOVER, "p1"))
                val r1 = dao.enqueue(newRow(Stage.IDENTIFY, "r1"))
                val r2 = dao.enqueue(newRow(Stage.ANALYZE, "r2"))
                val d1 = dao.enqueue(newRow(Stage.ENRICH, "d1", nextAt = 1L))
                val d2 = dao.enqueue(newRow(Stage.ENRICH, "d2", nextAt = 2L))
                val d3 = dao.enqueue(newRow(Stage.ENRICH, "d3", nextAt = 3L))
                setJobState(r1, JobState.RUNNING)
                setJobState(r2, JobState.RUNNING)
                setJobState(d1, JobState.DONE)
                setJobState(d2, JobState.DONE)
                setJobState(d3, JobState.DONE)

                seedMediaLink(LifecycleState.READY)
                seedMediaLink(LifecycleState.NEW)

                val queries = ActivityQueries(dao, SqliteJobQueue(dao), LibraryDao(db))
                val snapshot = queries.snapshot()

                snapshot.activeJobCount shouldBe 2
                snapshot.pendingJobCount shouldBe 1
                snapshot.recentlyCompletedJobs shouldHaveSize 3
                snapshot.recentlyCompletedJobs.all { it.state == JobState.DONE }.shouldBeTrue()
                snapshot.perStageActiveCounts.shouldContainExactly(
                    mapOf(Stage.IDENTIFY to 1, Stage.ANALYZE to 1),
                )
                snapshot.mediaLinkLifecycleCounts[LifecycleState.READY] shouldBe 1
                snapshot.mediaLinkLifecycleCounts[LifecycleState.NEW] shouldBe 1
            }

        test("runningJobs returns only RUNNING rows")
            .config(timeout = Duration.parse("10s")) {
                val dao = SqliteJobDao(db)
                val a = dao.enqueue(newRow(Stage.DISCOVER, "a"))
                val b = dao.enqueue(newRow(Stage.DISCOVER, "b"))
                dao.enqueue(newRow(Stage.DISCOVER, "c"))
                setJobState(a, JobState.RUNNING)
                setJobState(b, JobState.RUNNING)

                val queries = ActivityQueries(dao, SqliteJobQueue(dao), LibraryDao(db))
                val running = queries.runningJobs()
                running.map { it.id }.toSet() shouldBe setOf(a, b)
            }
    })
