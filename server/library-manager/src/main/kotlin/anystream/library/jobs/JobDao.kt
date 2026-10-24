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
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Stage

/**
 * Persistence contract for the SQLite-backed job queue. Operations cover the
 * lifecycle of a row in the V2 `job` table:
 *
 *   PENDING → RUNNING → DONE
 *           ↘ FAILED ↗ (retry: back to PENDING)
 *           ↘ CANCELLED
 *
 * See `docs/development/library-and-metadata-architecture-plan.md` §2.4.
 */
interface JobDao {
    suspend fun maintainHistory(now: Long) {}

    suspend fun recordScanFiles(
        rootJobId: JobId,
        before: List<MediaLinkId>,
        current: List<MediaLinkId>,
    ) {}

    suspend fun cancelRun(
        rootJobId: JobId,
        now: Long,
    ): Int {
        val targets = operationDetail(rootJobId)?.tasks.orEmpty().filter { it.state == JobState.PENDING || it.state == JobState.RUNNING }
        targets.forEach { cancel(it.id, now) }
        return targets.size
    }

    /**
     * Insert a new PENDING job row and return the generated [JobId].
     */
    suspend fun enqueue(row: NewJobRow): JobId

    /**
     * Atomically pick the next eligible PENDING row for [stage], set it
     * RUNNING, stamp `claimed_at` / `claimed_by`, increment `attempt_count`,
     * and return the row.
     *
     * Pickup ordering is `(priority asc, next_attempt_at asc, root_job_id asc,
     * id asc)`. Lower priority numbers run first so visible work (primary
     * images, completion of already-imported items) jumps ahead of bulk new
     * work; within a tier, scans drain in submission order rather than
     * round-robin.
     *
     * [scanInflightCap] limits how many jobs from any one scan can be
     * RUNNING concurrently across all stages. A candidate whose
     * `root_job_id` already has the cap-many running jobs is skipped over,
     * so a single large scan cannot starve other work.
     *
     * Returns `null` if no row is eligible.
     */
    suspend fun claim(
        stage: Stage,
        claimedBy: String,
        now: Long,
        scanInflightCap: Int = Int.MAX_VALUE,
    ): ClaimedJob?

    /**
     * Mark [jobId] as DONE, or CANCELLED when cancellation was requested.
     */
    suspend fun complete(
        jobId: JobId,
        now: Long,
    )

    /**
     * Record a failure on [jobId]. If `attempt_count < max_attempts`, the row
     * is re-queued (state → PENDING, `next_attempt_at = retryAt ?: backoff`)
     * and a `RETRY` log entry is written. Otherwise the row is FAILED and a
     * `FAILED` log entry is written.
     */
    suspend fun fail(
        jobId: JobId,
        error: String,
        now: Long,
        retryAt: Long? = null,
        terminal: Boolean = false,
    )

    /**
     * Permanently mark a job CANCELLED. If the row is RUNNING, only the
     * `should_cancel` flag is flipped; workers cooperate by checking
     * [shouldCancel] at coarse boundaries. If the row is PENDING, it is
     * marked CANCELLED immediately.
     */
    suspend fun cancel(
        jobId: JobId,
        now: Long,
    )

    /** Whether [cancel] has been requested for [jobId]. */
    suspend fun shouldCancel(jobId: JobId): Boolean

    /** Force the `should_cancel` flag without changing the state. */
    suspend fun markShouldCancel(
        jobId: JobId,
        now: Long,
    )

    /** Touch a RUNNING row without appending an event. */
    suspend fun heartbeat(
        jobId: JobId,
        now: Long,
    )

    /**
     * Recover jobs left in [JobState.RUNNING] from a previous process. Used
     * on supervisor startup: if the process died mid-claim, the row is stuck
     * in RUNNING and `claim()` (which only picks PENDING rows) will never
     * touch it again.
     *
     * For each recovered row:
     *  - increments `attempt_count` (the partial run counts against retries)
     *  - if `attempt_count >= max_attempts`, marks the row FAILED and writes
     *    a `RECOVERED_FAILED` job_log entry
     *  - otherwise resets state to PENDING with `next_attempt_at = now` and
     *    writes a `RECOVERED` job_log entry
     *
     * Returns the number of rows touched.
     */
    suspend fun recoverStaleClaims(now: Long): Int

    /** Fetch all jobs for `(target_kind, target_id)`. */
    suspend fun listByTarget(
        targetKind: String,
        targetId: String,
    ): List<JobRow>

