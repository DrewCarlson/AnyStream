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
import anystream.commands.isRetriable
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobProblem
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobResult
import anystream.models.ProblemCode
import anystream.models.Stage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

/**
 * Coroutine driver that pulls jobs for a [Worker] off the [JobQueue],
 * dispatches `run`, and routes the resulting [WorkerOutcome] back to the
 * queue (`complete` / `fail` / `cancel`).
 *
 * When no job is available the loop waits for [JobQueue.queueVersion] to
 * change, or [idleBackoffMs] at most so retries scheduled for later are picked up.
 *
 * @param recordRetryMs how long to wait before an outcome that couldn't be saved is saved again.
 */
class WorkerLoop(
    private val worker: Worker,
    private val queue: JobQueue,
    private val idleBackoffMs: Long = 1_000L,
    private val scanInflightCap: Int = Int.MAX_VALUE,
    private val recordRetryMs: Long = 5_000L,
) {
    private val logger = LoggerFactory.getLogger("${this::class.java.name}-${worker.workerId}")

    /**
     * Run until cancelled. Suitable for `launch { loop.run() }`.
     */
    suspend fun run() {
        while (currentCoroutineContext().isActive) {
            val seen = queue.queueVersion.value
            val claimed: ClaimedJob? = try {
                queue.claimNext(worker.stage, worker.workerId, scanInflightCap)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logger.error("Failed to claim job for stage {}", worker.stage, t)
                null
            }

            if (claimed == null) {
                withTimeoutOrNull(idleBackoffMs) { queue.queueVersion.first { it != seen } }
                continue
            }

            executeOne(claimed)
        }
    }

    /**
     * Execute a single already-claimed job. Visible-for-testing entry point;
     * tests can submit a job, claim it inline, and pump it through here
     * without needing the polling loop.
     */
    suspend fun executeOne(claimed: ClaimedJob) {
        val started = System.nanoTime()
        val outcome: WorkerOutcome<JobResult> = try {
            worker.run(claimed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            logger.error("Worker ${worker.workerId} threw running ${claimed.row.id}", t)
            WorkerOutcome.Failure.IoFailure(cause = t, message = t.message)
        }
        val durationMs = (System.nanoTime() - started) / 1_000_000
        val outcomeLabel = when (outcome) {
            is WorkerOutcome.Success -> "SUCCESS"
            is WorkerOutcome.Failure -> outcome.describe()
        }
        logger.info(
            "stage={} jobId={} target={}/{} durationMs={} outcome={}",
            worker.stage,
            claimed.row.id.value,
            claimed.row.targetKind,
            claimed.row.targetId,
            durationMs,
            outcomeLabel,
        )

        record(claimed, outcome)
    }

    /** Nobody else ends a claimed job before the next start, so this goes on until the database works again. */
    private suspend fun record(
        claimed: ClaimedJob,
        outcome: WorkerOutcome<JobResult>,
    ) {
        var recorded = outcome
        var attempts = 0
        while (true) {
            try {
                save(claimed, recorded)
                return
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logger.error("Failed to record outcome for ${claimed.row.id}, trying again", t)
                // Then it may be the result that can't be saved, and the job has to run again.
                if (++attempts == MAX_RECORD_ATTEMPTS) recorded = WorkerOutcome.Failure.DatabaseFailure(cause = t)
            }
            delay(recordRetryMs)
        }
    }

    private suspend fun save(
        claimed: ClaimedJob,
        outcome: WorkerOutcome<JobResult>,
    ) {
        when (outcome) {
            is WorkerOutcome.Success -> {
                queue.complete(claimed.row.id, outcome.value)
            }

            is WorkerOutcome.Failure.Cancelled -> {
                queue.markShouldCancel(claimed.row.id)
                queue.complete(claimed.row.id)
            }

            is WorkerOutcome.Failure -> {
                queue.fail(
                    claimed.row.id,
                    outcome.describe(),
                    terminal = !outcome.isRetriable,
                    problem = outcome.toProblem(claimed.row.stage),
                )
            }
        }
    }

    private companion object {
        /** About a minute, so that a short problem doesn't cost the result. */
        const val MAX_RECORD_ATTEMPTS = 12
    }
}

internal fun WorkerOutcome.Failure.describe(): String =
    when (this) {
        WorkerOutcome.Failure.NoLibraryForTarget -> "NoLibraryForTarget"
        WorkerOutcome.Failure.NoProcessorForMediaKind -> "NoProcessorForMediaKind"
        WorkerOutcome.Failure.UnsupportedMediaKind -> "UnsupportedMediaKind"
        is WorkerOutcome.Failure.ProviderFailure -> "ProviderFailure(provider=$providerId, cause=${cause?.message})"
        is WorkerOutcome.Failure.NotReady -> "NotReady(provider=$providerId, $message)"
        is WorkerOutcome.Failure.ParserFailure -> "ParserFailure($reason)"
        is WorkerOutcome.Failure.IoFailure -> "IoFailure(${message ?: cause?.message})"
        is WorkerOutcome.Failure.DatabaseFailure -> "DatabaseFailure(${message ?: cause?.message})"
        is WorkerOutcome.Failure.Cancelled -> "Cancelled(byJobId=$byJobId)"
        is WorkerOutcome.Failure.Problem -> message ?: code.name
    }

internal fun WorkerOutcome.Failure.toProblem(stage: Stage): JobProblem =
    when (this) {
        is WorkerOutcome.Failure.Problem -> {
            JobProblem(code, message)
        }

        else -> {
            if (stage == Stage.FETCH_IMAGE) JobProblem(ProblemCode.IMAGE_FAILED, describe()) else toStageProblem(stage)
        }
    }

private fun WorkerOutcome.Failure.toStageProblem(stage: Stage): JobProblem =
    when (this) {
        WorkerOutcome.Failure.UnsupportedMediaKind,
        WorkerOutcome.Failure.NoProcessorForMediaKind,
        -> {
            JobProblem(ProblemCode.UNSUPPORTED, describe())
        }

        is WorkerOutcome.Failure.ProviderFailure -> {
            JobProblem(ProblemCode.PROVIDER_UNAVAILABLE, cause?.message ?: "Couldn't reach the metadata provider $providerId")
        }

        is WorkerOutcome.Failure.NotReady -> {
            JobProblem(ProblemCode.WAITING_FOR_DETAILS, message, retryAt = retryAt)
        }

        is WorkerOutcome.Failure.IoFailure -> {
            when (stage) {
                Stage.DISCOVER -> JobProblem(ProblemCode.PATH_UNAVAILABLE, message)
                Stage.ANALYZE -> JobProblem(ProblemCode.FILE_UNREADABLE, message)
                else -> JobProblem(ProblemCode.INTERNAL, message)
            }
        }

        is WorkerOutcome.Failure.ParserFailure -> {
            when (stage) {
                Stage.ANALYZE -> JobProblem(ProblemCode.PROBE_FAILED, reason)
                else -> JobProblem(ProblemCode.INTERNAL, reason)
            }
        }

        else -> {
            JobProblem(ProblemCode.INTERNAL, describe())
        }
    }
