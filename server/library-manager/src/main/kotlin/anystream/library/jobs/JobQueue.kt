package anystream.library.jobs

import anystream.commands.JobId
import anystream.di.ServerScope
import anystream.models.Stage
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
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

    suspend fun submit(row: NewJobRow): JobId

    suspend fun claimNext(
        stage: Stage,
        workerId: String,
    ): ClaimedJob?

    suspend fun complete(jobId: JobId)

    suspend fun fail(
        jobId: JobId,
        error: String,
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

    data class Enqueued(
        override val jobId: JobId,
        val stage: Stage,
    ) : JobQueueEvent

    data class Claimed(
        override val jobId: JobId,
        val workerId: String,
    ) : JobQueueEvent

    data class Completed(
        override val jobId: JobId,
    ) : JobQueueEvent

    data class Failed(
        override val jobId: JobId,
        val error: String,
    ) : JobQueueEvent

    data class Cancelled(
        override val jobId: JobId,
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

    override suspend fun submit(row: NewJobRow): JobId {
        val id = dao.enqueue(row)
        _events.tryEmit(JobQueueEvent.Enqueued(id, row.stage))
        return id
    }

    override suspend fun claimNext(
        stage: Stage,
        workerId: String,
    ): ClaimedJob? {
        val claimed = dao.claim(stage, workerId, System.currentTimeMillis()) ?: return null
        _events.tryEmit(JobQueueEvent.Claimed(claimed.row.id, workerId))
        return claimed
    }

    override suspend fun complete(jobId: JobId) {
        dao.complete(jobId, System.currentTimeMillis())
        _events.tryEmit(JobQueueEvent.Completed(jobId))
    }

    override suspend fun fail(
        jobId: JobId,
        error: String,
    ) {
        dao.fail(jobId, error, System.currentTimeMillis())
        _events.tryEmit(JobQueueEvent.Failed(jobId, error))
    }

    override suspend fun cancel(jobId: JobId) {
        dao.cancel(jobId, System.currentTimeMillis())
        _events.tryEmit(JobQueueEvent.Cancelled(jobId))
    }

    override suspend fun shouldCancel(jobId: JobId): Boolean = dao.shouldCancel(jobId)

    override suspend fun markShouldCancel(jobId: JobId) {
        dao.markShouldCancel(jobId, System.currentTimeMillis())
    }
}