    /**
     * Fetch jobs whose `target_path` is, or descends from, [pathPrefix].
     * Optionally filter by [stage] and / or [states]. Used by Step 5's
     * conflict-policy query.
     */
    suspend fun listByPathPrefix(
        pathPrefix: String,
        stage: Stage? = null,
        states: Set<JobState>? = null,
    ): List<JobRow>

    /** Fetch a single job by id. */
    suspend fun get(jobId: JobId): JobRow?

    /**
     * Most-recently-created jobs across all stages, newest first. Backs the
     * "Activity" admin panel.
     */
    suspend fun recentJobs(limit: Int = 100): List<JobRow>

    /**
     * Count jobs grouped by `(state, stage)`. Used for dashboard tiles. The
     * returned map only contains entries with non-zero counts.
     */
    suspend fun countByStateAndStage(): Map<Pair<JobState, Stage>, Int>

    /** All currently-RUNNING jobs, oldest claim first. */
    suspend fun runningJobs(): List<JobRow>

    /**
     * Append-only `job_log` rows for [jobId], ordered by `at` ascending.
     */
    suspend fun jobLog(jobId: JobId): List<JobLogEntry>

    /**
     * Lifecycle-state breakdown across `media_link` rows. The returned map
     * only contains entries with non-zero counts.
     */
    suspend fun lifecycleStateCounts(): Map<LifecycleState, Int>

    /**
     * Return the ancestry path for [target] (see [NewJobRow.targetPath] for
     * the format), or `null` if the target cannot be resolved.
     */
    suspend fun lookupTargetPath(target: CommandTarget): String?

    /**
     * List Scan summaries — one per root DISCOVER job, with aggregate counts
     * across every descendant rooted at that job.
     */
    suspend fun listScans(
        state: ScanState? = null,
        libraryId: LibraryId? = null,
        limit: Int = 50,
        beforeRootJobId: JobId? = null,
    ): List<ScanSummaryRow>

    /**
     * Detail view for a single scan: the summary plus every descendant task,
     * grouped on the caller side.
     */
    suspend fun scanDetail(rootJobId: JobId): ScanDetailRow?

    /**
     * Summary-only counterpart to [scanDetail]. Computes the same
     * [ScanSummaryRow] via SQL aggregates without loading every descendant
     * task into memory. Used by the scan progress broadcaster on every
     * job event so a 5,000-job scan doesn't read 5,000 rows per emit.
     */
    suspend fun scanSummary(rootJobId: JobId): ScanSummaryRow?

    /**
     * Lean variant of [itemDetail] that returns just the [ItemSummaryRow]
     * without joining `job_log` for the timeline. Used by the item update
     * broadcaster so each lifecycle event costs one indexed row read.
     */
    suspend fun findItemSummary(mediaLinkId: MediaLinkId): ItemSummaryRow?

    /**
     * Page through a scan's descendant tasks newest-first. [beforeJobId]
     * is the cursor: pass the smallest id from the previous page to fetch
     * the next.
     */
    suspend fun scanTasksPage(
        rootJobId: JobId,
        limit: Int,
        beforeJobId: JobId? = null,
    ): List<JobRow>

    /**
     * One [ScanSummaryRow] per library that currently has a non-terminal
     * Scan. When a library has multiple in-flight scans, only the most
     * recently-created root is returned.
     */
    suspend fun activeScansPerLibrary(): List<ScanSummaryRow>

    /**
     * List media-link rows for the Items view. Paged by `(lastEventAt desc,
     * mediaLinkId desc)`. The `lastEventAt` is `media_link.lifecycle_updated_at`.
     */
    suspend fun listItems(
        libraryId: LibraryId? = null,
        state: LifecycleState? = null,
        limit: Int = 100,
        beforeUpdatedAt: Long? = null,
        beforeMediaLinkId: MediaLinkId? = null,
        verbState: anystream.models.api.ItemVerbState? = null,
        directoryId: anystream.models.DirectoryId? = null,
    ): List<ItemSummaryRow>

    /**
     * Detail view for a single media link: the row's lifecycle plus a derived
     * timeline of events (lifecycle state + per-target job_log entries).
     */
    suspend fun itemDetail(mediaLinkId: MediaLinkId): ItemDetailRow?

    /**
     * Page of operations matching the filters, newest-first by `started_at`.
     * An "operation" is a top-level command — a root job (id == root_job_id)
     * regardless of whether it's a scan, manual refresh, or image refetch.
     * Drives the unified history audit.
     */
    suspend fun listOperations(
        libraryId: LibraryId? = null,
        directoryId: DirectoryId? = null,
        kind: OperationKind? = null,
        status: ScanState? = null,
        limit: Int = 50,
        beforeJobId: JobId? = null,
    ): List<OperationSummaryRow>

