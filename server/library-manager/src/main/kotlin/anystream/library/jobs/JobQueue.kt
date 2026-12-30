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
import anystream.di.ServerScope
import anystream.models.LifecycleState
import anystream.models.Stage
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Runtime façade over [JobDao] used by workers and the command coordinator.
 * Wraps every mutation with a [JobQueueEvent] emission so the UI can
 * subscribe for live progress.
 *
 * Plan §2.4. Single-writer is fine for v1 since SQLite serializes anyway;
 * no extra mutex needed beyond what jOOQ + JDBC provide.
 */
interface JobQueue {
    /** Live event stream for observability. */
    val events: SharedFlow<JobQueueEvent>

    /** See [JobDao.queueVersion]. */
    val queueVersion: StateFlow<Long>

    suspend fun recordScanFiles(
        rootJobId: JobId,
        before: List<anystream.models.MediaLinkId>,
        current: List<anystream.models.MediaLinkId>,
    ) {}

    /** @param fileState is stored for the file of the job in the same step, so that none has it without a job. */
    suspend fun submit(
        row: NewJobRow,
        fileState: LifecycleState? = null,
    ): JobId

    /** Null when the job is unknown, or its run is finished. */
    suspend fun get(jobId: JobId): JobRow? = null

    /**
     * Pull the next eligible job for [stage], caps included.
     *
     * @param scanInflightCap See [JobDao.claim]. Default [Int.MAX_VALUE]
     *   disables the per-scan cap; the [WorkerSupervisor] supplies the
     *   user-configured value.
     */
    suspend fun claimNext(
        stage: Stage,
        workerId: String,
        scanInflightCap: Int = Int.MAX_VALUE,
    ): ClaimedJob?

    suspend fun complete(
        jobId: JobId,
        result: JobResult = JobResult.None,
    )

    /**
     * Record a failure for [jobId]. [terminal] = false follows the retry
     * schedule; [terminal] = true marks the row FAILED on the first hit
     * (deterministic failures that can't succeed on a re-attempt).
     */
    suspend fun fail(
        jobId: JobId,
        error: String,
        terminal: Boolean = false,
        problem: JobProblem? = null,
    )

    suspend fun cancel(jobId: JobId)

    suspend fun shouldCancel(jobId: JobId): Boolean

    suspend fun markShouldCancel(jobId: JobId)
}

/**
 * Observability event emitted by [JobQueue] mutations. Every variant carries
 * the [JobId] so subscribers can correlate without an extra query.
 */
sealed interface JobQueueEvent {
    val jobId: JobId
    val job: JobRow?

    data class Enqueued(
        override val jobId: JobId,
        val stage: Stage,
        override val job: JobRow? = null,
    ) : JobQueueEvent

    data class Claimed(
        override val jobId: JobId,
        val workerId: String,
        override val job: JobRow? = null,
    ) : JobQueueEvent

    data class Completed(
        override val jobId: JobId,
        override val job: JobRow? = null,
    ) : JobQueueEvent

    data class Failed(
        override val jobId: JobId,
        val error: String,
        override val job: JobRow? = null,
    ) : JobQueueEvent

    data class Cancelled(
        override val jobId: JobId,
        override val job: JobRow? = null,
    ) : JobQueueEvent
}

@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<JobQueue>(),
)
@Inject
class SqliteJobQueue(
    private val dao: JobDao,
) : JobQueue {
    private val _events = MutableSharedFlow<JobQueueEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val events: SharedFlow<JobQueueEvent> = _events.asSharedFlow()

    override val queueVersion: StateFlow<Long> get() = dao.queueVersion

    override suspend fun recordScanFiles(
        rootJobId: JobId,
        before: List<anystream.models.MediaLinkId>,
        current: List<anystream.models.MediaLinkId>,
    ) = dao.recordScanFiles(rootJobId, before, current)

    override suspend fun submit(
        row: NewJobRow,
        fileState: LifecycleState?,
    ): JobId {
        val id = dao.enqueue(row, fileState)
        _events.emit(JobQueueEvent.Enqueued(id, row.stage, dao.get(id)))
        return id
    }

    override suspend fun get(jobId: JobId): JobRow? = dao.get(jobId)

    override suspend fun claimNext(
        stage: Stage,
        workerId: String,
        scanInflightCap: Int,
    ): ClaimedJob? {
        val claimed = dao.claim(stage, workerId, System.currentTimeMillis(), scanInflightCap) ?: return null
        _events.emit(JobQueueEvent.Claimed(claimed.row.id, workerId, claimed.row))
        return claimed
    }

    override suspend fun complete(
        jobId: JobId,
        result: JobResult,
    ) {
        val row = dao.get(jobId)
        dao.complete(jobId, System.currentTimeMillis(), result)
        _events.emit(JobQueueEvent.Completed(jobId, row))
    }

    override suspend fun fail(
        jobId: JobId,
        error: String,
        terminal: Boolean,
        problem: JobProblem?,
    ) {
        val row = dao.get(jobId)
        dao.fail(jobId, error, System.currentTimeMillis(), terminal = terminal, problem = problem)
        _events.emit(JobQueueEvent.Failed(jobId, error, row))
    }

    override suspend fun cancel(jobId: JobId) {
        val row = dao.get(jobId)
        dao.cancel(jobId, System.currentTimeMillis())
        _events.emit(JobQueueEvent.Cancelled(jobId, row))
    }

    override suspend fun shouldCancel(jobId: JobId): Boolean = dao.shouldCancel(jobId)

    override suspend fun markShouldCancel(jobId: JobId) {
        dao.markShouldCancel(jobId, System.currentTimeMillis())
    }
}
