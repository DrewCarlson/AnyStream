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
package anystream.library.observability

import anystream.commands.JobId
import anystream.db.LibraryDao
import anystream.di.ServerScope
import anystream.library.jobs.FolderActivitySnapshot
import anystream.library.jobs.ItemDetailRow
import anystream.library.jobs.ItemSummaryRow
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobLogEntry
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobRow
import anystream.library.jobs.JobState
import anystream.library.jobs.OperationDetailRow
import anystream.library.jobs.OperationKind
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.ScanDetailRow
import anystream.library.jobs.ScanState
import anystream.library.jobs.ScanSummaryRow
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.Stage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Read-only aggregate queries over `job` / `job_log` / `media_link` for the
 * "Activity" admin panel and home-page dashboard tiles.
 *
 * Not event-driven; every method is a point-in-time read against the
 * database. Live-update UIs hydrate from these snapshots and then
 * subscribe to [Notification.FolderActivity] / [Notification.OperationStarted]
 * / [Notification.OperationCompleted] for deltas.
 */
@SingleIn(ServerScope::class)
@Inject
class ActivityQueries(
    private val jobDao: JobDao,
    private val jobQueue: JobQueue,
    private val libraryDao: LibraryDao,
) {
    /**
     * Cancel any in-flight operation by root job id. Walks the operation
     * tree and asks the queue to cancel every non-terminal job under it.
     * Returns the number of jobs we attempted to cancel.
     */
    suspend fun cancelOperation(rootJobId: JobId): Int {
        val detail = jobDao.scanDetail(rootJobId) ?: return 0
        val terminal = setOf(JobState.DONE, JobState.FAILED, JobState.CANCELLED)
        val targets = detail.tasks.filter { it.state !in terminal }.map { it.id }
        targets.forEach { jobQueue.cancel(it) }
        return targets.size
    }

    /** Unified operation list — every kind (SCAN / REFRESH_METADATA / …). */
    suspend fun listOperations(
        libraryId: LibraryId? = null,
        directoryId: DirectoryId? = null,
        kind: OperationKind? = null,
        status: ScanState? = null,
        limit: Int = 50,
        beforeJobId: JobId? = null,
    ): List<OperationSummaryRow> = jobDao.listOperations(libraryId, directoryId, kind, status, limit, beforeJobId)

    suspend fun operationDetail(rootJobId: JobId): OperationDetailRow? = jobDao.operationDetail(rootJobId)

    suspend fun operationTasksPage(
        rootJobId: JobId,
        limit: Int,
        beforeJobId: JobId?,
    ): List<JobRow> = jobDao.scanTasksPage(rootJobId, limit, beforeJobId)

    /**
     * The folder list rendered as the front-door of the Activity surface:
     * one entry per library, each with its root directories' rollups and
     * the most-recent active operation if any.
     */
    suspend fun folderList(): List<LibraryFoldersRow> {
        val libraries = libraryDao.fetchLibraries()
        return libraries.map { library ->
            val roots = libraryDao.fetchLibraryRootDirectories(library.id)
            val folders = roots.map { directory ->
                val rollup = jobDao.folderActivity(library.id, directory.id)
                val activeOp = jobDao
                    .listOperations(libraryId = library.id, directoryId = directory.id, limit = 5)
                    .firstOrNull { it.state == ScanState.Running }
                FolderRow(
                    directoryId = directory.id,
                    libraryId = library.id,
                    path = directory.filePath,
                    rollup = rollup,
                    activeOperation = activeOp,
                )
            }
            LibraryFoldersRow(library = library, folders = folders)
        }
    }

    /**
     * Cancel an entire Scan: the root DISCOVER plus every descendant that
     * is still PENDING / RUNNING. Returns the number of jobs we attempted
     * to cancel (terminal jobs are skipped).
     */
    suspend fun cancelScan(rootJobId: JobId): Int {
        val detail = jobDao.scanDetail(rootJobId) ?: return 0
        val terminal = setOf(JobState.DONE, JobState.FAILED, JobState.CANCELLED)
        val targets = detail.tasks.filter { it.state !in terminal }.map { it.id }
        targets.forEach { jobQueue.cancel(it) }
        return targets.size
    }

    /**
     * Scan list — one row per root DISCOVER job, with descendant rollups.
     */
    suspend fun listScans(
        state: ScanState? = null,
        libraryId: LibraryId? = null,
        limit: Int = 50,
        beforeRootJobId: JobId? = null,
    ): List<ScanSummaryRow> = jobDao.listScans(state, libraryId, limit, beforeRootJobId)

    suspend fun scanDetail(rootJobId: JobId): ScanDetailRow? = jobDao.scanDetail(rootJobId)

    suspend fun scanTasksPage(
        rootJobId: JobId,
        limit: Int,
        beforeJobId: JobId?,
    ): List<JobRow> = jobDao.scanTasksPage(rootJobId, limit, beforeJobId)

    /**
     * Sidebar source: most-recent active scan per library, only those that
     * have non-terminal work.
     */
    suspend fun activeScansPerLibrary(): List<ScanSummaryRow> = jobDao.activeScansPerLibrary()

    /** Most-recently-created jobs across all stages, newest first. */
    suspend fun recentJobs(limit: Int = 100): List<JobRow> = jobDao.recentJobs(limit)

    /**
     * Current job counts grouped by `(state, stage)`. Only entries with
     * non-zero counts are returned.
     */
    suspend fun jobCountsByState(): Map<Pair<JobState, Stage>, Int> = jobDao.countByStateAndStage()

    /**
     * Lifecycle-state breakdown across `media_link` rows. Only entries with
     * non-zero counts are returned.
     */
    suspend fun lifecycleStateCounts(): Map<LifecycleState, Int> = jobDao.lifecycleStateCounts()

    /** Append-only `job_log` for [jobId], oldest first. */
    suspend fun jobLog(jobId: JobId): List<JobLogEntry> = jobDao.jobLog(jobId)

    /** All RUNNING jobs, oldest claim first. */
    suspend fun runningJobs(): List<JobRow> = jobDao.runningJobs()

    /**
     * Items list with optional library / lifecycle-state filters.
     */
    suspend fun listItems(
        libraryId: LibraryId? = null,
        state: LifecycleState? = null,
        limit: Int = 100,
        beforeUpdatedAt: Long? = null,
    ): List<ItemSummaryRow> = jobDao.listItems(libraryId, state, limit, beforeUpdatedAt)

    suspend fun itemDetail(mediaLinkId: MediaLinkId): ItemDetailRow? = jobDao.itemDetail(mediaLinkId)

    suspend fun snapshot(): ProgressSnapshot {
        val counts = jobDao.countByStateAndStage()
        val activeJobCount = counts.entries.filter { it.key.first == JobState.RUNNING }.sumOf { it.value }
        val pendingJobCount = counts.entries.filter { it.key.first == JobState.PENDING }.sumOf { it.value }
        val perStageActiveCounts: Map<Stage, Int> = counts.entries
            .filter { it.key.first == JobState.RUNNING }
            .associate { it.key.second to it.value }
        val recentlyCompletedJobs = jobDao
            .recentJobs(limit = 50)
            .filter { it.state == JobState.DONE }
            .take(10)
        val mediaLinkLifecycleCounts = jobDao.lifecycleStateCounts()
        return ProgressSnapshot(
            activeJobCount = activeJobCount,
            pendingJobCount = pendingJobCount,
            recentlyCompletedJobs = recentlyCompletedJobs,
            mediaLinkLifecycleCounts = mediaLinkLifecycleCounts,
            perStageActiveCounts = perStageActiveCounts,
        )
    }
}

/**
 * Point-in-time view of pipeline progress for the HTTP polling fallback.
 *
 * @property activeJobCount Total RUNNING jobs across all stages.
 * @property pendingJobCount Total PENDING jobs across all stages.
 * @property recentlyCompletedJobs Last 10 DONE jobs, newest first.
 * @property mediaLinkLifecycleCounts Lifecycle-state histogram across
 *   `media_link` rows.
 * @property perStageActiveCounts RUNNING-only counts grouped by stage.
 */
data class ProgressSnapshot(
    val activeJobCount: Int,
    val pendingJobCount: Int,
    val recentlyCompletedJobs: List<JobRow>,
    val mediaLinkLifecycleCounts: Map<LifecycleState, Int>,
    val perStageActiveCounts: Map<Stage, Int>,
)

/** One folder card row, before view conversion. */
data class FolderRow(
    val directoryId: DirectoryId,
    val libraryId: LibraryId,
    val path: String,
    val rollup: FolderActivitySnapshot?,
    val activeOperation: OperationSummaryRow?,
)

/** Library + its root folders + per-folder rollups. */
data class LibraryFoldersRow(
    val library: Library,
    val folders: List<FolderRow>,
)
