package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.slf4j.LoggerFactory

/**
 * Coroutine driver that pulls jobs for a [Worker] off the [JobQueue],
 * dispatches `run`, and routes the resulting [WorkerOutcome] back to the
 * queue (`complete` / `fail` / `cancel`).
 *
 * The loop suspends for [idleBackoffMs] when no job is available so an idle
 * pool doesn't busy-spin.
 */
class WorkerLoop(
    private val worker: Worker,
    private val queue: JobQueue,
    private val idleBackoffMs: Long = 100L,
) {
    private val logger = LoggerFactory.getLogger("${this::class.java.name}-${worker.workerId}")

    /**
     * Run until cancelled. Suitable for `launch { loop.run() }`.
     */
    suspend fun run() {
        while (currentCoroutineContext().isActive) {
            val claimed: ClaimedJob? = try {
                queue.claimNext(worker.stage, worker.workerId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logger.error("Failed to claim job for stage {}", worker.stage, t)
                null
            }

            if (claimed == null) {
                delay(idleBackoffMs)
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
        val outcome: WorkerOutcome<Unit> = try {
            worker.run(claimed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            logger.error("Worker ${worker.workerId} threw running ${claimed.row.id}", t)
            WorkerOutcome.Failure.IoFailure(cause = t, message = t.message)
        }
        val durationMs = (System.nanoTime() - started) / 1_000_000
        // Plan §2.11: one structured INFO line per stage transition. The
        // exception path above does NOT swallow the throwable; it is logged
        // at error level and the IoFailure that wraps it is handed to the
        // queue below, just like any other Failure outcome.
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

        try {
            when (outcome) {
                is WorkerOutcome.Success -> queue.complete(claimed.row.id)
                is WorkerOutcome.Failure.Cancelled -> queue.cancel(claimed.row.id)
                is WorkerOutcome.Failure -> queue.fail(claimed.row.id, outcome.describe())
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            logger.error("Failed to record outcome for ${claimed.row.id}", t)
        }
    }
}

internal fun WorkerOutcome.Failure.describe(): String =
    when (this) {
        WorkerOutcome.Failure.NoLibraryForTarget -> "NoLibraryForTarget"
        WorkerOutcome.Failure.NoProcessorForMediaKind -> "NoProcessorForMediaKind"
        WorkerOutcome.Failure.UnsupportedMediaKind -> "UnsupportedMediaKind"
        is WorkerOutcome.Failure.ProviderFailure -> "ProviderFailure(provider=$providerId, cause=${cause?.message})"
        is WorkerOutcome.Failure.ParserFailure -> "ParserFailure($reason)"
        is WorkerOutcome.Failure.IoFailure -> "IoFailure(${message ?: cause?.message})"
        is WorkerOutcome.Failure.DatabaseFailure -> "DatabaseFailure(${message ?: cause?.message})"
        is WorkerOutcome.Failure.Cancelled -> "Cancelled(byJobId=$byJobId)"
    }
