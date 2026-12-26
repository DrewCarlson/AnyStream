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
package anystream.activity

import anystream.commands.JobId
import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobRow
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.TargetKind
import anystream.library.observability.ActivityQueries
import anystream.library.problems.ProblemGroupActions
import anystream.models.ProblemCode
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivityTask
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Every changed file is a change of its run. */
private val UPDATE_INTERVAL = 1.seconds
private val RETRY_INTERVAL = 30.seconds

/** Files that are copied one after the other are found by several scans. */
private val MAX_SCAN_PAUSE = 10.minutes

/** Tells about the scans of the libraries and the refreshes of metadata, and what became of them. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<ActivitySource>(),
)
@Inject
class RunSource(
    private val jobDao: JobDao,
    private val activityQueries: ActivityQueries,
    private val runQueries: RunQueries,
    private val problemGroupActions: ProblemGroupActions,
    private val history: ActivityHistory,
    scope: CoroutineScope,
) : ActivitySource {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val batches = RunBatches()
    private val lock = Mutex()

    /** Runs that ended since the last update. They can be deleted before it. */
    private val settled = ConcurrentHashMap<JobId, OperationSummaryRow>()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val current = MutableStateFlow(emptyList<ActivityTask>())

    override val tasks: StateFlow<List<ActivityTask>> = current.asStateFlow()

    internal var clock: Clock = Clock.System

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            jobDao.activityChanges.collect { change ->
                change.settledRuns.forEach { settled[it.rootJobId] = it }
                wakeups.trySend(Unit)
            }
        }
        scope.launch { run() }
    }

    private suspend fun run() {
        while (true) {
            val wait: Duration? = try {
                update()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Couldn't find out what the libraries are doing", e)
                RETRY_INTERVAL
            }
            delay(UPDATE_INTERVAL)
            // Without any work only a change is of interest.
            if (wait == null) wakeups.receive() else withTimeoutOrNull(wait - UPDATE_INTERVAL) { wakeups.receive() }
        }
    }

    /** Returns when to look again when nothing changes until then. */
    private suspend fun update(): Duration? =
        lock.withLock {
            val now = clock.now()
            val active = activityQueries.activeOperations()
            val activeIds = active.map { it.rootJobId }.toSet()
            // Read after the active ones, so that a run is always in one of them.
            val settledRuns = settled.toMap()
            val gone = (batches.openRuns - activeIds - settledRuns.keys).mapNotNull { jobDao.operationSummary(it) }
            // Others are working on something, which is the case for almost all of them.
            val idle = active.filter { it.runningCount == 0 || it.rootJobId in batches.findWaiting() }.map { it.rootJobId }
            val state = RunState(
                active = active,
                ended = settledRuns.values.filter { it.rootJobId !in activeIds } + gone,
                waits = runQueries.findWaits(idle),
                current = if (active.isEmpty()) emptyMap() else findCurrent(),
                later = runQueries.findLaterAttempt(now),
                dueTitles = if (batches.isRefreshingBySchedule) runQueries.countDueTitles(now) else 0,
            )
            current.value = batches.update(state, now)
            // Not before, so that they are still there when something couldn't be read. Those that ended after the active
            // ones were read are used the next time.
            settled -= settledRuns.keys - activeIds
            batches.takeFinished().forEach { save(it) }
            batches.checkAgainIn
        }

    private suspend fun findCurrent(): Map<JobId, List<String>> {
        val jobs = jobDao.runningJobs()
        val labels = jobDao.targetLabels(jobs)
        // The first job of a run for a whole library has only the name of the library, which is known already.
        return jobs
            .filter { it.targetKind != TargetKind.LIBRARY }
            .groupBy(JobRow::rootJobId) { labels[it.id] }
            .mapNotNull { (runId, names) -> runId?.let { it to names.filterNotNull() } }
            .toMap()
    }

    private suspend fun save(batch: FinishedBatch) {
        val entry = batch.entry
        try {
            val isWorthTelling = batch.isRequested ||
                entry.result == ActivityResult.FAILED ||
                (if (entry.kind == ActivityKind.SCAN) batch.hasChanges || hasNewFiles(batch) else entry.done > 0 || entry.failed > 0)
            if (!isWorthTelling) return
            if (batch.isRequested) {
                history.add(entry)
            } else {
                // Some titles are outdated almost every minute.
                history.addAutomatic(batch.taskId, entry, maxPause = if (entry.kind == ActivityKind.SCAN) MAX_SCAN_PAUSE else 1.days)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Couldn't add '{}' to the history", batch.taskId, e)
        }
    }

    /** Also when nothing is known about them yet. */
    private suspend fun hasNewFiles(batch: FinishedBatch): Boolean =
        batch.libraryId?.let { runQueries.hasNewFiles(it, since = batch.entry.startedAt) } == true

    override suspend fun cancel(taskId: String): CancelResult? {
        val runs = lock.withLock { batches.findCancellable(taskId) }.ifEmpty { return null }
        runs.forEach { activityQueries.cancelOperation(it) }
        return lock.withLock {
            batches.markCancelled(runs)
            current.update { shown -> shown.map { if (it.id == taskId) it.copy(canCancel = false) else it } }
            if (batches.hasOtherWork(taskId)) CancelResult.PART else CancelResult.ALL
        }
    }

    override suspend fun retry(taskId: String): Boolean {
        if (taskId != METADATA_TASK || current.value.none { it.id == taskId && it.canRetry }) return false
        val runs = lock.withLock { batches.findWaiting() }
        if (runs.isNotEmpty()) runQueries.startNow(runs, clock.now())
        problemGroupActions.retryAll(ProblemCode.WAITING_FOR_DETAILS, libraryId = null, rootId = null, userId = null)
        wakeups.trySend(Unit)
        return true
    }
}
