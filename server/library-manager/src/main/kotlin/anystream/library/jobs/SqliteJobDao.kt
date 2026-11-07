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
import anystream.db.hasProblem
import anystream.db.isBroken
import anystream.db.isUnmatched
import anystream.db.tables.records.JobRecord
import anystream.db.tables.records.MediaLinkProblemRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.JOB
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_CHANGE
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.SETTING
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.db.util.intoType
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.ItemChangeKind
import anystream.models.Job
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.UserId
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
import org.jooq.impl.DSL.select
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

    private val runReader = LibraryRunStore(db)

    private val changes = MutableSharedFlow<ActivityTouched>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val activityChanges: Flow<ActivityTouched> = changes.asSharedFlow()

    private suspend fun <T> transaction(block: suspend JobTransaction.() -> T): T {
        var touched: ActivityTouched? = null
        val result = db.transactionCoroutine { configuration ->
            val scope = JobTransaction(configuration.dsl())
            scope.block().also { touched = ActivityTouched(scope.touchedRuns.toSet(), scope.touchedFiles.toSet()) }
        }
        touched?.takeIf { it.runs.isNotEmpty() || it.files.isNotEmpty() }?.let { changes.emit(it) }
        return result
    }

    private inner class JobTransaction(
        val tx: DSLContext,
    ) {
        val runs = LibraryRunStore(tx)
        val touchedRuns = mutableSetOf<JobId>()
        val touchedFiles = mutableSetOf<MediaLinkId>()

        suspend fun job(id: JobId): JobRow? =
            tx
                .selectFrom(JOB)
                .where(JOB.ID.eq(id.value.toInt()))
                .awaitFirstOrNull()
                ?.toJobRow()

        suspend fun setState(
            job: JobRow,
            to: JobState,
            now: Long,
            error: String? = job.lastError,
        ) {
            tx
                .update(JOB)
                .set(JOB.STATE, to.name)
                .set(JOB.UPDATED_AT, now)
                .set(JOB.COMPLETED_AT, now.takeIf { to.terminal })
                .set(JOB.LAST_ERROR, error)
                .where(JOB.ID.eq(job.id.value.toInt()))
                .awaitFirstOrNull()
            count(job, to)
        }

        suspend fun count(
            job: JobRow,
            to: JobState,
        ) {
            runs.countJob(job.runId, job.stage, job.state, to)
            touchedRuns += job.runId
        }

        suspend fun filesOf(job: JobRow): List<MediaLinkId> =
            when (job.targetKind) {
                TargetKind.MEDIA_LINK -> {
                    listOf(MediaLinkId(job.targetId))
                }

                TargetKind.METADATA -> {
                    val metadataId = tx
                        .select(METADATA.ID)
                        .from(METADATA)
                        .where(METADATA.ID.eq(MetadataId(job.targetId)).or(METADATA.REMOTE_ID.eq(job.targetId)))
                        .awaitFirstOrNull()
                        ?.value1() ?: return emptyList()
                    val children = select(METADATA.ID).from(METADATA).where(METADATA.PARENT_ID.eq(metadataId))
                    tx
                        .select(MEDIA_LINK.ID)
                        .from(MEDIA_LINK)
                        .where(
                            MEDIA_LINK.METADATA_ID
                                .eq(metadataId)
                                .or(MEDIA_LINK.ROOT_METADATA_ID.eq(metadataId))
                                .or(MEDIA_LINK.METADATA_ID.`in`(children)),
                        ).and(MEDIA_LINK.DESCRIPTOR.`in`(Descriptor.VIDEO, Descriptor.AUDIO))
                        .fetchAsync()
                        .await()
                        .map { it.value1()!! }
                }

                else -> {
                    emptyList()
                }
            }

        suspend fun succeeded(
            job: JobRow,
            result: JobResult,
            now: Long,
        ) {
            val actor = runs.actor(job.runId)
            val target = problemTarget(job)
            for (file in filesOf(job)) {
                touchedFiles += file
                val cleared = runs.clearProblem(file, job.stage, target)
                val change = result.change
                    ?: ItemChange(ItemChangeKind.RESOLVED).takeIf { cleared && result.problem == null }
                if (change != null && change.kind in MATCH_CHANGES) runs.clearProblem(file, Stage.IDENTIFY, null)
                result.problem?.let { runs.raiseProblem(file, job.stage, it.target ?: target, it, null, actor, now) }
                if (change != null) {
                    runs.recordChange(file, change, actor, now)
                    runs.markChanged(job.runId, file)
                }
            }
        }

        suspend fun failed(
            job: JobRow,
            problem: JobProblem,
            retryAt: Long?,
            now: Long,
        ) {
            val actor = runs.actor(job.runId)
            val target = problemTarget(job)
            for (file in filesOf(job)) {
                touchedFiles += file
                runs.raiseProblem(file, job.stage, problem.target ?: target, problem, retryAt, actor, now)
                if (retryAt == null && job.targetKind == TargetKind.MEDIA_LINK && problem.code.blocking) {
                    anystream.db.MediaLinkDao(tx).setLifecycleState(file, LifecycleState.FAILED)
                }
            }
            if (retryAt == null) runs.recordLastProblem(job.runId, problem)
        }

        /** Fails work held under [parent]; files waiting on another file's job keep only that file's problem. */
        suspend fun failDependents(
            parent: JobRow,
            problem: JobProblem?,
            now: Long,
        ) {
            val children = tx
                .selectFrom(JOB)
                .where(JOB.PARENT_JOB_ID.eq(parent.id.value.toInt()))
                .and(JOB.STATE.eq(JobState.PENDING.name))
                .fetchAsync()
                .await()
                .map { it.toJobRow() }
            for (child in children) {
                val sameFile = parent.targetKind == TargetKind.MEDIA_LINK && parent.targetId == child.targetId
                val inherited = when {
                    sameFile -> null
                    problem?.code == ProblemCode.PROVIDER_UNAVAILABLE -> problem.copy(target = null)
                    else -> JobProblem(ProblemCode.DEPENDENCY_FAILED, problem?.message ?: DEPENDENCY_CANCELLED)
                }
                setState(child, JobState.FAILED, now, error = inherited?.message ?: problem?.message ?: DEPENDENCY_CANCELLED)
                val failedChild = child.copy(state = JobState.FAILED)
                if (inherited != null) failed(failedChild, inherited, null, now)
                failDependents(failedChild, inherited ?: problem, now)
                finish(failedChild, now)
            }
        }

        suspend fun finish(
            job: JobRow,
            now: Long,
        ) {
            if (job.targetKind == TargetKind.MEDIA_LINK) {
                runs.finishFile(job.runId, MediaLinkId(job.targetId), cancelled = job.state == JobState.CANCELLED)
            }
            runs.checkSettle(job.runId, now)
            touchedRuns += job.runId
        }
    }

    override suspend fun reconcileRuns(now: Long) =
        transaction {
            val orphanedParents = tx
                .selectDistinct(JOB.PARENT_JOB_ID)
                .from(JOB)
                .where(JOB.STATE.eq(JobState.PENDING.name))
                .and(
                    JOB.PARENT_JOB_ID.`in`(
                        select(JOB.ID).from(JOB).where(JOB.STATE.`in`(JobState.FAILED.name, JobState.CANCELLED.name)),
                    ),
                ).fetchAsync()
                .await()
                .mapNotNull { it.value1() }
            orphanedParents.forEach { id -> job(JobId(id.toLong()))?.let { failDependents(it, null, now) } }
            runs.unsettledRuns().forEach { run ->
                runs.rebuild(run, now)
                touchedRuns += run
            }
            runs.compact()
        }

    override suspend fun recordScanFiles(
        rootJobId: JobId,
        before: List<MediaLinkId>,
        current: List<MediaLinkId>,
    ) = transaction {
        val existing = before.toSet()
        for (file in current) {
            runs.addFile(rootJobId, file)
            if (file in existing) runs.finishFile(rootJobId, file)
        }
        for (file in existing - current.toSet()) runs.recordRemoved(rootJobId, file)
        touchedRuns += rootJobId
    }

    override suspend fun cancelRun(
        rootJobId: JobId,
        now: Long,
    ): Int =
        transaction {
            runs.requestCancel(rootJobId)
            val active = tx
                .selectFrom(JOB)
                .where(JOB.ROOT_JOB_ID.eq(rootJobId.value.toInt()))
                .and(JOB.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name))
                .fetchAsync()
                .await()
                .map { it.toJobRow() }
            val cancelled = mutableListOf<JobRow>()
            for (job in active) {
                tx
                    .update(JOB)
                    .set(JOB.SHOULD_CANCEL, 1)
                    .set(JOB.UPDATED_AT, now)
                    .where(JOB.ID.eq(job.id.value.toInt()))
                    .awaitFirstOrNull()
                if (job.state == JobState.PENDING) {
                    setState(job, JobState.CANCELLED, now)
                    cancelled += job.copy(state = JobState.CANCELLED)
                }
            }
            cancelled.forEach {
                failDependents(it, null, now)
                finish(it, now)
            }
            runs.checkSettle(rootJobId, now)
            touchedRuns += rootJobId
            active.size
        }

    override suspend fun enqueue(row: NewJobRow): JobId {
        return transaction {
            val allocated = tx
                .resultQuery("UPDATE job_sequence SET next_id = next_id + 1 WHERE id = 1 RETURNING next_id - 1 AS id")
                .fetchAsync()
                .await()
                .single()
                .get("id", Int::class.java)
            val cancelled = row.rootJobId?.let { runs.isCancelRequested(it) } == true
            val state = if (cancelled) JobState.CANCELLED else JobState.PENDING
            val record = JobRecord(
                id = allocated,
                stage = row.stage.name,
                targetKind = row.targetKind.name,
                targetId = row.targetId,
                targetPath = row.targetPath,
                libraryId = row.libraryId,
                directoryId = row.directoryId,
                trigger = row.trigger.name,
                payload = row.payload,
                state = state.name,
                parentJobId = row.parentJobId?.value?.toInt(),
                rootJobId = row.rootJobId?.value?.toInt() ?: allocated,
                priority = row.priority,
                shouldCancel = if (cancelled) 1 else 0,
                attemptCount = 0,
                maxAttempts = row.maxAttempts,
                nextAttemptAt = row.nextAttemptAt,
                claimedAt = null,
                claimedBy = null,
                lastError = null,
                createdAt = row.nextAttemptAt,
                updatedAt = row.nextAttemptAt,
                completedAt = row.nextAttemptAt.takeIf { cancelled },
            )
            tx
                .insertInto(JOB)
                .set(record)
                .awaitFirstOrNull()
            val id = JobId(allocated.toLong())
            val runId = row.rootJobId ?: id
            if (row.rootJobId == null) runs.createRun(id, row)
            runs.countJob(runId, row.stage, null, state)
            touchedRuns += runId
            if (row.targetKind == TargetKind.MEDIA_LINK) runs.addFile(runId, MediaLinkId(row.targetId))
            if (cancelled) {
                job(id)?.let { finish(it, row.nextAttemptAt) }
            }
            if (row.rootJobId == null) runs.compact()
            id
        }
    }

    override suspend fun claim(
        stage: Stage,
        claimedBy: String,
        now: Long,
        scanInflightCap: Int,
    ): ClaimedJob? {
        // HOLD policy enforcement: rows with a non-null parent_job_id are
        // skipped until the parent reaches DONE.
        val parentDone = exists(
            db
                .selectOne()
                .from(JOB.`as`("p"))
                .where(field("p.id", Int::class.java).eq(JOB.PARENT_JOB_ID))
                .and(field("p.state", String::class.java).eq(JobState.DONE.name)),
        )
        // Per-scan in-flight cap: skip a candidate whose scan already has the
        // cap-many RUNNING jobs across all stages.
        val applyCap = scanInflightCap < Int.MAX_VALUE
        repeat(MAX_CLAIM_RETRIES) {
            val claimed: JobRow? = transaction {
                var query = tx
                    .select(JOB.ID, JOB.ATTEMPT_COUNT)
                    .from(JOB)
                    .where(JOB.STATE.eq(JobState.PENDING.name))
                    .and(JOB.STAGE.eq(stage.name))
                    .and(JOB.NEXT_ATTEMPT_AT.le(now))
                    .and(JOB.PARENT_JOB_ID.isNull.or(parentDone))
                if (applyCap) {
                    val runningCountForRoot = tx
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
                    .awaitFirstOrNull() ?: return@transaction null

                val id = candidate.value1()!!
                val updated = tx
                    .update(JOB)
                    .set(JOB.STATE, JobState.RUNNING.name)
                    .set(JOB.CLAIMED_AT, now)
                    .set(JOB.CLAIMED_BY, claimedBy)
                    .set(JOB.ATTEMPT_COUNT, JOB.ATTEMPT_COUNT.plus(1))
                    .set(JOB.UPDATED_AT, now)
                    .where(JOB.ID.eq(id))
                    .and(JOB.STATE.eq(JobState.PENDING.name))
                    .awaitFirstOrNull() ?: 0

                if (updated == 0) return@transaction null

                val row = job(JobId(id.toLong()))!!
                count(row.copy(state = JobState.PENDING), JobState.RUNNING)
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
        result: JobResult,
    ) {
        transaction {
            val job = job(jobId)?.takeUnless { it.state.terminal } ?: return@transaction
            val to = if (job.shouldCancel) JobState.CANCELLED else JobState.DONE
            setState(job, to, now, error = null)
            val finished = job.copy(state = to)
            if (to == JobState.DONE) succeeded(finished, result, now) else failDependents(finished, null, now)
            finish(finished, now)
        }
    }

    override suspend fun fail(
        jobId: JobId,
        error: String,
        now: Long,
        retryAt: Long?,
        terminal: Boolean,
        problem: JobProblem?,
    ) {
        val reported = problem ?: JobProblem(ProblemCode.INTERNAL, error)
        transaction {
            val job = job(jobId)?.takeUnless { it.state.terminal } ?: return@transaction
            if (!terminal && job.attemptCount < job.maxAttempts) {
                // attemptCount is 1-based (incremented at claim). First retry
                // uses schedule[0], so index by (attemptCount - 1).
                val next = retryAt ?: (now + computeBackoffMs((job.attemptCount - 1).coerceAtLeast(0)))
                tx
                    .update(JOB)
                    .set(JOB.STATE, JobState.PENDING.name)
                    .set(JOB.NEXT_ATTEMPT_AT, next)
                    .set(JOB.LAST_ERROR, error)
                    .setNull(JOB.CLAIMED_AT)
                    .setNull(JOB.CLAIMED_BY)
                    .set(JOB.UPDATED_AT, now)
                    .where(JOB.ID.eq(jobId.value.toInt()))
                    .awaitFirstOrNull()
                count(job, JobState.PENDING)
                failed(job, reported, next, now)
            } else {
                setState(job, JobState.FAILED, now, error = error)
                val failedJob = job.copy(state = JobState.FAILED)
                failed(failedJob, reported, null, now)
                failDependents(failedJob, reported, now)
                finish(failedJob, now)
            }
        }
    }

    override suspend fun cancel(
        jobId: JobId,
        now: Long,
    ) {
        transaction {
            val job = job(jobId) ?: return@transaction
            when (job.state) {
                JobState.RUNNING -> {
                    tx
                        .update(JOB)
                        .set(JOB.SHOULD_CANCEL, 1)
                        .set(JOB.UPDATED_AT, now)
                        .where(JOB.ID.eq(jobId.value.toInt()))
                        .awaitFirstOrNull()
                    touchedRuns += job.runId
                }

                JobState.PENDING, JobState.FAILED -> {
                    setState(job, JobState.CANCELLED, now)
                    val cancelled = job.copy(state = JobState.CANCELLED)
                    failDependents(cancelled, null, now)
                    finish(cancelled, now)
                }

                else -> {
                    Unit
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
        db
            .update(JOB)
            .set(JOB.SHOULD_CANCEL, 1)
            .set(JOB.UPDATED_AT, now)
            .where(JOB.ID.eq(jobId.value.toInt()))
            .awaitFirstOrNull()
    }

    override suspend fun heartbeat(
        jobId: JobId,
        now: Long,
    ) {
        db
            .update(JOB)
            .set(JOB.UPDATED_AT, now)
            .where(JOB.ID.eq(jobId.value.toInt()))
            .awaitFirstOrNull()
    }

    override suspend fun recoverStaleClaims(now: Long): Int {
        return transaction {
            val stale = tx
                .selectFrom(JOB)
                .where(JOB.STATE.eq(JobState.RUNNING.name))
                .fetchAsync()
                .await()
                .map { it.toJobRow() }
            for (job in stale) {
                val nextAttempts = job.attemptCount + 1
                val exhausted = nextAttempts >= job.maxAttempts
                val message = "stale RUNNING claim from ${job.claimedBy ?: "<unknown>"}; attempt=$nextAttempts/${job.maxAttempts}"
                val to = if (exhausted) JobState.FAILED else JobState.PENDING
                tx
                    .update(JOB)
                    .set(JOB.STATE, to.name)
                    .set(JOB.ATTEMPT_COUNT, nextAttempts)
                    .set(JOB.NEXT_ATTEMPT_AT, now)
                    .setNull(JOB.CLAIMED_AT)
                    .setNull(JOB.CLAIMED_BY)
                    .set(JOB.UPDATED_AT, now)
                    .set(JOB.LAST_ERROR, message)
                    .set(JOB.COMPLETED_AT, now.takeIf { exhausted })
                    .where(JOB.ID.eq(job.id.value.toInt()))
                    .awaitFirstOrNull()
                count(job, to)
                if (exhausted) {
                    val failedJob = job.copy(state = JobState.FAILED)
                    val problem = JobProblem(ProblemCode.INTERNAL, "Processing was interrupted")
                    failed(failedJob, problem, null, now)
                    failDependents(failedJob, problem, now)
                    finish(failedJob, now)
                }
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
        val row = get(jobId) ?: return emptyList()
        return row.lastError
            ?.let {
                listOf(JobLogEntry(row.updatedAt, if (row.state == JobState.FAILED) "FAILED" else "RETRY", it))
            }.orEmpty()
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
    ): List<ScanSummaryRow> =
        listOperations(
            libraryId,
            kind = OperationKind.SCAN,
            status = state,
            limit = limit,
            beforeJobId = beforeRootJobId,
        ).map { it.asScan() }

    override suspend fun scanDetail(rootJobId: JobId): ScanDetailRow? =
        operationDetail(rootJobId)
            ?.takeIf {
                it.summary.kind ==
                    OperationKind.SCAN
            }?.let { ScanDetailRow(it.summary.asScan(), it.tasks, it.itemIds) }

    override suspend fun scanSummary(rootJobId: JobId): ScanSummaryRow? =
        operationSummary(rootJobId)
            ?.takeIf {
                it.kind ==
                    OperationKind.SCAN
            }?.asScan()

    private fun OperationSummaryRow.asScan() =
        ScanSummaryRow(
            rootJobId,
            libraryId,
            libraryName,
            targetPath,
            state,
            startedAt,
            completedAt,
            totalDescendants,
            pendingCount,
            runningCount,
            doneCount,
            failedCount,
            cancelledCount,
            emptyMap(),
            perStageProgress,
            discoveryComplete,
            dominantStage,
            itemsAdded,
            itemsFailed,
            itemsSkipped,
        )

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

    override suspend fun activeScansPerLibrary(): List<ScanSummaryRow> =
        listOperations(kind = OperationKind.SCAN, status = ScanState.Running, limit = Int.MAX_VALUE)
            .distinctBy { it.libraryId }
            .map { it.asScan() }

    private fun itemProcessing() =
        exists(
            db
                .selectOne()
                .from(JOB)
                .where(JOB.TARGET_KIND.eq(TargetKind.MEDIA_LINK.name))
                .and(JOB.TARGET_ID.eq(MEDIA_LINK.ID.cast(String::class.java)))
                .and(JOB.STATE.`in`("PENDING", "RUNNING")),
        )

    override suspend fun listItems(
        libraryId: LibraryId?,
        state: LifecycleState?,
        limit: Int,
        beforeUpdatedAt: Long?,
        beforeMediaLinkId: MediaLinkId?,
        verbState: anystream.models.api.ItemVerbState?,
        directoryId: anystream.models.DirectoryId?,
        problem: ProblemCode?,
    ): List<ItemSummaryRow> {
        var condition = DSL.noCondition()
        if (libraryId != null) condition = condition.and(DIRECTORY.LIBRARY_ID.eq(libraryId))
        if (state != null) condition = condition.and(MEDIA_LINK.LIFECYCLE_STATE.eq(state.name))
        if (directoryId != null) condition = condition.and(folderCondition(directoryId) ?: return emptyList())
        if (problem != null) condition = condition.and(hasProblem(listOf(problem)))
        val healthy = MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.READY.name)
        val unmatched = isUnmatched()
        val broken = isBroken()
        val attention = healthy.not().or(hasProblem(ATTENTION_CODES))
        condition = when (verbState) {
            anystream.models.api.ItemVerbState.ATTENTION -> condition.and(attention.and(itemProcessing().not()))
            anystream.models.api.ItemVerbState.BROKEN -> condition.and(broken.and(itemProcessing().not()))
            anystream.models.api.ItemVerbState.HEALTHY -> condition.and(attention.not().and(itemProcessing().not()))
            anystream.models.api.ItemVerbState.UNMATCHED -> condition.and(unmatched.and(itemProcessing().not()))
            anystream.models.api.ItemVerbState.IN_FLIGHT -> condition.and(itemProcessing())
            null -> condition
        }
        if (beforeUpdatedAt != null) {
            var older = MEDIA_LINK.LIFECYCLE_UPDATED_AT.lt(beforeUpdatedAt)
            if (beforeMediaLinkId != null) {
                older = older.or(MEDIA_LINK.LIFECYCLE_UPDATED_AT.eq(beforeUpdatedAt).and(MEDIA_LINK.ID.lt(beforeMediaLinkId)))
            }
            condition = condition.and(older)
        }
        return itemSummaries(condition, limit)
    }

    private suspend fun folderCondition(directoryId: DirectoryId): org.jooq.Condition? {
        val directory = libraryDao.fetchDirectory(directoryId) ?: return null
        return DIRECTORY.LIBRARY_ID
            .eq(directory.libraryId)
            .and(MEDIA_LINK.FILE_PATH.startsWith(directory.filePath.trimEnd('/') + "/"))
    }

    private suspend fun itemSummaries(
        condition: org.jooq.Condition,
        limit: Int,
    ): List<ItemSummaryRow> {
        val rows = db
            .select(
                MEDIA_LINK.ID,
                MEDIA_LINK.FILE_PATH,
                MEDIA_LINK.LIFECYCLE_STATE,
                MEDIA_LINK.LIFECYCLE_UPDATED_AT,
                MEDIA_LINK.METADATA_ID,
                METADATA.TITLE,
                DIRECTORY.LIBRARY_ID,
                itemProcessing().`as`("processing"),
            ).from(MEDIA_LINK)
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .leftJoin(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(condition)
            .orderBy(MEDIA_LINK.LIFECYCLE_UPDATED_AT.desc(), MEDIA_LINK.ID.desc())
            .limit(limit)
            .fetchAsync()
            .await()
        val problems = problemsFor(rows.mapNotNull { it.value1() })
        return rows.mapNotNull { row ->
            val lifecycleState = row.value3()?.let { runCatching { LifecycleState.valueOf(it) }.getOrNull() }
                ?: return@mapNotNull null
            val id = row.value1()!!
            ItemSummaryRow(
                mediaLinkId = id,
                libraryId = row.value7(),
                filePath = row.value2() ?: "",
                lifecycleState = lifecycleState,
                lifecycleUpdatedAt = row.value4() ?: 0L,
                metadataId = row.value5(),
                metadataTitle = row.value6(),
                processing = row.value8() == true,
                problems = problems[id].orEmpty(),
            )
        }
    }

    private suspend fun problemsFor(ids: List<MediaLinkId>): Map<MediaLinkId, List<ItemProblemRow>> {
        if (ids.isEmpty()) return emptyMap()
        return db
            .selectFrom(MEDIA_LINK_PROBLEM)
            .where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.`in`(ids))
            .orderBy(MEDIA_LINK_PROBLEM.LAST_AT.desc())
            .fetchAsync()
            .await()
            .mapNotNull { it.toProblemRow() }
            .groupBy { it.mediaLinkId }
    }

    override suspend fun findItemSummary(mediaLinkId: MediaLinkId): ItemSummaryRow? =
        itemSummaries(MEDIA_LINK.ID.eq(mediaLinkId), 1).firstOrNull()

    override suspend fun itemDetail(mediaLinkId: MediaLinkId): ItemDetailRow? {
        val summary = findItemSummary(mediaLinkId) ?: return null
        val change = db
            .selectFrom(MEDIA_LINK_CHANGE)
            .where(MEDIA_LINK_CHANGE.MEDIA_LINK_ID.eq(mediaLinkId))
            .awaitFirstOrNull()
            ?.let {
                ItemChangeRow(
                    kind = ItemChangeKind.valueOf(it.change!!),
                    at = it.at!!,
                    cause = RunCause.valueOf(it.cause!!),
                    userId = it.userId,
                    runId = it.runId?.let { id -> JobId(id.toLong()) },
                    title = it.title,
                )
            }
        return ItemDetailRow(summary = summary, lastChange = change)
    }

    override suspend fun problemCounts(
        libraryId: LibraryId?,
        directoryId: DirectoryId?,
    ): Map<ProblemCode, Int> {
        var condition = DSL.noCondition()
        if (libraryId != null) condition = condition.and(DIRECTORY.LIBRARY_ID.eq(libraryId))
        if (directoryId != null) condition = condition.and(folderCondition(directoryId) ?: return emptyMap())
        return db
            .select(MEDIA_LINK_PROBLEM.CODE, DSL.countDistinct(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID))
            .from(MEDIA_LINK_PROBLEM)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID))
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(condition)
            .groupBy(MEDIA_LINK_PROBLEM.CODE)
            .fetchAsync()
            .await()
            .mapNotNull { row -> runCatching { ProblemCode.valueOf(row.value1()!!) }.getOrNull()?.let { it to row.value2() } }
            .toMap()
    }

    override suspend fun findProblem(id: Long): ItemProblemRow? =
        db
            .selectFrom(MEDIA_LINK_PROBLEM)
            .where(MEDIA_LINK_PROBLEM.ID.eq(id.toInt()))
            .awaitFirstOrNull()
            ?.toProblemRow()

    override suspend fun dismissProblem(
        id: Long,
        userId: UserId?,
        now: Long,
    ): Boolean =
        transaction {
            val problem = findProblem(id)?.takeUnless { it.code.blocking } ?: return@transaction false
            tx
                .deleteFrom(MEDIA_LINK_PROBLEM)
                .where(MEDIA_LINK_PROBLEM.ID.eq(id.toInt()))
                .awaitFirstOrNull()
            val actor = userId?.let { RunActor(problem.runId ?: JobId(0), RunCause.USER, it) }
            runs.recordChange(problem.mediaLinkId, ItemChange(ItemChangeKind.RESOLVED), actor, now)
            touchedFiles += problem.mediaLinkId
            true
        }

    override suspend fun listOperations(
        libraryId: LibraryId?,
        directoryId: DirectoryId?,
        kind: OperationKind?,
        status: ScanState?,
        limit: Int,
        beforeJobId: JobId?,
    ): List<OperationSummaryRow> = runReader.list(libraryId, directoryId, kind, status, limit, beforeJobId)

    override suspend fun activeOperations(): List<OperationSummaryRow> = runReader.active()

    override suspend fun operationSummary(rootJobId: JobId): OperationSummaryRow? = runReader.summary(rootJobId)

    override suspend fun operationDetail(rootJobId: JobId): OperationDetailRow? {
        val summary = operationSummary(rootJobId) ?: return null
        val tasks = scanTasksPage(rootJobId, 200)
        return OperationDetailRow(
            summary,
            tasks,
            tasks
                .filter {
                    it.targetKind == TargetKind.MEDIA_LINK
                }.map { MediaLinkId(it.targetId) }
                .distinct(),
        )
    }

    override suspend fun folderActivity(
        libraryId: LibraryId,
        directoryId: DirectoryId,
    ): FolderActivitySnapshot? {
        val directory = libraryDao.fetchDirectory(directoryId) ?: return null
        val counts = mediaLinkDao.countsByBasePath(directory.filePath)
        val operations = listOperations(libraryId, directoryId, limit = Int.MAX_VALUE)
        val active = operations.firstOrNull { it.pendingCount + it.runningCount > 0 }
        val scan = operations.firstOrNull { it.kind == OperationKind.SCAN }
        return FolderActivitySnapshot(
            libraryId,
            directoryId,
            active?.totalDescendants ?: 0,
            active?.pendingCount ?: 0,
            active?.runningCount ?: 0,
            active?.doneCount ?: 0,
            active?.failedCount ?: 0,
            active?.cancelledCount ?: 0,
            active?.perStageProgress.orEmpty(),
            null,
            active != null,
            active?.startedAt ?: 0,
            counts.total,
            counts.unmatched,
            counts.broken,
            directory.lastScannedAt,
            counts.ready,
            active,
            scan,
            operations.filter { it.kind != OperationKind.SCAN && it.lastError != null },
            problemCounts(libraryId, directoryId),
        )
    }

    override suspend fun activeFolderActivity(): List<FolderActivitySnapshot> =
        libraryDao.fetchLibraries().flatMap { library ->
            libraryDao.fetchLibraryRootDirectories(library.id).mapNotNull { folderActivity(library.id, it.id)?.takeIf { it.active } }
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

    private fun MediaLinkProblemRecord.toProblemRow(): ItemProblemRow? {
        val code = runCatching { ProblemCode.valueOf(code!!) }.getOrNull() ?: return null
        return ItemProblemRow(
            id = id!!.toLong(),
            mediaLinkId = mediaLinkId!!,
            stage = Stage.valueOf(stage!!),
            target = target.orEmpty(),
            code = code,
            message = message,
            retryAt = retryAt,
            firstAt = firstAt!!,
            lastAt = lastAt!!,
            cause = RunCause.valueOf(cause!!),
            runId = runId?.let { JobId(it.toLong()) },
        )
    }

    /** Distinguishes problems of one stage that works on several things, such as each image type. */
    private fun problemTarget(job: JobRow): String =
        if (job.stage == Stage.FETCH_IMAGE) {
            job.payload
                .decodeJobPayload<JobPayload.FetchImage>()
                ?.image
                ?.source
                ?.imageType
                ?.name
                ?.lowercase()
                .orEmpty()
        } else {
            ""
        }

    companion object {
        private const val DEFAULT_MAX_ATTEMPTS = 5
        private const val DEPENDENCY_CANCELLED = "Required processing was cancelled"
        private val ATTENTION_CODES = ProblemCode.entries.filter { it.needsAttention }
        private val MATCH_CHANGES = setOf(ItemChangeKind.MATCHED, ItemChangeKind.MATCH_CHANGED, ItemChangeKind.MANUALLY_MATCHED)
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

private val JobRow.runId: JobId
    get() = rootJobId ?: id