    /**
     * Detail view for a single operation: the rolled-up summary plus every
     * descendant task. Generalised from [scanDetail] for non-scan kinds.
     */
    suspend fun operationDetail(rootJobId: JobId): OperationDetailRow?

    /**
     * SQL-aggregate variant of [operationDetail] used by the live broadcast.
     */
    suspend fun operationSummary(rootJobId: JobId): OperationSummaryRow?

    /**
     * Rollup over every job that has touched this (library, directory)
     * bucket. Used as the unit of UI grouping in the activity surface, and
     * by the [anystream.library.observability.FolderActivityTracker] live
     * broadcast.
     */
    suspend fun folderActivity(
        libraryId: LibraryId,
        directoryId: DirectoryId,
    ): FolderActivitySnapshot?

    /**
     * Every folder that has at least one non-terminal job. Drives the
     * "currently active" sidebar / settings list.
     */
    suspend fun activeFolderActivity(): List<FolderActivitySnapshot>
}

/**
 * The user-visible kind of an operation, derived from the root job's
 * [Stage]. Drives icon/label selection and the History tab's kind filter.
 */
enum class OperationKind {
    /** DISCOVER root: a directory walk + downstream pipeline. */
    SCAN,

    /** REFRESH_METADATA root: refresh a metadata record's text fields. */
    REFRESH_METADATA,

    /** FETCH_IMAGE root: refetch images for a metadata record. */
    REFETCH_IMAGES,

    /** IDENTIFY root: rematch / identify a single media link. */
    IDENTIFY,

    /** ENRICH / ANALYZE root, or anything we don't surface specially. */
    OTHER,
}

fun Stage.toOperationKind(): OperationKind =
    when (this) {
        Stage.DISCOVER -> OperationKind.SCAN
        Stage.REFRESH_METADATA -> OperationKind.REFRESH_METADATA
        Stage.FETCH_IMAGE -> OperationKind.REFETCH_IMAGES
        Stage.IDENTIFY -> OperationKind.IDENTIFY
        else -> OperationKind.OTHER
    }

/**
 * Rollup row for the History audit. One per root job (a top-level
 * command), regardless of the command's kind. Counts cover every
 * descendant of the root.
 */
data class OperationSummaryRow(
    val rootJobId: JobId,
    val kind: OperationKind,
    val trigger: JobTrigger,
    val libraryId: LibraryId,
    val libraryName: String?,
    val directoryId: DirectoryId?,
    val targetPath: String,
    val state: ScanState,
    val startedAt: Long,
    val completedAt: Long?,
    val totalDescendants: Int,
    val pendingCount: Int,
    val runningCount: Int,
    val doneCount: Int,
    val failedCount: Int,
    val cancelledCount: Int,
    val perStageProgress: Map<Stage, StageProgress>,
    val dominantStage: Stage?,
    val itemsAdded: Int,
    val itemsFailed: Int,
    val itemsSkipped: Int,
    val lastError: String?,
    val filesTotal: Int = 0,
    val filesProcessed: Int = 0,
    val itemsUpdated: Int = 0,
    val itemsRemoved: Int = 0,
    val discoveryComplete: Boolean = false,
    val backgroundTasks: Int = 0,
    val diagnosticsAvailable: Boolean = true,
)

/** Detail view: summary plus every descendant task. */
data class OperationDetailRow(
    val summary: OperationSummaryRow,
    val tasks: List<JobRow>,
    val itemIds: List<MediaLinkId>,
)

/** Current folder counts and its active run. */
data class FolderActivitySnapshot(
    val libraryId: LibraryId,
    val directoryId: DirectoryId,
    val totalJobs: Int,
    val pendingCount: Int,
    val runningCount: Int,
    val doneCount: Int,
    val failedCount: Int,
    val cancelledCount: Int,
    val perStageProgress: Map<Stage, StageProgress>,
    /** The stage with the most RUNNING jobs right now, or null when idle. */
    val dominantStage: Stage?,
    /** True while any job for this folder is PENDING or RUNNING. */
    val active: Boolean,
    /** Most recent `updated_at` timestamp across the folder's jobs. */
    val lastActivityAt: Long,
    /** Total media-link rows under this folder (any lifecycle state). */
    val itemsCount: Int,
    /** Items that scanned but didn't match a metadata candidate. */
    val unmatchedCount: Int,
    /** Items in FAILED lifecycle state — the "broken" verb-bucket. */
    val brokenCount: Int,
    /**
     * `completed_at` of the most recent terminal SCAN root job for this
     * folder, or null if no scan has ever finished here.
     */
    val lastScanCompletedAt: Long?,
    val readyCount: Int = 0,
    val activeOperation: OperationSummaryRow? = null,
)

