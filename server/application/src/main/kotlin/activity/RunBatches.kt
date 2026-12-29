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
import anystream.library.jobs.OperationKind
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.ScanState
import anystream.models.LibraryId
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal const val METADATA_TASK = "metadata"
internal const val SCAN_TASK_PREFIX = "scan:"

/** Work that continues within this time belongs to the same entry in the history. */
internal val BATCH_ENDS_AFTER = 5.seconds

/** The next titles are refreshed every minute, unless something is wrong with them. */
private val MAX_SCHEDULE_PAUSE = 3.minutes

/** A run that has ended before was already counted, or belongs to the time before the server was started. */
private val COUNTED_FOR = 1.minutes
private const val MAX_REMEMBERED_RUNS = 10_000

internal fun scanTaskId(libraryId: LibraryId): String = SCAN_TASK_PREFIX + libraryId.value

/** What is known about the runs of the libraries at one moment. */
internal data class RunState(
    val active: List<OperationSummaryRow> = emptyList(),
    /** Those that ended since the last time, unless they are already forgotten. */
    val ended: List<OperationSummaryRow> = emptyList(),
    /** When the active runs go on that only wait for the metadata provider. */
    val waits: Map<JobId, Instant> = emptyMap(),
    /** The names of files, folders and titles that are processed right now. */
    val current: Map<JobId, List<String>> = emptyMap(),
    val currentItems: Map<JobId, List<ActivityItem>> = emptyMap(),
    /** Files without an active run that are tried again later. */
    val later: LaterAttempt? = null,
    /** How many titles are refreshed in the next minutes. */
    val dueTitles: Int = 0,
)

internal data class LaterAttempt(
    val at: Instant,
    val since: Instant,
)

internal class FinishedBatch(
    val taskId: String,
    val entry: ActivityHistoryEntry,
    val isRequested: Boolean,
    /** Null when it isn't about a single library. */
    val libraryId: LibraryId? = null,
) {
    val hasChanges: Boolean get() = entry.added > 0 || entry.updated > 0 || entry.removed > 0
}

/**
 * Combines the runs of the libraries: scans of all folders of a library are one task, and so are all refreshes of
 * metadata. What was done in a row is counted together, until nothing is left.
 */
internal class RunBatches {
    private val batches = LinkedHashMap<String, Batch>()

    /** Runs that are only shown as waiting for the provider. */
    private var waiting = emptySet<JobId>()

    /** Active runs that were cancelled, but whose last jobs are still running. */
    private val cancelled = mutableSetOf<JobId>()
    private var dueTitles = 0
    private val counted = LinkedHashSet<JobId>()
    private val finished = mutableListOf<FinishedBatch>()

    /** When to call [update] again although no run has changed. */
    var checkAgainIn: Duration? = null
        private set

    /** The titles that will be refreshed only matter then. */
    val isRefreshingBySchedule: Boolean get() = batches[METADATA_TASK]?.isScheduled == true

    /** Runs whose result has to be known. */
    val openRuns: Set<JobId> get() = batches.values.flatMap { it.open.keys }.toSet()

    fun takeFinished(): List<FinishedBatch> = finished.toList().also { finished.clear() }

    /** The active runs that a user can cancel with this task. */
    fun findCancellable(taskId: String): List<JobId> {
        val open = batches[taskId]?.open?.values.orEmpty()
        val isCancellable = open.filter { taskId != METADATA_TASK || it.cause != RunCause.SCHEDULE }.map { it.rootJobId }
        return (if (taskId == METADATA_TASK) (isCancellable + waiting).distinct() else isCancellable) - cancelled
    }

    fun markCancelled(runs: Collection<JobId>) {
        cancelled += runs
    }

    /** Whether the task goes on although some of its runs were cancelled. */
    fun hasOtherWork(taskId: String): Boolean {
        val batch = batches[taskId] ?: return false
        return batch.open.keys.any { it !in cancelled } || (batch.isScheduled && dueTitles > 0)
    }

    fun findWaiting(): Set<JobId> = waiting

    fun update(
        state: RunState,
        now: Instant,
    ): List<ActivityTask> {
        waiting = state.waits.filter { (id, at) -> id in waiting || at - now >= HIDDEN_WAIT }.keys
        dueTitles = state.dueTitles
        val active = state.active.associateBy { it.rootJobId }
        cancelled.retainAll(active.keys)
        val ended = state.ended.associateBy { it.rootJobId }
        for (run in state.active) {
            if (!run.isFetchingArtwork) batchOf(run).add(run)
        }
        for (batch in batches.values.toList()) {
            for ((id, last) in batch.open.toList()) {
                val run = active[id]
                if (run == null || run.isFetchingArtwork) end(ended[id] ?: run ?: last, isKnown = id in ended || run != null)
            }
        }
        for (run in state.ended + state.active.filter { it.isFetchingArtwork }) {
            val endedAt = (run.completedAt ?: run.startedAt).toInstant()
            if (run.rootJobId !in counted && now - endedAt < COUNTED_FOR) end(run, isKnown = true)
        }
        val tasks = batches.values.filter { it.kind == ActivityKind.SCAN }.mapNotNull { findScan(it, state) } +
            listOfNotNull(findMetadata(state, now))
        closeBatches(state, now)
        checkAgainIn = when {
            batches.values.any { it.isEnding(now) } -> BATCH_ENDS_AFTER
            tasks.isNotEmpty() || batches.isNotEmpty() -> 30.seconds
            else -> null
        }
        return tasks
    }

