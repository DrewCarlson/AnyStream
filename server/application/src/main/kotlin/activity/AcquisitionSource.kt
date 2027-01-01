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

import anystream.acquisition.AcquisitionChange
import anystream.acquisition.AcquisitionStates
import anystream.acquisition.importing.CopyActivity
import anystream.acquisition.tracking.isOnlyKept
import anystream.db.AcquisitionDao
import anystream.db.WorkTarget
import anystream.db.WorkTargetDao
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ContentAccess
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import anystream.models.api.ClientDownloadState
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val DOWNLOAD_TASK = "downloads"
private const val IMPORT_TASK = "imports"
private const val MAX_CURRENT = 4

/** How often the progress is read. */
private val PROGRESS_INTERVAL = 5.seconds
private val MIN_INTERVAL = 500.milliseconds

/** Downloads that end within this time become one entry of the history. */
private val MAX_PAUSE = 1.hours

private val LOADING = setOf(AcquisitionState.SENDING, AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING)

/** What a download or an import is in once it has succeeded. */
private val SUCCEEDED = setOf(AcquisitionState.IMPORTING, AcquisitionState.SEEDING, AcquisitionState.FINISHED)

/** Tells about downloads that are loading or imported. Those that only seed or need attention aren't work of the server. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<ActivitySource>(),
)
@Inject
class AcquisitionSource(
    private val states: AcquisitionStates,
    private val dao: AcquisitionDao,
    private val history: ActivityHistory,
    private val copies: CopyActivity,
    private val targets: WorkTargetDao,
    private val clock: Clock,
    scope: CoroutineScope,
) : ActivitySource {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val changeCount = MutableStateFlow(0L)

    @Volatile
    private var stoppedTasks = emptySet<String>()

    override val tasks: Flow<List<ActivityTask>> = flow {
        var present = Work()
        while (true) {
            val seen = changeCount.value
            val found = findWorkOrNull(present)
            present = found ?: present
            stoppedTasks = present.stopped
            emit(present.tasks)
            if (found != null && present.tasks.isEmpty()) {
                changeCount.first { it != seen }
            } else {
                withTimeoutOrNull(PROGRESS_INTERVAL) { changeCount.first { it != seen } }
            }
            delay(MIN_INTERVAL)
        }
    }

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            states.changes.collect { change ->
                changeCount.update { it + 1 }
                save(change)
            }
        }
    }

    /** Null when the database can't be read, which is tried again. */
    private suspend fun findWorkOrNull(previous: Work): Work? =
        try {
            findWork(previous)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Couldn't find the present downloads", e)
            null
        }

    /** Those that are loading, and those that are imported. */
    private suspend fun findActive(): Pair<List<AcquisitionRow>, List<AcquisitionRow>> {
        val rows = dao.findEntries(ContentAccess.All, LOADING + AcquisitionState.IMPORTING).map { it.acquisition }
        val (imports, downloads) = rows.partition { it.state == AcquisitionState.IMPORTING }
        // Nothing happens to it until somebody resumes it or it has sources again.
        val active = downloads.filter {
            it.clientState != ClientDownloadState.PAUSED && it.waitingReason != AcquisitionWaitingReason.CLIENT_PAUSED && !it.isOnlyKept
        }
        return active to imports
    }

    override fun hasStopped(taskId: String): Boolean = taskId in stoppedTasks

    override suspend fun findItems(taskId: String): List<ActivityItem>? {
        if (taskId != DOWNLOAD_TASK && taskId != IMPORT_TASK) return null
        val (downloads, imports) = findActive()
        val rows = (if (taskId == IMPORT_TASK) imports else downloads).ifEmpty { return null }
        return rows.sortedBy { it.createdAt }.toItems { if (it.isRunning) ActivityItemState.RUNNING else ActivityItemState.WAITING }
    }

    private val AcquisitionRow.isRunning: Boolean get() = waitingReason == null || copies.find(id) != null

    private suspend fun List<AcquisitionRow>.toItems(
        finishedAt: Instant? = null,
        stateOf: (AcquisitionRow) -> ActivityItemState,
    ): List<ActivityItem> {
        val titles = targets.describe(mapNotNull { row -> row.metadataId?.let { WorkTarget.Title(it.value) } })
        val libraries = targets.findLibraries()
        return map { row ->
            val info = row.metadataId?.let { titles[WorkTarget.Title(it.value)] }
            val library = row.libraryId?.let { libraries[it] }
            ActivityItem(
                title = row.title ?: row.releaseTitle,
                fileName = row.releaseTitle.takeIf { row.title != null },
                mediaKind = info?.mediaKind ?: library?.second,
                libraryName = library?.first ?: info?.libraryName,
                state = stateOf(row),
                finishedAt = finishedAt,
            )
        }
    }

    private suspend fun findWork(previous: Work): Work {
        val (active, imports) = findActive()
        val tasks = listOfNotNull(
            active.toTask(DOWNLOAD_TASK, ActivityKind.DOWNLOAD)?.copy(shownProgress = active.findProgress()),
            imports.toTask(IMPORT_TASK, ActivityKind.IMPORT)?.copy(shownProgress = imports.findCopyProgress()),
        )
        val ids = mapOf(DOWNLOAD_TASK to active.map { it.id }, IMPORT_TASK to imports.map { it.id })
        val stopped = ids.filter { (task, left) -> left.isEmpty() && previous.ids[task].orEmpty().any { !hasSucceeded(it) } }.keys
        return Work(tasks, ids, stopped)
    }

    private suspend fun hasSucceeded(id: AcquisitionId): Boolean = dao.find(id)?.state in SUCCEEDED

    private suspend fun List<AcquisitionRow>.toTask(
        id: String,
        kind: ActivityKind,
    ): ActivityTask? {
        if (isEmpty()) return null
        val running = filter { it.isRunning }
        return ActivityTask(
            id = id,
            kind = kind,
            state = if (running.isEmpty()) ActivityState.WAITING else ActivityState.RUNNING,
            total = size,
            current = running
                .sortedBy { it.createdAt }
                .map { it.title ?: it.releaseTitle }
                .distinct()
                .take(MAX_CURRENT),
            currentItems = running.sortedBy { it.createdAt }.take(MAX_CURRENT).toItems { ActivityItemState.RUNNING },
            waiting = if (running.isEmpty()) firstNotNullOfOrNull { it.waitingReason?.toActivity() } else null,
            startedAt = minOf { it.createdAt },
        )
    }

    /** Of those whose size is known. */
    private fun List<AcquisitionRow>.findProgress(): Float? {
        val sized = filter { (it.sizeBytes ?: 0) > 0 }
        val size = sized.sumOf { it.sizeBytes ?: 0 }.takeIf { it > 0 } ?: return null
        val left = sized.sumOf { it.leftBytes ?: it.sizeBytes ?: 0 }
        return ((size - left).toDouble() / size).toFloat().coerceIn(0f, 1f)
    }

    /** Of those that copy something right now. */
    private fun List<AcquisitionRow>.findCopyProgress(): Float? =
        mapNotNull { copies.find(it.id)?.progress }
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?.toFloat()

    private suspend fun save(change: AcquisitionChange) {
        val row = change.acquisition
        val kind = when (change.previous) {
            row.state -> return
            in LOADING -> ActivityKind.DOWNLOAD
            AcquisitionState.IMPORTING -> ActivityKind.IMPORT
            else -> return
        }
        val isDone = when (row.state) {
            in SUCCEEDED -> true
            AcquisitionState.FAILED -> false
            else -> return
        }
        val startedAt = if (kind == ActivityKind.IMPORT) row.completedAt ?: row.createdAt else row.createdAt
        val entry = ActivityHistoryEntry(
            id = 0,
            kind = kind,
            result = if (isDone) ActivityResult.DONE else ActivityResult.FAILED,
            done = if (isDone) 1 else 0,
            failed = if (isDone) 0 else 1,
            startedAt = startedAt,
            finishedAt = maxOf(clock.now(), startedAt),
        )
        try {
            val items = listOf(row).toItems(entry.finishedAt) { if (isDone) ActivityItemState.DONE else ActivityItemState.FAILED }
            history.addAutomatic("${kind.name}-${entry.result}", entry, MAX_PAUSE, items)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Couldn't add a download to the history", e)
        }
    }

    /**
     * @property ids the downloads of each task.
     * @property stopped the tasks that have just ended without success.
     */
    private class Work(
        val tasks: List<ActivityTask> = emptyList(),
        val ids: Map<String, List<AcquisitionId>> = emptyMap(),
        val stopped: Set<String> = emptySet(),
    )
}

/** Null when there is nothing to say about it. */
private fun AcquisitionWaitingReason.toActivity(): ActivityWaitingReason? =
    when (this) {
        AcquisitionWaitingReason.CLIENT_UNREACHABLE -> ActivityWaitingReason.DOWNLOAD_CLIENT
        AcquisitionWaitingReason.LIBRARY_DISCONNECTED -> ActivityWaitingReason.LIBRARY
        AcquisitionWaitingReason.NOT_ENOUGH_SPACE -> ActivityWaitingReason.DISK_FULL
        AcquisitionWaitingReason.FILE_IN_USE -> ActivityWaitingReason.FILE_IN_USE
        AcquisitionWaitingReason.CLIENT_PAUSED, AcquisitionWaitingReason.TOO_MANY_DOWNLOADS -> null
    }
