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
    /**
     * Insert a new PENDING job row and return the generated [JobId].
     */
    suspend fun enqueue(row: NewJobRow): JobId

    /**
     * Atomically pick the next eligible PENDING row for [stage] (lowest
     * `next_attempt_at` first), set it RUNNING, stamp `claimed_at` /
     * `claimed_by`, increment `attempt_count`, append a `CLAIMED` job_log
     * entry, and return the row. Returns `null` if no row is eligible.
     */
    suspend fun claim(
        stage: Stage,
        claimedBy: String,
        now: Long,
    ): ClaimedJob?

    /**
     * Mark [jobId] as DONE and append a `SUCCEEDED` log entry.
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

    /** Touch a RUNNING row and append a `HEARTBEAT` log entry. */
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
}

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
    val payload: String? = null,
    val parentJobId: JobId? = null,
    val maxAttempts: Int = 5,
    val nextAttemptAt: Long,
)

/**
 * The full shape of a row in the `job` table.
 */
data class JobRow(
    val id: JobId,
    val stage: Stage,
    val targetKind: TargetKind,
    val targetId: String,
    val targetPath: String,
    val payload: String?,
    val state: JobState,
    val parentJobId: JobId?,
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
)

/**
 * A single row from `job_log`. Append-only history backing per-job
 * "show details" views.
 */
data class JobLogEntry(
    val at: Long,
    val event: String,
    val detail: String?,
)
