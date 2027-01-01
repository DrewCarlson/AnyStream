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

import anystream.commands.JobId
import anystream.commands.WorkerOutcome
import anystream.db.bindTestDatabase
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobResult
import anystream.library.jobs.JobState
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.testNewJobRow
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.jooq.DSLContext
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

private class SucceedingWorker : Worker {
    override val stage = Stage.DISCOVER
    override val workerId = "discover-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<JobResult> = WorkerOutcome.Success(JobResult.None)
}

/** Can't store the first [failures] results. */
private class FailingQueue(
    private val queue: JobQueue,
    private var failures: Int,
) : JobQueue by queue {
    override suspend fun complete(
        jobId: JobId,
        result: JobResult,
    ) {
        if (failures-- > 0) throw IOException("disk full")
        queue.complete(jobId, result)
    }
}

class WorkerLoopTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()

        test("an idle loop picks up new work without waiting for the idle timeout")
            .config(timeout = 10.seconds) {
                val dao = SqliteJobDao(db)
                val queue = SqliteJobQueue(dao)
                val ran = CompletableDeferred<JobId>()
                val worker = object : Worker {
                    override val stage = Stage.DISCOVER
                    override val workerId = "discover-1"

                    override suspend fun run(job: ClaimedJob): WorkerOutcome<JobResult> {
                        ran.complete(job.row.id)
                        return WorkerOutcome.Success(JobResult())
                    }
                }
                val loop = launch(Dispatchers.IO) { WorkerLoop(worker, queue, idleBackoffMs = 60_000).run() }
                delay(300)
                val id = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.LIBRARY, "lib", "/lib", nextAttemptAt = 0))
                withTimeout(2.seconds) { ran.await() } shouldBe id
                loop.cancel()
            }

        test("an outcome is recorded once the database works again")
            .config(timeout = 10.seconds) {
                val dao = SqliteJobDao(db)
                val queue = SqliteJobQueue(dao)
                dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.LIBRARY, "lib", "/lib", nextAttemptAt = 0))
                val claimed = queue.claimNext(Stage.DISCOVER, "test").shouldNotBeNull()
                dao.activeOperations().size shouldBe 1

                WorkerLoop(SucceedingWorker(), FailingQueue(queue, failures = 2), recordRetryMs = 1).executeOne(claimed)

                dao.runningJobs().shouldBeEmpty()
                dao.activeOperations().shouldBeEmpty()
            }

        test("a job whose result can't be saved runs again")
            .config(timeout = 10.seconds) {
                val dao = SqliteJobDao(db)
                val queue = SqliteJobQueue(dao)
                val id = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.LIBRARY, "lib", "/lib", nextAttemptAt = 0))
                val claimed = queue.claimNext(Stage.DISCOVER, "test").shouldNotBeNull()

                WorkerLoop(SucceedingWorker(), FailingQueue(queue, failures = Int.MAX_VALUE), recordRetryMs = 1).executeOne(claimed)

                val job = dao.get(id).shouldNotBeNull()
                job.state shouldBe JobState.PENDING
                job.attemptCount shouldBe 1
                job.lastError.shouldNotBeNull()
            }
    })
