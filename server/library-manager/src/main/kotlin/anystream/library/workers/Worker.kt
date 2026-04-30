package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.library.jobs.ClaimedJob
import anystream.models.Stage

/**
 * Single-stage worker contract. Implementations are stateless except for the
 * collaborators they hold and are picked up by [WorkerLoop] which serialises
 * `claim → run → complete/fail` against [anystream.library.jobs.JobQueue].
 *
 * Plan §2.1: workers are single-purpose. They do not call other workers
 * directly; they either persist state and enqueue follow-up jobs, or return
 * a [WorkerOutcome.Failure].
 */
interface Worker {
    /** The pipeline stage this worker consumes from. */
    val stage: Stage

    /**
     * Stable identity used for `job.claimed_by`. Defaults to
     * `<stage>-<n>` and is set by the supervisor when constructing a pool of
     * loops.
     */
    val workerId: String

    /**
     * Execute the body of [job]. Implementations should treat this as the
     * unit of work for one queue row; long-running operations should
     * cooperatively check
     * [anystream.library.jobs.JobQueue.shouldCancel] at coarse boundaries.
     */
    suspend fun run(job: ClaimedJob): WorkerOutcome<Unit>
}
