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
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.SETTING
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.db.util.intoType
import anystream.di.ServerScope
import anystream.models.DirectoryId
import anystream.models.Job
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
import kotlinx.coroutines.reactive.awaitSingle
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.countDistinct
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.max
import org.jooq.impl.SQLDataType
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
    private val libraryDao: anystream.db.LibraryDao,
    private val mediaLinkDao: anystream.db.MediaLinkDao,
) : JobDao {
    /** Test-only convenience: build the auxiliary daos from the same context. */
    constructor(db: DSLContext) : this(db, anystream.db.LibraryDao(db), anystream.db.MediaLinkDao(db))

    override suspend fun enqueue(row: NewJobRow): JobId {
        return db.transactionCoroutine {
            val record = JobRecord(
                id = null,
                stage = row.stage.name,
                targetKind = row.targetKind.name,
                targetId = row.targetId,
                targetPath = row.targetPath,
                libraryId = row.libraryId,
                directoryId = row.directoryId,
                trigger = row.trigger.name,
                payload = row.payload,
                state = JobState.PENDING.name,
                parentJobId = row.parentJobId?.value?.toInt(),
                rootJobId = row.rootJobId?.value?.toInt(),
                priority = row.priority,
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
            val newId = db
                .insertInto(JOB)
                .set(record)
                .returning(JOB.ID)
                .awaitFirst()
                .id!!

            // Self-rooted jobs (no rootJobId provided) point at themselves.
            // Done as a follow-up update because we don't know the assigned id
            // until after the insert returns.
            if (row.rootJobId == null) {
                db
                    .update(JOB)
                    .set(JOB.ROOT_JOB_ID, newId)
                    .where(JOB.ID.eq(newId))
                    .awaitFirstOrNull()
            }
            JobId(newId.toLong())
        }
    }

    override suspend fun claim(
        stage: Stage,
        claimedBy: String,
        now: Long,
        scanInflightCap: Int,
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
        // Per-scan in-flight cap: skip a candidate whose scan already has the
        // cap-many RUNNING jobs across all stages. Built as a correlated
        // scalar subquery; SQLite resolves it via the (root_job_id, state)
        // index.
        val applyCap = scanInflightCap < Int.MAX_VALUE
        repeat(MAX_CLAIM_RETRIES) {
            val claimed: JobRow? = db.transactionCoroutine {
                var query = db
                    .select(JOB.ID, JOB.ATTEMPT_COUNT)
                    .from(JOB)
                    .where(JOB.STATE.eq(JobState.PENDING.name))
                    .and(JOB.STAGE.eq(stage.name))
                    .and(JOB.NEXT_ATTEMPT_AT.le(now))
                    .and(JOB.PARENT_JOB_ID.isNull.or(parentDone))
                if (applyCap) {
                    val runningCountForRoot = db
                        .selectCount()
                        .from(JOB.`as`("r"))
                        .where(field("r.root_job_id", Int::class.java).eq(JOB.ROOT_JOB_ID))
                        .and(field("r.state", String::class.java).eq(JobState.RUNNING.name))
                        .asField<Int>()
                    query = query.and(
                        JOB.ROOT_JOB_ID.isNull.or(runningCountForRoot.lt(scanInflightCap)),
                    )
                }
                val candidate = query
                    .orderBy(
                        JOB.PRIORITY.asc(),
                        JOB.NEXT_ATTEMPT_AT.asc(),
                        JOB.ROOT_JOB_ID.asc(),
                        JOB.ID.asc(),
                    ).limit(1)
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
        terminal: Boolean,
    ) {
        db.transactionCoroutine {
            val row = db
                .selectFrom(JOB)
                .where(JOB.ID.eq(jobId.value.toInt()))
                .awaitFirstOrNull() ?: return@transactionCoroutine
            val attemptCount = row.attemptCount ?: 0
            val maxAttempts = row.maxAttempts ?: DEFAULT_MAX_ATTEMPTS
            if (!terminal && attemptCount < maxAttempts) {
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
                if (target.path.isNullOrBlank()) {
                    base
                } else {
                    "$base${
                        target.path.trimStart('/').let { "/$it" }
                    }"
                }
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

    override suspend fun listScans(
        state: ScanState?,
        libraryId: LibraryId?,
        limit: Int,
        beforeRootJobId: JobId?,
    ): List<ScanSummaryRow> {
        // Roots: jobs whose id == root_job_id and stage == DISCOVER. We page
        // by created_at desc with id as a tiebreaker.
        var rootsQuery = db
            .selectFrom(JOB)
            .where(JOB.STAGE.eq(Stage.DISCOVER.name))
            .and(JOB.ID.eq(JOB.ROOT_JOB_ID))
        if (libraryId != null) {
            rootsQuery = rootsQuery.and(
                JOB.TARGET_PATH
                    .like("/${libraryId.value}/%")
                    .or(JOB.TARGET_PATH.eq("/${libraryId.value}")),
            )
        }
        if (beforeRootJobId != null) {
            rootsQuery = rootsQuery.and(JOB.ID.lt(beforeRootJobId.value.toInt()))
        }
        val roots = rootsQuery
            .orderBy(JOB.CREATED_AT.desc(), JOB.ID.desc())
            .limit(limit)
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
        val summaries = roots.map { aggregateScan(it) }
        return if (state == null) summaries else summaries.filter { it.state == state }
    }

    override suspend fun scanDetail(rootJobId: JobId): ScanDetailRow? {
        val rootRecord = db
            .selectFrom(JOB)
            .where(JOB.ID.eq(rootJobId.value.toInt()))
            .and(JOB.STAGE.eq(Stage.DISCOVER.name))
            .and(JOB.ID.eq(JOB.ROOT_JOB_ID))
            .fetchAsync()
            .await()
            .firstOrNull() ?: return null
        val root = rootRecord.toJobRow()
        val tasks = db
            .selectFrom(JOB)
            .where(JOB.ROOT_JOB_ID.eq(rootJobId.value.toInt()))
            .orderBy(JOB.CREATED_AT.asc(), JOB.ID.asc())
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
        val itemIds = tasks
            .filter { it.targetKind == TargetKind.MEDIA_LINK }
            .map { MediaLinkId(it.targetId) }
            .distinct()
        return ScanDetailRow(
            summary = aggregateScan(root, descendants = tasks),
            tasks = tasks,
            itemIds = itemIds,
        )
    }

    override suspend fun scanSummary(rootJobId: JobId): ScanSummaryRow? {
        val rootRecord = db
            .selectFrom(JOB)
            .where(JOB.ID.eq(rootJobId.value.toInt()))
            .and(JOB.STAGE.eq(Stage.DISCOVER.name))
            .and(JOB.ID.eq(JOB.ROOT_JOB_ID))
            .fetchAsync()
            .await()
            .firstOrNull() ?: return null
        return aggregateScanFromCounts(rootRecord.toJobRow())
    }

    override suspend fun scanTasksPage(
        rootJobId: JobId,
        limit: Int,
        beforeJobId: JobId?,
    ): List<JobRow> {
        var query = db
            .selectFrom(JOB)
            .where(JOB.ROOT_JOB_ID.eq(rootJobId.value.toInt()))
        if (beforeJobId != null) {
            query = query.and(JOB.ID.lt(beforeJobId.value.toInt()))
        }
        return query
            .orderBy(JOB.ID.desc())
            .limit(limit)
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
    }

    override suspend fun activeScansPerLibrary(): List<ScanSummaryRow> {
        // Roots that are themselves non-terminal OR that have any descendant
        // still in PENDING/RUNNING. A correlated EXISTS keeps this in one
        // statement.
        val activeDescendant = exists(
            db
                .selectOne()
                .from(JOB.`as`("d"))
                .where(field("d.root_job_id", Int::class.java).eq(JOB.ID))
                .and(
                    field("d.state", String::class.java).`in`(
                        JobState.PENDING.name,
                        JobState.RUNNING.name,
                    ),
                ),
        )
        val rootSelfActive = JOB.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name)
        val roots = db
            .selectFrom(JOB)
            .where(JOB.STAGE.eq(Stage.DISCOVER.name))
            .and(JOB.ID.eq(JOB.ROOT_JOB_ID))
            .and(rootSelfActive.or(activeDescendant))
            .orderBy(JOB.CREATED_AT.desc(), JOB.ID.desc())
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
        val summaries = roots.map { aggregateScan(it) }
        // Most-recent active scan per library wins.
        return summaries
            .filter { it.libraryId != null }
            .groupBy { it.libraryId!! }
            .values
            .map { perLib -> perLib.maxBy { it.startedAt } }
    }

    /**
     * SQL-aggregate variant of [aggregateScan]. Computes the same
     * [ScanSummaryRow] without loading every descendant row into memory:
     * counts and per-stage rollups come from `GROUP BY (state, stage)`,
     * and item counts from a small `(stage, state, target_kind)` group.
     * Used for live broadcast events where the per-emit cost matters.
     */
    private suspend fun aggregateScanFromCounts(root: JobRow): ScanSummaryRow {
        val rootIdInt = root.id.value.toInt()
        val libraryId = libraryIdFromTargetPath(root.targetPath)
        val libraryName = if (libraryId != null) {
            db
                .select(LIBRARY.NAME)
                .from(LIBRARY)
                .where(LIBRARY.ID.eq(libraryId))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1()
        } else {
            null
        }
        // (state, stage) histogram across the whole scan.
        val stageStateRows = db
            .select(JOB.STATE, JOB.STAGE, count())
            .from(JOB)
            .where(JOB.ROOT_JOB_ID.eq(rootIdInt))
            .groupBy(JOB.STATE, JOB.STAGE)
            .fetchAsync()
            .await()
        var pending = 0
        var running = 0
        var done = 0
        var failed = 0
        var cancelled = 0
        val perStageActive = LinkedHashMap<Stage, Int>()
        val perStageTotal = LinkedHashMap<Stage, Int>()
        val perStageDone = LinkedHashMap<Stage, Int>()
        val perStageRunning = LinkedHashMap<Stage, Int>()
        for (row in stageStateRows) {
            val state = JobState.valueOf(row.value1()!!)
            val stage = Stage.valueOf(row.value2()!!)
            val countValue = row.value3() ?: 0
            perStageTotal[stage] = (perStageTotal[stage] ?: 0) + countValue
            when (state) {
                JobState.PENDING -> {
                    pending += countValue
                }

                JobState.RUNNING -> {
                    running += countValue
                    perStageActive[stage] = (perStageActive[stage] ?: 0) + countValue
                    perStageRunning[stage] = (perStageRunning[stage] ?: 0) + countValue
                }

                JobState.DONE -> {
                    done += countValue
                    perStageDone[stage] = (perStageDone[stage] ?: 0) + countValue
                }

                JobState.FAILED -> {
                    failed += countValue
                    perStageDone[stage] = (perStageDone[stage] ?: 0) + countValue
                }

                JobState.CANCELLED -> {
                    cancelled += countValue
                    perStageDone[stage] = (perStageDone[stage] ?: 0) + countValue
                }
            }
        }
        val perStageProgress = perStageTotal.mapValues { (stage, total) ->
            StageProgress(
                total = total,
                done = perStageDone[stage] ?: 0,
                running = perStageRunning[stage] ?: 0,
            )
        }
        // Item rollups: distinct media-link target_id counts for the IDENTIFY
        // DONE bucket (added) and any FAILED state (failed).
        val itemsAdded = db
            .select(countDistinct(JOB.TARGET_ID))
            .from(JOB)
            .where(JOB.ROOT_JOB_ID.eq(rootIdInt))
            .and(JOB.TARGET_KIND.eq(TargetKind.MEDIA_LINK.name))
            .and(JOB.STAGE.eq(Stage.IDENTIFY.name))
            .and(JOB.STATE.eq(JobState.DONE.name))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1() ?: 0
        val itemsFailed = db
            .select(countDistinct(JOB.TARGET_ID))
            .from(JOB)
            .where(JOB.ROOT_JOB_ID.eq(rootIdInt))
            .and(JOB.TARGET_KIND.eq(TargetKind.MEDIA_LINK.name))
            .and(JOB.STATE.eq(JobState.FAILED.name))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1() ?: 0
        val totalDescendants = pending + running + done + failed + cancelled
        val terminalStates = setOf(JobState.DONE, JobState.FAILED, JobState.CANCELLED)
        val rootTerminal = root.state in terminalStates
        val anyActive = pending > 0 || running > 0 || !rootTerminal
        val state = when {
            anyActive -> ScanState.Running
            root.state == JobState.CANCELLED -> ScanState.Cancelled
            failed > 0 && done > 0 -> ScanState.Partial
            failed > 0 -> ScanState.Failed
            else -> ScanState.Completed
        }
        val completedAt = if (anyActive) {
            null
        } else {
            db
                .select(max(JOB.COMPLETED_AT))
                .from(JOB)
                .where(JOB.ROOT_JOB_ID.eq(rootIdInt))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1()
        }
        val dominantStage = perStageActive
            .filterKeys { it != Stage.DISCOVER }
            .maxByOrNull { it.value }
            ?.key
        return ScanSummaryRow(
            rootJobId = root.id,
            libraryId = libraryId,
            libraryName = libraryName,
            targetPath = root.targetPath,
            state = state,
            startedAt = root.createdAt,
            completedAt = completedAt,
            totalDescendants = totalDescendants,
            pendingCount = pending,
            runningCount = running,
            doneCount = done,
            failedCount = failed,
            cancelledCount = cancelled,
            perStageActiveCounts = perStageActive,
            perStageProgress = perStageProgress,
            discoveryComplete = rootTerminal,
            dominantStage = dominantStage,
            itemsAdded = itemsAdded,
            itemsFailed = itemsFailed,
            itemsSkipped = 0,
        )
    }

    /**
     * Aggregate a scan's descendants into a [ScanSummaryRow]. Pass [descendants]
     * if the caller has already fetched them; otherwise we issue one extra
     * query to load them.
     */
    private suspend fun aggregateScan(
        root: JobRow,
        descendants: List<JobRow>? = null,
    ): ScanSummaryRow {
        val all = descendants ?: db
            .selectFrom(JOB)
            .where(JOB.ROOT_JOB_ID.eq(root.id.value.toInt()))
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
        val libraryId = libraryIdFromTargetPath(root.targetPath)
        val libraryName = if (libraryId != null) {
            db
                .select(LIBRARY.NAME)
                .from(LIBRARY)
                .where(LIBRARY.ID.eq(libraryId))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1()
        } else {
            null
        }
        val pending = all.count { it.state == JobState.PENDING }
        val running = all.count { it.state == JobState.RUNNING }
        val done = all.count { it.state == JobState.DONE }
        val failed = all.count { it.state == JobState.FAILED }
        val cancelled = all.count { it.state == JobState.CANCELLED }
        val perStageActive = all
            .filter { it.state == JobState.RUNNING }
            .groupBy { it.stage }
            .mapValues { it.value.size }
        val perStageProgress = all
            .groupBy { it.stage }
            .mapValues { (_, rows) ->
                StageProgress(
                    total = rows.size,
                    done = rows.count {
                        it.state == JobState.DONE ||
                            it.state == JobState.FAILED ||
                            it.state == JobState.CANCELLED
                    },
                    running = rows.count { it.state == JobState.RUNNING },
                )
            }
        val dominantStage = perStageActive
            .filterKeys { it != Stage.DISCOVER }
            .maxByOrNull { it.value }
            ?.key
        val itemTargets = all.filter { it.targetKind == TargetKind.MEDIA_LINK }
        val itemsAdded = itemTargets
            .filter { it.stage == Stage.IDENTIFY && it.state == JobState.DONE }
            .map { it.targetId }
            .distinct()
            .size
        val itemsFailed = itemTargets
            .filter { it.state == JobState.FAILED }
            .map { it.targetId }
            .distinct()
            .size
        val terminalStates = setOf(JobState.DONE, JobState.FAILED, JobState.CANCELLED)
        val rootTerminal = root.state in terminalStates
        val anyActive = pending > 0 || running > 0 || !rootTerminal
        val state = when {
            anyActive -> ScanState.Running
            root.state == JobState.CANCELLED -> ScanState.Cancelled
            failed > 0 && done > 0 -> ScanState.Partial
            failed > 0 -> ScanState.Failed
            else -> ScanState.Completed
        }
        val completedAt = if (anyActive) {
            null
        } else {
            (all + root).mapNotNull { it.completedAt }.maxOrNull()
        }
        return ScanSummaryRow(
            rootJobId = root.id,
            libraryId = libraryId,
            libraryName = libraryName,
            targetPath = root.targetPath,
            state = state,
            startedAt = root.createdAt,
            completedAt = completedAt,
            totalDescendants = all.size,
            pendingCount = pending,
            runningCount = running,
            doneCount = done,
            failedCount = failed,
            cancelledCount = cancelled,
            perStageActiveCounts = perStageActive,
            perStageProgress = perStageProgress,
            discoveryComplete = rootTerminal,
            dominantStage = dominantStage,
            itemsAdded = itemsAdded,
            itemsFailed = itemsFailed,
            itemsSkipped = 0,
        )
    }

    /**
     * Pull the library segment from a job's target_path. Conventionally the
     * first segment is the library id; metadata-rooted paths (`/metadata/…`)
     * have no library and return null.
     */
    private fun libraryIdFromTargetPath(targetPath: String): LibraryId? {
        val first =
            targetPath.trim('/').substringBefore('/').takeIf { it.isNotBlank() } ?: return null
        if (first == "metadata") return null
        return LibraryId(first)
    }

    override suspend fun listItems(
        libraryId: LibraryId?,
        state: LifecycleState?,
        limit: Int,
        beforeUpdatedAt: Long?,
        beforeMediaLinkId: MediaLinkId?,
        verbState: anystream.models.api.ItemVerbState?,
        directoryId: anystream.models.DirectoryId?,
    ): List<ItemSummaryRow> {
        var query = db
            .select(
                MEDIA_LINK.ID,
                MEDIA_LINK.DIRECTORY_ID,
                MEDIA_LINK.FILE_PATH,
                MEDIA_LINK.LIFECYCLE_STATE,
                MEDIA_LINK.LIFECYCLE_ERROR,
                MEDIA_LINK.LIFECYCLE_UPDATED_AT,
                MEDIA_LINK.METADATA_ID,
                METADATA.TITLE,
                DIRECTORY.LIBRARY_ID,
            ).from(MEDIA_LINK)
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .leftJoin(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(MEDIA_LINK.ID.isNotNull)
        if (libraryId != null) {
            query = query.and(DIRECTORY.LIBRARY_ID.eq(libraryId))
        }
        if (state != null) {
            query = query.and(MEDIA_LINK.LIFECYCLE_STATE.eq(state.name))
        }
        if (directoryId != null) {
            val directory = libraryDao.fetchDirectory(directoryId) ?: return emptyList()
            query = query
                .and(DIRECTORY.LIBRARY_ID.eq(directory.libraryId))
                .and(MEDIA_LINK.FILE_PATH.startsWith(directory.filePath.trimEnd('/') + "/"))
        }
        val broken = MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.FAILED.name)
        val healthy = MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.READY.name)
        val unmatched = MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.SCANNED.name).and(MEDIA_LINK.METADATA_ID.isNull)
        when (verbState) {
            anystream.models.api.ItemVerbState.BROKEN -> query = query.and(broken)
            anystream.models.api.ItemVerbState.HEALTHY -> query = query.and(healthy)
            anystream.models.api.ItemVerbState.UNMATCHED -> query = query.and(unmatched)
            anystream.models.api.ItemVerbState.IN_FLIGHT -> query = query.and(broken.or(healthy).or(unmatched).not())
            null -> Unit
        }
        if (beforeUpdatedAt != null) {
            var older = MEDIA_LINK.LIFECYCLE_UPDATED_AT.lt(beforeUpdatedAt)
            if (beforeMediaLinkId != null) {
                older = older.or(MEDIA_LINK.LIFECYCLE_UPDATED_AT.eq(beforeUpdatedAt).and(MEDIA_LINK.ID.lt(beforeMediaLinkId)))
            }
            query = query.and(older)
        }
        return query
            .orderBy(MEDIA_LINK.LIFECYCLE_UPDATED_AT.desc(), MEDIA_LINK.ID.desc())
            .limit(limit)
            .fetchAsync()
            .await()
            .mapNotNull { row ->
                val rawState = row.value4() ?: return@mapNotNull null
                val lifecycleState = runCatching { LifecycleState.valueOf(rawState) }.getOrNull()
                    ?: return@mapNotNull null
                ItemSummaryRow(
                    mediaLinkId = row.value1()!!,
                    libraryId = row.value9(),
                    filePath = row.value3() ?: "",
                    lifecycleState = lifecycleState,
                    lifecycleError = row.value5(),
                    lifecycleUpdatedAt = row.value6() ?: 0L,
                    metadataId = row.value7(),
                    metadataTitle = row.value8(),
                )
            }
    }

    override suspend fun findItemSummary(mediaLinkId: MediaLinkId): ItemSummaryRow? {
        val record = db
            .select(
                MEDIA_LINK.ID,
                MEDIA_LINK.DIRECTORY_ID,
                MEDIA_LINK.FILE_PATH,
                MEDIA_LINK.LIFECYCLE_STATE,
                MEDIA_LINK.LIFECYCLE_ERROR,
                MEDIA_LINK.LIFECYCLE_UPDATED_AT,
                MEDIA_LINK.METADATA_ID,
                METADATA.TITLE,
                DIRECTORY.LIBRARY_ID,
            ).from(MEDIA_LINK)
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .leftJoin(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(MEDIA_LINK.ID.eq(mediaLinkId))
            .fetchAsync()
            .await()
            .firstOrNull() ?: return null
        val rawState = record.value4() ?: return null
        val lifecycleState = runCatching { LifecycleState.valueOf(rawState) }.getOrNull() ?: return null
        return ItemSummaryRow(
            mediaLinkId = record.value1()!!,
            libraryId = record.value9(),
            filePath = record.value3() ?: "",
            lifecycleState = lifecycleState,
            lifecycleError = record.value5(),
            lifecycleUpdatedAt = record.value6() ?: 0L,
            metadataId = record.value7(),
            metadataTitle = record.value8(),
        )
    }

    override suspend fun itemDetail(mediaLinkId: MediaLinkId): ItemDetailRow? {
        val summary = findItemSummary(mediaLinkId) ?: return null
        // Derived timeline: every job_log row for jobs targeting this media
        // link, ordered ascending. Stage comes from the parent job.
        val timeline = db
            .select(JOB_LOG.AT, JOB_LOG.EVENT, JOB_LOG.DETAIL, JOB_LOG.JOB_ID, JOB.STAGE)
            .from(JOB_LOG)
            .join(JOB)
            .on(JOB.ID.eq(JOB_LOG.JOB_ID))
            .where(JOB.TARGET_KIND.eq(TargetKind.MEDIA_LINK.name))
            .and(JOB.TARGET_ID.eq(mediaLinkId.value))
            .orderBy(JOB_LOG.AT.asc(), JOB_LOG.ID.asc())
            .fetchAsync()
            .await()
            .mapNotNull { row ->
                val stage = runCatching { Stage.valueOf(row.value5()!!) }.getOrNull()
                    ?: return@mapNotNull null
                ItemTimelineEntryRow(
                    at = row.value1()!!,
                    stage = stage,
                    event = row.value2()!!,
                    detail = row.value3(),
                    jobId = JobId(row.value4()!!.toLong()),
                )
            }
        return ItemDetailRow(summary = summary, timeline = timeline)
    }

    override suspend fun listOperations(
        libraryId: LibraryId?,
        directoryId: DirectoryId?,
        kind: OperationKind?,
        status: ScanState?,
        limit: Int,
        beforeJobId: JobId?,
    ): List<OperationSummaryRow> {
        var query = db
            .selectFrom(JOB)
            .where(JOB.ID.eq(JOB.ROOT_JOB_ID))
        if (libraryId != null) query = query.and(JOB.LIBRARY_ID.eq(libraryId))
        if (directoryId != null) query = query.and(JOB.DIRECTORY_ID.eq(directoryId))
        if (kind != null) {
            val stages = STAGES_FOR_KIND[kind]
            if (stages != null) {
                query = query.and(JOB.STAGE.`in`(stages.map { it.name }))
            }
        }
        if (beforeJobId != null) {
            val cursor = get(beforeJobId) ?: return emptyList()
            query = query.and(
                JOB.CREATED_AT.lt(cursor.createdAt).or(
                    JOB.CREATED_AT.eq(cursor.createdAt).and(JOB.ID.lt(beforeJobId.value.toInt())),
                ),
            )
        }
        if (status != null) {
            val task = JOB.`as`("operation_task")

            fun hasState(vararg states: JobState) =
                exists(
                    db
                        .selectOne()
                        .from(task)
                        .where(task.ROOT_JOB_ID.eq(JOB.ID))
                        .and(task.STATE.`in`(states.map { it.name })),
                )
            val active = JOB.STATE
                .notIn(JobState.DONE.name, JobState.FAILED.name, JobState.CANCELLED.name)
                .or(hasState(JobState.PENDING, JobState.RUNNING))
            val cancelled = JOB.STATE.eq(JobState.CANCELLED.name)
            val failed = hasState(JobState.FAILED)
            val done = hasState(JobState.DONE)
            val terminal = active.not()
            query = query.and(
                when (status) {
                    ScanState.Running -> active
                    ScanState.Cancelled -> terminal.and(cancelled)
                    ScanState.Partial -> terminal.and(cancelled.not()).and(failed).and(done)
                    ScanState.Failed -> terminal.and(cancelled.not()).and(failed).and(done.not())
                    ScanState.Completed -> terminal.and(cancelled.not()).and(failed.not())
                },
            )
        }

        val roots = query
            .orderBy(JOB.CREATED_AT.desc(), JOB.ID.desc())
            .limit(limit)
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
        return roots.map { aggregateOperationFromCounts(it) }
    }

    override suspend fun operationDetail(rootJobId: JobId): OperationDetailRow? {
        val rootRecord = db
            .selectFrom(JOB)
            .where(JOB.ID.eq(rootJobId.value.toInt()))
            .and(JOB.ID.eq(JOB.ROOT_JOB_ID))
            .fetchAsync()
            .await()
            .firstOrNull() ?: return null
        val root = rootRecord.toJobRow()
        val tasks = db
            .selectFrom(JOB)
            .where(JOB.ROOT_JOB_ID.eq(rootJobId.value.toInt()))
            .orderBy(JOB.CREATED_AT.asc(), JOB.ID.asc())
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
        val itemIds = tasks
            .filter { it.targetKind == TargetKind.MEDIA_LINK }
            .map { MediaLinkId(it.targetId) }
            .distinct()
        return OperationDetailRow(
            summary = aggregateOperationFromCounts(root),
            tasks = tasks,
            itemIds = itemIds,
        )
    }

    override suspend fun operationSummary(rootJobId: JobId): OperationSummaryRow? {
        val rootRecord = db
            .selectFrom(JOB)
            .where(JOB.ID.eq(rootJobId.value.toInt()))
            .and(JOB.ID.eq(JOB.ROOT_JOB_ID))
            .fetchAsync()
            .await()
            .firstOrNull() ?: return null
        return aggregateOperationFromCounts(rootRecord.toJobRow())
    }

    /**
     * Generalised operation rollup. Mirrors the per-scan aggregator but
     * scopes off the root row's library / directory and derives kind from
     * the root's stage so non-DISCOVER operations land in the same shape.
     */
    private suspend fun aggregateOperationFromCounts(root: JobRow): OperationSummaryRow {
        val rootIdInt = root.id.value.toInt()
        val libraryName = db
            .select(LIBRARY.NAME)
            .from(LIBRARY)
            .where(LIBRARY.ID.eq(root.libraryId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()
        val stageStateRows = db
            .select(JOB.STATE, JOB.STAGE, count())
            .from(JOB)
            .where(JOB.ROOT_JOB_ID.eq(rootIdInt))
            .groupBy(JOB.STATE, JOB.STAGE)
            .fetchAsync()
            .await()

        var pending = 0
        var running = 0
        var done = 0
        var failed = 0
        var cancelled = 0
        val perStageRunning = LinkedHashMap<Stage, Int>()
        val perStageTotal = LinkedHashMap<Stage, Int>()
        val perStageDone = LinkedHashMap<Stage, Int>()
        for (row in stageStateRows) {
            val state = JobState.valueOf(row.value1()!!)
            val stage = Stage.valueOf(row.value2()!!)
            val countValue = row.value3() ?: 0
            perStageTotal[stage] = (perStageTotal[stage] ?: 0) + countValue
            when (state) {
                JobState.PENDING -> {
                    pending += countValue
                }

                JobState.RUNNING -> {
                    running += countValue
                    perStageRunning[stage] = (perStageRunning[stage] ?: 0) + countValue
                }

                JobState.DONE -> {
                    done += countValue
                    perStageDone[stage] = (perStageDone[stage] ?: 0) + countValue
                }

                JobState.FAILED -> {
                    failed += countValue
                    perStageDone[stage] = (perStageDone[stage] ?: 0) + countValue
                }

                JobState.CANCELLED -> {
                    cancelled += countValue
                    perStageDone[stage] = (perStageDone[stage] ?: 0) + countValue
                }
            }
        }
        val perStageProgress = perStageTotal.mapValues { (stage, total) ->
            StageProgress(
                total = total,
                done = perStageDone[stage] ?: 0,
                running = perStageRunning[stage] ?: 0,
            )
        }
        val itemsAdded = db
            .select(countDistinct(JOB.TARGET_ID))
            .from(JOB)
            .where(JOB.ROOT_JOB_ID.eq(rootIdInt))
            .and(JOB.TARGET_KIND.eq(TargetKind.MEDIA_LINK.name))
            .and(JOB.STAGE.eq(Stage.IDENTIFY.name))
            .and(JOB.STATE.eq(JobState.DONE.name))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1() ?: 0
        val itemsFailed = db
            .select(countDistinct(JOB.TARGET_ID))
            .from(JOB)
            .where(JOB.ROOT_JOB_ID.eq(rootIdInt))
            .and(JOB.TARGET_KIND.eq(TargetKind.MEDIA_LINK.name))
            .and(JOB.STATE.eq(JobState.FAILED.name))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1() ?: 0
        val totalDescendants = pending + running + done + failed + cancelled
        val terminal = setOf(JobState.DONE, JobState.FAILED, JobState.CANCELLED)
        val rootTerminal = root.state in terminal
        val anyActive = pending > 0 || running > 0 || !rootTerminal
        val state = when {
            anyActive -> ScanState.Running
            root.state == JobState.CANCELLED -> ScanState.Cancelled
            failed > 0 && done > 0 -> ScanState.Partial
            failed > 0 -> ScanState.Failed
            else -> ScanState.Completed
        }
        val completedAt = if (anyActive) {
            null
        } else {
            db
                .select(max(JOB.COMPLETED_AT))
                .from(JOB)
                .where(JOB.ROOT_JOB_ID.eq(rootIdInt))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1()
        }
        val dominantStage = perStageRunning
            .filterKeys { it != Stage.DISCOVER }
            .maxByOrNull { it.value }
            ?.key
        return OperationSummaryRow(
            rootJobId = root.id,
            kind = root.stage.toOperationKind(),
            trigger = root.trigger,
            libraryId = root.libraryId,
            libraryName = libraryName,
            directoryId = root.directoryId,
            targetPath = root.targetPath,
            state = state,
            startedAt = root.createdAt,
            completedAt = completedAt,
            totalDescendants = totalDescendants,
            pendingCount = pending,
            runningCount = running,
            doneCount = done,
            failedCount = failed,
            cancelledCount = cancelled,
            perStageProgress = perStageProgress,
            dominantStage = dominantStage,
            itemsAdded = itemsAdded,
            itemsFailed = itemsFailed,
            itemsSkipped = 0,
            lastError = root.lastError,
        )
    }

    override suspend fun folderActivity(
        libraryId: LibraryId,
        directoryId: DirectoryId,
    ): FolderActivitySnapshot? {
        val rows = db
            .select(JOB.STATE, JOB.STAGE, count(), max(JOB.UPDATED_AT))
            .from(JOB)
            .where(JOB.LIBRARY_ID.eq(libraryId))
            .and(JOB.DIRECTORY_ID.eq(directoryId))
            .groupBy(JOB.STATE, JOB.STAGE)
            .fetchAsync()
            .await()
        // Even with no jobs, the directory is a real folder with media-link
        // rollups worth surfacing. Skip only when the directory itself doesn't
        // exist.
        val directory = libraryDao.fetchDirectory(directoryId) ?: return null
        return aggregateFolderActivity(libraryId, directoryId, rows, directory.filePath)
    }

    override suspend fun activeFolderActivity(): List<FolderActivitySnapshot> {
        val activeFolders = db
            .selectDistinct(JOB.LIBRARY_ID, JOB.DIRECTORY_ID)
            .from(JOB)
            .where(JOB.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name))
            .fetchAsync()
            .await()
            .mapNotNull { row ->
                val lib = row.value1() ?: return@mapNotNull null
                val dir = row.value2() ?: return@mapNotNull null
                lib to dir
            }
        return activeFolders.mapNotNull { (lib, dir) -> folderActivity(lib, dir) }
    }

    private suspend fun aggregateFolderActivity(
        libraryId: LibraryId,
        directoryId: DirectoryId,
        rows: List<org.jooq.Record4<String?, String?, Int?, Long?>>,
        folderPath: String,
    ): FolderActivitySnapshot {
        var pending = 0
        var running = 0
        var done = 0
        var failed = 0
        var cancelled = 0
        var lastActivityAt = 0L
        val perStageTotal = LinkedHashMap<Stage, Int>()
        val perStageDone = LinkedHashMap<Stage, Int>()
        val perStageRunning = LinkedHashMap<Stage, Int>()
        for (row in rows) {
            val state = JobState.valueOf(row.value1()!!)
            val stage = Stage.valueOf(row.value2()!!)
            val countValue = row.value3() ?: 0
            val updated = row.value4() ?: 0L
            if (updated > lastActivityAt) lastActivityAt = updated
            perStageTotal[stage] = (perStageTotal[stage] ?: 0) + countValue
            when (state) {
                JobState.PENDING -> {
                    pending += countValue
                }

                JobState.RUNNING -> {
                    running += countValue
                    perStageRunning[stage] = (perStageRunning[stage] ?: 0) + countValue
                }

                JobState.DONE -> {
                    done += countValue
                    perStageDone[stage] = (perStageDone[stage] ?: 0) + countValue
                }

                JobState.FAILED -> {
                    failed += countValue
                    perStageDone[stage] = (perStageDone[stage] ?: 0) + countValue
                }

                JobState.CANCELLED -> {
                    cancelled += countValue
                    perStageDone[stage] = (perStageDone[stage] ?: 0) + countValue
                }
            }
        }
        val perStageProgress = perStageTotal.mapValues { (stage, total) ->
            StageProgress(
                total = total,
                done = perStageDone[stage] ?: 0,
                running = perStageRunning[stage] ?: 0,
            )
        }
        val dominantStage = perStageRunning.maxByOrNull { it.value }?.key
        val total = pending + running + done + failed + cancelled
        val itemCounts = mediaLinkDao.countsByBasePath(folderPath)
        val lastScanCompletedAt: Long? = db
            .select(max(JOB.COMPLETED_AT))
            .from(JOB)
            .where(JOB.LIBRARY_ID.eq(libraryId))
            .and(JOB.DIRECTORY_ID.eq(directoryId))
            .and(JOB.STAGE.eq(Stage.DISCOVER.name))
            .and(JOB.ID.eq(JOB.ROOT_JOB_ID))
            .and(JOB.STATE.`in`(JobState.DONE.name, JobState.FAILED.name, JobState.CANCELLED.name))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()
        return FolderActivitySnapshot(
            libraryId = libraryId,
            directoryId = directoryId,
            totalJobs = total,
            pendingCount = pending,
            runningCount = running,
            doneCount = done,
            failedCount = failed,
            cancelledCount = cancelled,
            perStageProgress = perStageProgress,
            dominantStage = dominantStage,
            active = pending > 0 || running > 0,
            lastActivityAt = lastActivityAt,
            itemsCount = itemCounts.total,
            unmatchedCount = itemCounts.unmatched,
            brokenCount = itemCounts.broken,
            lastScanCompletedAt = lastScanCompletedAt,
        )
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
            // jOOQ marks these nullable because the column carries a DEFAULT,
            // but the schema is NOT NULL and every writer populates them.
            libraryId = libraryId!!,
            directoryId = directoryId!!,
            trigger = runCatching { JobTrigger.valueOf(trigger!!) }.getOrDefault(JobTrigger.AUTO),
            payload = payload,
            state = JobState.valueOf(state),
            parentJobId = parentJobId?.let { JobId(it.toLong()) },
            rootJobId = rootJobId?.let { JobId(it.toLong()) },
            priority = priority ?: DEFAULT_JOB_PRIORITY,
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

        /** Stages that count as the "root" of each user-visible operation kind. */
        private val STAGES_FOR_KIND: Map<OperationKind, List<Stage>> = mapOf(
            OperationKind.SCAN to listOf(Stage.DISCOVER),
            OperationKind.REFRESH_METADATA to listOf(Stage.REFRESH_METADATA),
            OperationKind.REFETCH_IMAGES to listOf(Stage.FETCH_IMAGE),
            OperationKind.IDENTIFY to listOf(Stage.IDENTIFY),
            OperationKind.OTHER to listOf(Stage.ANALYZE, Stage.ENRICH),
        )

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