    private fun batchOf(run: OperationSummaryRow): Batch {
        val isScan = run.isScan
        val id = run.taskId
        return batches.getOrPut(id) {
            Batch(
                id = id,
                kind = if (isScan) ActivityKind.SCAN else ActivityKind.METADATA,
                libraryId = run.libraryId.takeIf { isScan },
                startedAt = run.startedAt.toInstant(),
            )
        }
    }

    private fun end(
        run: OperationSummaryRow,
        isKnown: Boolean,
    ) {
        batchOf(run).end(run, isKnown)
        counted += run.rootJobId
        if (counted.size > MAX_REMEMBERED_RUNS) counted -= counted.first()
    }

    private fun findScan(
        batch: Batch,
        state: RunState,
    ): ActivityTask? {
        val working = batch.open.values
            .filter { it.rootJobId !in waiting }
            .ifEmpty { return null }
        val processed = batch.processed + batch.open.values.sumOf { it.filesProcessed }
        val found = batch.processed + batch.open.values.sumOf { it.filesTotal }
        // Another folder that is added later only makes it longer.
        if (found > 0 && batch.open.values.all { it.discoveryComplete }) batch.isTotalKnown = true
        return ActivityTask(
            id = batch.id,
            kind = ActivityKind.SCAN,
            state = ActivityState.RUNNING,
            libraryId = batch.libraryId,
            libraryName = batch.libraryName,
            done = if (batch.isTotalKnown) processed else found,
            total = found.takeIf { batch.isTotalKnown },
            current = working.flatMap { state.current[it.rootJobId].orEmpty() }.distinct(),
            currentItems = working.flatMap { state.currentItems[it.rootJobId].orEmpty() }.distinct(),
            canCancel = findCancellable(batch.id).isNotEmpty(),
            isRequested = working.any { it.cause == RunCause.USER },
            startedAt = batch.startedAt,
        )
    }

    private fun findMetadata(
        state: RunState,
        now: Instant,
    ): ActivityTask? {
        val batch = batches[METADATA_TASK]
        val working = batch
            ?.open
            ?.values
            .orEmpty()
            .filter { it.rootJobId !in waiting }
        val artwork = state.active.filter { it.isFetchingArtwork && it.rootJobId !in waiting }
        val continues = batch?.continuesBySchedule(state, now) == true
        val waits = waiting.mapNotNull { id -> state.active.find { it.rootJobId == id } }
        val isWaiting = working.isEmpty() && artwork.isEmpty() && !continues
        if (isWaiting && waits.isEmpty() && state.later == null) return null
        val due = if (batch?.isScheduled == true) state.dueTitles else 0
        val total = batch?.run { processed + open.values.sumOf { it.titles } + due }?.takeIf { it > 0 }
        val startedAt = listOfNotNull(
            batch?.startedAt,
            (waits + artwork).minOfOrNull { it.startedAt }?.toInstant(),
            state.later?.since,
        ).min()
        val waitingUntil = (waits.mapNotNull { state.waits[it.rootJobId] } + listOfNotNull(state.later?.at)).minOrNull()
        return ActivityTask(
            id = METADATA_TASK,
            kind = ActivityKind.METADATA,
            state = if (isWaiting) ActivityState.WAITING else ActivityState.RUNNING,
            done = batch?.takeIf { total != null }?.run { processed + open.values.sumOf { it.finishedTitles } } ?: 0,
            total = total,
            current = (working + artwork).flatMap { state.current[it.rootJobId].orEmpty() }.distinct(),
            currentItems = (working + artwork).flatMap { state.currentItems[it.rootJobId].orEmpty() }.distinct(),
            waiting = ActivityWaitingReason.PROVIDER.takeIf { isWaiting },
            waitingUntil = waitingUntil.takeIf { isWaiting },
            canCancel = findCancellable(METADATA_TASK).isNotEmpty(),
            canRetry = isWaiting,
            isRequested = (working + waits).any { it.cause == RunCause.USER },
            shownProgress = if (total == null && !isWaiting) artwork.pictureProgress() else null,
            startedAt = startedAt,
        )
    }

