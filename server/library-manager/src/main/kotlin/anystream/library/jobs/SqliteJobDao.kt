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
import anystream.db.tables.records.JobLogRecord
import anystream.db.tables.records.JobRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.JOB
import anystream.db.tables.references.JOB_LOG
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.SETTING
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.Stage
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirst
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.field
import org.jooq.kotlin.coroutines.transactionCoroutine

/**
 * SQLite-backed [JobDao]. See [JobDao] for the contract.
 *
 * **Atomicity of [claim].** SQLite serializes writers, and the project test
 * harness uses a single-connection pool; in production WAL mode there is
 * still a single writer. The implementation runs a short transaction that:
 *   1. selects the lowest-priority eligible row for the stage,
 *   2. attempts a guarded update by `(id, state='PENDING')`, and
 *   3. retries if the update affected zero rows (lost race).
 *
 * The guard `state='PENDING'` is what makes the update safe; if another
 * caller claimed the row in between the select and update, the predicate
 * fails and we loop. SQLite's `UPDATE ... RETURNING` (3.35+) would let this
 * happen in a single statement; we keep the select-then-guarded-update form
 * because jOOQ's reactive driver path treats RETURNING as a vendor-specific
 * extension that isn't first-class for SQLite generation. Behaviour is
 * equivalent.
 */