/**
 * Scan-level rollup state. Maps to a status pill on the Scans view.
 */
enum class ScanState {
    Running,
    Completed,
    Failed,
    Cancelled,
    Partial,
}

/**
 * Aggregate row for the Scans list. Counts cover every job in the scan's
 * descendant tree (including the root itself).
 */
data class ScanSummaryRow(
    val rootJobId: JobId,
    val libraryId: LibraryId?,
    val libraryName: String?,
    val targetPath: String,
    val state: ScanState,
    val startedAt: Long,
    val completedAt: Long?,
    val totalDescendants: Int,
    val pendingCount: Int,
    val runningCount: Int,
    val doneCount: Int,
    val failedCount: Int,
    val cancelledCount: Int,
    val perStageActiveCounts: Map<Stage, Int>,
    /**
     * Per-stage rollup for the drilldown's progress table. Server-computed
     * so the client doesn't need every descendant task to render the
     * "Identify 1/87" rows.
     */
    val perStageProgress: Map<Stage, StageProgress>,
    /** Whether the root DISCOVER job itself is in a terminal state. */
    val discoveryComplete: Boolean,
    /** The stage with the most RUNNING descendants right now (excluding DISCOVER itself). */
    val dominantStage: Stage?,
    val itemsAdded: Int,
    val itemsFailed: Int,
    val itemsSkipped: Int,
)

/**
 * Per-stage rollup carried in [ScanSummaryRow]. `total` is every job in
 * the stage; `done` is every terminal job (DONE / FAILED / CANCELLED) so
 * the progress bar reaches 100% even when some tasks failed terminally;
 * `running` is `JobState.RUNNING`.
 */
data class StageProgress(
    val total: Int,
    val done: Int,
    val running: Int,
)

/**
 * Detail rollup for a single Scan: summary plus the full descendant list.
 */
data class ScanDetailRow(
    val summary: ScanSummaryRow,
    val tasks: List<JobRow>,
    val itemIds: List<MediaLinkId>,
)

/**
 * Row shape for the Items list. `metadataTitle` is null when the item has
 * not yet been identified.
 */
data class ItemSummaryRow(
    val mediaLinkId: MediaLinkId,
    val libraryId: LibraryId?,
    val filePath: String,
    val lifecycleState: LifecycleState,
    val lifecycleError: String?,
    val lifecycleUpdatedAt: Long,
    val metadataId: MetadataId?,
    val metadataTitle: String?,
    val processing: Boolean = false,
)

/**
 * Detail row for one item: its current lifecycle plus a derived timeline.
 * Timeline entries come from `job_log` rows of jobs whose target was this
 * media link, ordered ascending. We do not persist a separate
 * `lifecycle_event` table; timeline is derived from job log + lifecycle
 * state for the reasons documented in the design plan.
 */
data class ItemDetailRow(
    val summary: ItemSummaryRow,
    val timeline: List<ItemTimelineEntryRow>,
)

data class ItemTimelineEntryRow(
    val at: Long,
    val stage: Stage,
    val event: String,
    val detail: String?,
    val jobId: JobId,
)

/**
 * Discriminator for the type of target a job operates on. Mirrors the
 * `target_kind` CHECK in V2's `job` table.
 */
enum class TargetKind {
    LIBRARY,
    DIRECTORY,
    MEDIA_LINK,
    METADATA,
    IMAGE,
}

/**
 * Job state. Mirrors the `state` CHECK in V2's `job` table.
 */
enum class JobState {
    PENDING,
    RUNNING,
    FAILED,
    DONE,
    CANCELLED,
}

/**
 * Provenance of the work: did the user explicitly ask for it, or did the
 * server start it on its own (file watcher, scheduler, worker fan-out)?
 *
 * Inheritance: a child job spawned by a worker carries the root's trigger
 * so a manual rescan's IDENTIFY/ANALYZE/etc. tasks are also "manual." Tests
 * verify this inheritance so a UI badge built on the root never disagrees
 * with one rendered for a descendant.
 */
enum class JobTrigger {
    /** User initiated through an HTTP route (rescan, manual refresh, etc.). */
    MANUAL,

    /** File watcher, scheduled refresh, worker fan-out without a manual root. */
    AUTO,
}

/**
 * A typed reference to a job's target, used both to resolve the ancestry
 * `target_path` and to populate `(target_kind, target_id)` columns.
 */
sealed interface CommandTarget {
    val kind: TargetKind
    val id: String