    private fun Batch.continuesBySchedule(
        state: RunState,
        now: Instant,
    ): Boolean = isScheduled && open.isEmpty() && state.dueTitles > 0 && now - (idleSince ?: now) < MAX_SCHEDULE_PAUSE

    private fun closeBatches(
        state: RunState,
        now: Instant,
    ) {
        for (batch in batches.values.toList()) {
            if (batch.open.isNotEmpty()) continue
            if (batch.idleSince == null) batch.idleSince = now
            val continues = now - batch.startedAt < MAX_BATCH_TIME && batch.continuesBySchedule(state, now)
            if (batch.isEnding(now) || continues) continue
            batches -= batch.id
            finished += FinishedBatch(batch.id, batch.toEntry(), batch.isRequested, batch.libraryId)
        }
    }

    private fun Batch.isEnding(now: Instant): Boolean = idleSince?.let { now - it < BATCH_ENDS_AFTER } == true
}

private class Batch(
    val id: String,
    val kind: ActivityKind,
    val libraryId: LibraryId?,
    var startedAt: Instant,
) {
    val open = LinkedHashMap<JobId, OperationSummaryRow>()
    var libraryName: String? = null
        private set
    var idleSince: Instant? = null
    var isTotalKnown = false
    var isRequested = false
        private set
    var isScheduled = false
        private set

    /** The files or titles of runs that have ended. */
    var processed = 0
        private set
    private var done = 0
    private var added = 0
    private var updated = 0
    private var removed = 0
    private var failed = 0
    private var results = mutableSetOf<ActivityResult>()
    private var finishedAt = startedAt

    fun add(run: OperationSummaryRow) {
        open[run.rootJobId] = run
        idleSince = null
        startedAt = minOf(startedAt, run.startedAt.toInstant())
        run.libraryName?.let { libraryName = it }
        if (run.cause == RunCause.USER) isRequested = true
        if (run.cause == RunCause.SCHEDULE) isScheduled = true
    }

    /** @param isKnown whether the result of the [run] is known, or only how it was before it ended. */
    fun end(
        run: OperationSummaryRow,
        isKnown: Boolean,
    ) {
        add(run)
        open -= run.rootJobId
        val result = when (run.state) {
            ScanState.Failed -> ActivityResult.FAILED
            ScanState.Cancelled -> ActivityResult.CANCELLED
            ScanState.Running, ScanState.Completed, ScanState.Partial -> ActivityResult.DONE
        }
        results += result
        finishedAt = maxOf(finishedAt, (run.completedAt ?: run.startedAt).toInstant())
        if (kind == ActivityKind.SCAN) {
            processed += run.filesProcessed
            done += run.filesProcessed
            added += run.itemsAdded
            updated += run.itemsUpdated
            removed += run.itemsRemoved
        } else {
            processed += run.titles
            when {
                result == ActivityResult.FAILED -> failed += run.titles

                // The provider still loads the others.
                result == ActivityResult.DONE && (run.doneCount > 0 || !isKnown) -> done += run.titles
            }
        }
    }

    fun toEntry() =
        ActivityHistoryEntry(
            id = 0,
            kind = kind,
            libraryName = libraryName.takeIf { kind == ActivityKind.SCAN },
            result = when {
                ActivityResult.CANCELLED in results -> ActivityResult.CANCELLED
                results == setOf(ActivityResult.FAILED) -> ActivityResult.FAILED
                else -> ActivityResult.DONE
            },
            done = done,
            added = added,
            updated = updated,
            removed = removed,
            failed = failed,
            startedAt = startedAt,
            finishedAt = finishedAt,
        )
}

internal val OperationSummaryRow.isScan: Boolean
    get() = kind != OperationKind.REFRESH_METADATA && kind != OperationKind.REFETCH_IMAGES

internal val OperationSummaryRow.taskId: String get() = if (isScan) scanTaskId(libraryId) else METADATA_TASK

/** Its files are complete already. */
private val OperationSummaryRow.isFetchingArtwork: Boolean
    get() = completedAt != null && backgroundTasks > 0

/** How many of the pictures are loaded, null when there are none. */
private fun List<OperationSummaryRow>.pictureProgress(): Float? {
    val pictures = mapNotNull { it.perStageProgress[Stage.FETCH_IMAGE] }
    val total = pictures.sumOf { it.total }
    return if (total > 0) (pictures.sumOf { it.done }.toFloat() / total).coerceIn(0f, 1f) else null
}

private val OperationSummaryRow.titles: Int
    get() = maxOf(1, perStageProgress[Stage.REFRESH_METADATA]?.total ?: 0)

private val OperationSummaryRow.finishedTitles: Int
    get() = perStageProgress[Stage.REFRESH_METADATA]?.done ?: 0
