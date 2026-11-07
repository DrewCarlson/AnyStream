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

import anystream.commands.WorkerOutcome
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobResult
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
    suspend fun run(job: ClaimedJob): WorkerOutcome<JobResult>
}