    data class Library(
        val libraryId: LibraryId,
        val path: String?,
    ) : CommandTarget {
        override val kind: TargetKind get() = TargetKind.LIBRARY
        override val id: String get() = libraryId.value
    }

    data class Directory(
        val directoryId: DirectoryId,
    ) : CommandTarget {
        override val kind: TargetKind get() = TargetKind.DIRECTORY
        override val id: String get() = directoryId.value
    }

    data class MediaLink(
        val mediaLinkId: MediaLinkId,
    ) : CommandTarget {
        override val kind: TargetKind get() = TargetKind.MEDIA_LINK
        override val id: String get() = mediaLinkId.value
    }

    data class Metadata(
        val metadataId: MetadataId,
    ) : CommandTarget {
        override val kind: TargetKind get() = TargetKind.METADATA
        override val id: String get() = metadataId.value
    }
}

/**
 * Input shape for [JobDao.enqueue]. Claim / attempt / completion fields are
 * owned by the worker pool and stay defaulted in the table.
 */
data class NewJobRow(
    val stage: Stage,
    val targetKind: TargetKind,
    val targetId: String,
    /**
     * Slash-separated ancestry path used by the SQLite prefix-overlap query.
     * Conventions:
     * - Library: `/{libraryId}`
     * - Directory: `/{libraryId}/{...directoryAncestors}/{directoryId}`
     * - MediaLink: `/{libraryId}/{...directoryAncestors}/{mediaLinkId}`
     * - Metadata: `/metadata/{metadataId}` (no parent chain today)
     */
    val targetPath: String,
    /**
     * Owning library. Every job belongs to exactly one library. Manual
     * one-offs trace through their target's media-link / directory.
     */
    val libraryId: LibraryId,
    /**
     * Owning directory. Every job belongs to exactly one library directory.
     * For library-wide commands this is the library's root directory; for
     * file-level commands it's the file's containing directory.
     */
    val directoryId: DirectoryId,
    /**
     * Provenance: user-initiated vs system-initiated. Workers fanning out
     * children pass their parent's value so the whole tree shares one
     * trigger.
     */
    val trigger: JobTrigger = JobTrigger.AUTO,
    val payload: String? = null,
    val parentJobId: JobId? = null,
    /**
     * Scan-grouping id. Workers fanning out child jobs pass the claimed job's
     * `rootJobId ?: id` here so the whole tree shares one root. Top-level
     * commands leave this `null` and the dao stamps the inserted id back in
     * at insert time so a self-rooted scan still has a non-null root.
     */
    val rootJobId: JobId? = null,
    /**
     * Pickup priority. Lower runs first. Default mirrors the schema default
     * (100). Visible-work stages (primary image fetches) pass a smaller
     * value to jump ahead of bulk work without changing pool sizes.
     */
    val priority: Int = DEFAULT_JOB_PRIORITY,
    val maxAttempts: Int = 5,
    val nextAttemptAt: Long,
)

/** Default pickup priority used when a caller doesn't override it. */
const val DEFAULT_JOB_PRIORITY: Int = 100

/**
 * Reserved priority for visible-work jobs (e.g. primary image fetches for an
 * already-imported item). Lower than [DEFAULT_JOB_PRIORITY] so it runs first.
 */
const val VISIBLE_WORK_JOB_PRIORITY: Int = 50

/**
 * The full shape of a row in the `job` table.
 */
data class JobRow(
    val id: JobId,
    val stage: Stage,
    val targetKind: TargetKind,
    val targetId: String,
    val targetPath: String,
    val libraryId: LibraryId,
    val directoryId: DirectoryId,
    val trigger: JobTrigger,
    val payload: String?,
    val state: JobState,
    val parentJobId: JobId?,
    val rootJobId: JobId?,
    val priority: Int,
    val shouldCancel: Boolean,
    val attemptCount: Int,
    val maxAttempts: Int,
    val nextAttemptAt: Long,
    val claimedAt: Long?,
    val claimedBy: String?,
    val lastError: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long?,
)

/**
 * Result of a successful [JobDao.claim]; the row is already RUNNING in the
 * database when this is returned.
 */
data class ClaimedJob(
    val row: JobRow,
) {
    /**
     * The scan-grouping id that should propagate to any jobs this worker
     * fans out. If this row is itself the root, returns its own id.
     */
    val rootJobIdForChildren: JobId
        get() = row.rootJobId ?: row.id
}

/**
 * A single row from `job_log`. Append-only history backing per-job
 * "show details" views.
 */
data class JobLogEntry(
    val at: Long,
    val event: String,
    val detail: String?,
)