@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<JobDao>(),
)
@Inject
class SqliteJobDao(
    private val db: DSLContext,
) : JobDao {
    override suspend fun enqueue(row: NewJobRow): JobId {
        return db.transactionCoroutine {
            val record = JobRecord(
                id = null,
                stage = row.stage.name,
                targetKind = row.targetKind.name,
                targetId = row.targetId,
                targetPath = row.targetPath,
                payload = row.payload,
                state = JobState.PENDING.name,
                parentJobId = row.parentJobId?.value?.toInt(),
                shouldCancel = 0,
                attemptCount = 0,
                maxAttempts = row.maxAttempts,
                nextAttemptAt = row.nextAttemptAt,
                claimedAt = null,
                claimedBy = null,
                lastError = null,
                createdAt = row.nextAttemptAt,
                updatedAt = row.nextAttemptAt,
                completedAt = null,
            )
            val inserted = db
                .insertInto(JOB)
                .set(record)
                .returning(JOB.ID)
                .awaitFirst()
            JobId(inserted.id!!.toLong())
        }
    }

    override suspend fun claim(
        stage: Stage,
        claimedBy: String,
        now: Long,
    ): ClaimedJob? {
        // Bounded retry: only retries on lost-race; after a small handful we
        // assume contention has cleared the queue and there is nothing to do.
        // HOLD policy enforcement: rows with a non-null parent_job_id are
        // skipped until the parent reaches DONE. The correlated EXISTS
        // sub-select keeps this in a single statement.
        val parentDone = exists(
            db
                .selectOne()
                .from(JOB.`as`("p"))
                .where(field("p.id", Int::class.java).eq(JOB.PARENT_JOB_ID))
                .and(field("p.state", String::class.java).eq(JobState.DONE.name)),
        )
        repeat(MAX_CLAIM_RETRIES) {
            val claimed: JobRow? = db.transactionCoroutine {
                val candidate = db
                    .select(JOB.ID, JOB.ATTEMPT_COUNT)
                    .from(JOB)
                    .where(JOB.STATE.eq(JobState.PENDING.name))
                    .and(JOB.STAGE.eq(stage.name))
                    .and(JOB.NEXT_ATTEMPT_AT.le(now))
                    .and(JOB.PARENT_JOB_ID.isNull.or(parentDone))
                    .orderBy(JOB.NEXT_ATTEMPT_AT.asc(), JOB.ID.asc())
                    .limit(1)
                    .awaitFirstOrNull() ?: return@transactionCoroutine null

                val id = candidate.value1()!!
                val updated = db
                    .update(JOB)
                    .set(JOB.STATE, JobState.RUNNING.name)
                    .set(JOB.CLAIMED_AT, now)
                    .set(JOB.CLAIMED_BY, claimedBy)
                    .set(JOB.ATTEMPT_COUNT, JOB.ATTEMPT_COUNT.plus(1))
                    .set(JOB.UPDATED_AT, now)
                    .where(JOB.ID.eq(id))
                    .and(JOB.STATE.eq(JobState.PENDING.name))
                    .awaitFirstOrNull() ?: 0

                if (updated == 0) return@transactionCoroutine null

                val row = db
                    .selectFrom(JOB)
                    .where(JOB.ID.eq(id))
                    .awaitFirst()
                    .toJobRow()
                appendLog(row.id, now, "CLAIMED", claimedBy)
                row
            }
            if (claimed != null) return ClaimedJob(claimed)
            // null could mean no eligible row OR a lost race; bail early
            // when nothing is eligible to keep the loop bounded.
            val eligibleCount = db.fetchCountAsync(
                JOB,
                JOB.STATE
                    .eq(JobState.PENDING.name)
                    .and(JOB.STAGE.eq(stage.name))
                    .and(JOB.NEXT_ATTEMPT_AT.le(now))
                    .and(JOB.PARENT_JOB_ID.isNull.or(parentDone)),
            )
            if (eligibleCount == 0) return null
        }
        return null
    }

    override suspend fun complete(
        jobId: JobId,
        now: Long,
    ) {
        db.transactionCoroutine {
            db
                .update(JOB)
                .set(JOB.STATE, JobState.DONE.name)
                .set(JOB.UPDATED_AT, now)
                .set(JOB.COMPLETED_AT, now)
                .where(JOB.ID.eq(jobId.value.toInt()))
                .awaitFirstOrNull()
            appendLog(jobId, now, "SUCCEEDED", null)
        }
    }

    override suspend fun fail(
        jobId: JobId,
        error: String,
        now: Long,
        retryAt: Long?,
    ) {
        db.transactionCoroutine {
            val row = db
                .selectFrom(JOB)
                .where(JOB.ID.eq(jobId.value.toInt()))
                .awaitFirstOrNull() ?: return@transactionCoroutine
            val attemptCount = row.attemptCount ?: 0
            val maxAttempts = row.maxAttempts ?: DEFAULT_MAX_ATTEMPTS
            if (attemptCount < maxAttempts) {
                // attemptCount is 1-based (incremented at claim). First retry
                // uses schedule[0], so index by (attemptCount - 1).
                val next = retryAt ?: (now + computeBackoffMs((attemptCount - 1).coerceAtLeast(0)))
                db
                    .update(JOB)
                    .set(JOB.STATE, JobState.PENDING.name)
                    .set(JOB.NEXT_ATTEMPT_AT, next)
                    .set(JOB.LAST_ERROR, error)
                    .setNull(JOB.CLAIMED_AT)
                    .setNull(JOB.CLAIMED_BY)
                    .set(JOB.UPDATED_AT, now)
                    .where(JOB.ID.eq(jobId.value.toInt()))
                    .awaitFirstOrNull()
                appendLog(jobId, now, "RETRY", error)
            } else {
                db
                    .update(JOB)
                    .set(JOB.STATE, JobState.FAILED.name)
                    .set(JOB.LAST_ERROR, error)
                    .set(JOB.UPDATED_AT, now)
                    .set(JOB.COMPLETED_AT, now)
                    .where(JOB.ID.eq(jobId.value.toInt()))
                    .awaitFirstOrNull()
                appendLog(jobId, now, "FAILED", error)
            }
        }
    }

    override suspend fun cancel(
        jobId: JobId,
        now: Long,
    ) {
        db.transactionCoroutine {
            val row = db
                .selectFrom(JOB)
                .where(JOB.ID.eq(jobId.value.toInt()))
                .awaitFirstOrNull() ?: return@transactionCoroutine
            when (row.state) {
                JobState.RUNNING.name -> {
                    db
                        .update(JOB)
                        .set(JOB.SHOULD_CANCEL, 1)
                        .set(JOB.UPDATED_AT, now)
                        .where(JOB.ID.eq(jobId.value.toInt()))
                        .awaitFirstOrNull()
                    appendLog(jobId, now, "CANCELLED", "should_cancel=1")
                }

                JobState.PENDING.name, JobState.FAILED.name -> {
                    db
                        .update(JOB)
                        .set(JOB.STATE, JobState.CANCELLED.name)
                        .set(JOB.UPDATED_AT, now)
                        .set(JOB.COMPLETED_AT, now)
                        .where(JOB.ID.eq(jobId.value.toInt()))
                        .awaitFirstOrNull()
                    appendLog(jobId, now, "CANCELLED", null)
                }

                else -> {
                    // Terminal: nothing to do.
                }
            }
        }
    }

    override suspend fun shouldCancel(jobId: JobId): Boolean {
        val flag = db
            .select(JOB.SHOULD_CANCEL)
            .from(JOB)
            .where(JOB.ID.eq(jobId.value.toInt()))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1() ?: 0
        return flag != 0
    }

    override suspend fun markShouldCancel(
        jobId: JobId,
        now: Long,
    ) {
        db.transactionCoroutine {
            db
                .update(JOB)
                .set(JOB.SHOULD_CANCEL, 1)
                .set(JOB.UPDATED_AT, now)
                .where(JOB.ID.eq(jobId.value.toInt()))
                .awaitFirstOrNull()
            appendLog(jobId, now, "CANCELLED", "should_cancel=1 (markShouldCancel)")
        }
    }

    override suspend fun heartbeat(
        jobId: JobId,
        now: Long,
    ) {
        db.transactionCoroutine {
            db
                .update(JOB)
                .set(JOB.UPDATED_AT, now)
                .where(JOB.ID.eq(jobId.value.toInt()))
                .awaitFirstOrNull()
            appendLog(jobId, now, "HEARTBEAT", null)
        }
    }

    override suspend fun recoverStaleClaims(now: Long): Int {
        return db.transactionCoroutine {
            // Snapshot every RUNNING row so we can decide per-row whether
            // it's exhausted retries (mark FAILED) or has budget left (reset
            // to PENDING). Doing this row-by-row keeps the per-row job_log
            // entries accurate.
            val stale = db
                .select(JOB.ID, JOB.ATTEMPT_COUNT, JOB.MAX_ATTEMPTS, JOB.CLAIMED_BY)
                .from(JOB)
                .where(JOB.STATE.eq(JobState.RUNNING.name))
                .fetchAsync()
                .await()
            if (stale.isEmpty()) return@transactionCoroutine 0
            for (row in stale) {
                val id = row.value1()!!
                val priorAttempts = row.value2() ?: 0
                val maxAttempts = row.value3() ?: DEFAULT_MAX_ATTEMPTS
                val claimedBy = row.value4()
                val nextAttempts = priorAttempts + 1
                val exhausted = nextAttempts >= maxAttempts
                val targetState = if (exhausted) JobState.FAILED else JobState.PENDING
                db
                    .update(JOB)
                    .set(JOB.STATE, targetState.name)
                    .set(JOB.ATTEMPT_COUNT, nextAttempts)
                    .set(JOB.NEXT_ATTEMPT_AT, now)
                    .set(JOB.CLAIMED_AT, null as Long?)
                    .set(JOB.CLAIMED_BY, null as String?)
                    .set(JOB.UPDATED_AT, now)
                    .where(JOB.ID.eq(id))
                    .awaitFirstOrNull()
                val logKind = if (exhausted) "RECOVERED_FAILED" else "RECOVERED"
                val message = "stale RUNNING claim from ${claimedBy ?: "<unknown>"}; " +
                    "attempt=$nextAttempts/$maxAttempts"
                appendLog(JobId(id.toLong()), now, logKind, message)
            }
            stale.size
        }
    }

    override suspend fun listByTarget(
        targetKind: String,
        targetId: String,
    ): List<JobRow> {
        return db
            .selectFrom(JOB)
            .where(JOB.TARGET_KIND.eq(targetKind))
            .and(JOB.TARGET_ID.eq(targetId))
            .orderBy(JOB.ID.asc())
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
    }

    override suspend fun listByPathPrefix(
        pathPrefix: String,
        stage: Stage?,
        states: Set<JobState>?,
    ): List<JobRow> {
        var query = db
            .selectFrom(JOB)
            .where(
                JOB.TARGET_PATH
                    .eq(pathPrefix)
                    .or(JOB.TARGET_PATH.like("$pathPrefix/%")),
            )
        if (stage != null) {
            query = query.and(JOB.STAGE.eq(stage.name))
        }
        if (!states.isNullOrEmpty()) {
            query = query.and(JOB.STATE.`in`(states.map { it.name }))
        }
        return query
            .orderBy(JOB.ID.asc())
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
    }

    override suspend fun get(jobId: JobId): JobRow? {
        return db
            .selectFrom(JOB)
            .where(JOB.ID.eq(jobId.value.toInt()))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.toJobRow()
    }

    override suspend fun recentJobs(limit: Int): List<JobRow> {
        return db
            .selectFrom(JOB)
            .orderBy(JOB.CREATED_AT.desc(), JOB.ID.desc())
            .limit(limit)
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
    }

    override suspend fun countByStateAndStage(): Map<Pair<JobState, Stage>, Int> {
        val rows = db
            .select(JOB.STATE, JOB.STAGE, count())
            .from(JOB)
            .groupBy(JOB.STATE, JOB.STAGE)
            .fetchAsync()
            .await()
        val out = LinkedHashMap<Pair<JobState, Stage>, Int>()
        for (row in rows) {
            val state = JobState.valueOf(row.value1()!!)
            val stage = Stage.valueOf(row.value2()!!)
            val count = row.value3() ?: 0
            if (count > 0) out[state to stage] = count
        }
        return out
    }

    override suspend fun runningJobs(): List<JobRow> {
        return db
            .selectFrom(JOB)
            .where(JOB.STATE.eq(JobState.RUNNING.name))
            .orderBy(JOB.CLAIMED_AT.asc(), JOB.ID.asc())
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
    }

    override suspend fun jobLog(jobId: JobId): List<JobLogEntry> {
        return db
            .select(JOB_LOG.AT, JOB_LOG.EVENT, JOB_LOG.DETAIL)
            .from(JOB_LOG)
            .where(JOB_LOG.JOB_ID.eq(jobId.value.toInt()))
            .orderBy(JOB_LOG.AT.asc(), JOB_LOG.ID.asc())
            .fetchAsync()
            .await()
            .map { JobLogEntry(at = it.value1()!!, event = it.value2()!!, detail = it.value3()) }
    }

    override suspend fun lifecycleStateCounts(): Map<LifecycleState, Int> {
        val rows = db
            .select(MEDIA_LINK.LIFECYCLE_STATE, count())
            .from(MEDIA_LINK)
            .groupBy(MEDIA_LINK.LIFECYCLE_STATE)
            .fetchAsync()
            .await()
        val out = LinkedHashMap<LifecycleState, Int>()
        for (row in rows) {
            val raw = row.value1() ?: continue
            val state = runCatching { LifecycleState.valueOf(raw) }.getOrNull() ?: continue
            val count = row.value2() ?: 0
            if (count > 0) out[state] = count
        }
        return out
    }

    override suspend fun lookupTargetPath(target: CommandTarget): String? {
        return when (target) {
            is CommandTarget.Library -> {
                val base = "/${target.libraryId.value}"
                if (target.path.isNullOrBlank()) base else "$base${target.path.trimStart('/').let { "/$it" }}"
            }

            is CommandTarget.Directory -> {
                resolveDirectoryPath(target.directoryId)
            }

            is CommandTarget.MediaLink -> {
                resolveMediaLinkPath(target.mediaLinkId)
            }

            is CommandTarget.Metadata -> {
                "/metadata/${target.metadataId.value}"
            }
        }
    }

    private suspend fun resolveDirectoryPath(directoryId: DirectoryId): String? {
        val parts = mutableListOf<String>()
        var currentId: DirectoryId? = directoryId
        var libraryId: LibraryId? = null
        // Walk up the parent chain. Iterative is simpler than a recursive CTE here.
        while (currentId != null) {
            val record = db
                .select(DIRECTORY.ID, DIRECTORY.PARENT_ID, DIRECTORY.LIBRARY_ID)
                .from(DIRECTORY)
                .where(DIRECTORY.ID.eq(currentId))
                .fetchAsync()
                .await()
                .firstOrNull() ?: return null
            parts.add(0, record.value1()!!.value)
            libraryId = record.value3()
            currentId = record.value2()
        }
        val lib = libraryId ?: return null
        return "/${lib.value}/${parts.joinToString("/")}"
    }

    private suspend fun resolveMediaLinkPath(mediaLinkId: MediaLinkId): String? {
        val record = db
            .select(MEDIA_LINK.DIRECTORY_ID, MEDIA_LINK.ID)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(mediaLinkId))
            .fetchAsync()
            .await()
            .firstOrNull() ?: return null
        val dirId = record.value1() ?: return null
        val dirPath = resolveDirectoryPath(dirId) ?: return null
        return "$dirPath/${record.value2()!!.value}"
    }

    private suspend fun appendLog(
        jobId: JobId,
        at: Long,
        event: String,
        detail: String?,
    ) {
        val record = JobLogRecord(
            id = null,
            jobId = jobId.value.toInt(),
            at = at,
            event = event,
            detail = detail,
        )
        db.insertInto(JOB_LOG).set(record).awaitFirst()
    }

    private suspend fun computeBackoffMs(attempt: Int): Long {
        val schedule = readBackoffSchedule()
        if (schedule.isEmpty()) return DEFAULT_BACKOFF_MS[attempt.coerceAtMost(DEFAULT_BACKOFF_MS.lastIndex)]
        val idx = attempt.coerceIn(0, schedule.lastIndex)
        return schedule[idx]
    }

    private suspend fun readBackoffSchedule(): List<Long> {
        val raw = try {
            db
                .select(SETTING.VALUE)
                .from(SETTING)
                .where(SETTING.KEY.eq("jobs.retry_backoff"))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1()
        } catch (_: Throwable) {
            null
        } ?: return emptyList()
        // Stored as a quoted JSON string: "30s,2m,10m,1h"
        val cleaned = raw.trim().trim('"')
        if (cleaned.isBlank()) return emptyList()
        return cleaned.split(',').mapNotNull { parseDurationMs(it.trim()) }
    }

    private fun parseDurationMs(value: String): Long? {
        if (value.isBlank()) return null
        val unit = value.last()
        val numeric = value.dropLast(1).toLongOrNull() ?: return null
        return when (unit) {
            's' -> numeric * 1_000L
            'm' -> numeric * 60_000L
            'h' -> numeric * 3_600_000L
            'd' -> numeric * 86_400_000L
            else -> null
        }
    }

    private fun JobRecord.toJobRow(): JobRow =
        JobRow(
            id = JobId(id!!.toLong()),
            stage = Stage.valueOf(stage),
            targetKind = TargetKind.valueOf(targetKind),
            targetId = targetId,
            targetPath = targetPath,
            payload = payload,
            state = JobState.valueOf(state),
            parentJobId = parentJobId?.let { JobId(it.toLong()) },
            shouldCancel = (shouldCancel ?: 0) != 0,
            attemptCount = attemptCount ?: 0,
            maxAttempts = maxAttempts ?: DEFAULT_MAX_ATTEMPTS,
            nextAttemptAt = nextAttemptAt,
            claimedAt = claimedAt,
            claimedBy = claimedBy,
            lastError = lastError,
            createdAt = createdAt,
            updatedAt = updatedAt,
            completedAt = completedAt,
        )

    companion object {
        private const val DEFAULT_MAX_ATTEMPTS = 5
        private const val MAX_CLAIM_RETRIES = 8

        // Fallback per Step 4 spec: [30s, 2m, 10m, 1h, 1h]
        private val DEFAULT_BACKOFF_MS = longArrayOf(
            30_000L,
            120_000L,
            600_000L,
            3_600_000L,
            3_600_000L,
        )
    }
}
