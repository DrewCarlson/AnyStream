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
import anystream.db.isPresent
import anystream.db.isUnmatched
import anystream.db.isWaitingForDetails
import anystream.db.tables.records.JobRecord
import anystream.db.tables.records.MediaLinkChangeRecord
import anystream.db.tables.records.MediaLinkProblemRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.JOB
import anystream.db.tables.references.JOB_SEQUENCE
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_CHANGE
import anystream.db.tables.references.MEDIA_LINK_EPISODE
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirst
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.reactive.awaitSingle
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.countDistinct
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.inline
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
 * fails and we loop.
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
    private val compaction = Mutex()

    private val changes = MutableSharedFlow<ActivityTouched>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val activityChanges: Flow<ActivityTouched> = changes.asSharedFlow()

    private val version = MutableStateFlow(0L)

    override val queueVersion: StateFlow<Long> = version.asStateFlow()

    private suspend fun <T> transaction(
        wakesWorkers: Boolean = true,
        block: suspend JobTransaction.() -> T,
    ): T {
        var touched: ActivityTouched? = null
        val result = db.transactionCoroutine { configuration ->
            val scope = JobTransaction(configuration.dsl())
            scope.block().also {
                // They can be deleted before anybody could read them.
                val settledRuns = scope.runs.settledRuns.mapNotNull { run -> scope.runs.summary(run) }
                touched = ActivityTouched(scope.touchedRuns + scope.runs.settledRuns, scope.touchedFiles.toSet(), settledRuns)
            }
        }
        touched?.takeIf { it.runs.isNotEmpty() || it.files.isNotEmpty() }?.let {
            if (wakesWorkers && it.runs.isNotEmpty()) version.update { v -> v + 1 }
            changes.emit(it)
        }
        if (touched?.settledRuns?.isNotEmpty() == true) compact()
        return result
    }

    /** Deletes the work of settled runs in steps, so that others can write in between. */
    private suspend fun compact() =
        compaction.withLock {
            for (run in runReader.runsToCompact()) {
                while (runReader.deleteWork(run, DELETE_BATCH_SIZE)) {
                    yield()
                }
            }
            runReader.deleteReplacedRuns()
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
                    val withOtherEpisodes = select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
                        .from(MEDIA_LINK_EPISODE)
                        .where(MEDIA_LINK_EPISODE.METADATA_ID.eq(metadataId).or(MEDIA_LINK_EPISODE.METADATA_ID.`in`(children)))
                    tx
                        .select(MEDIA_LINK.ID)
                        .from(MEDIA_LINK)
                        .where(
                            MEDIA_LINK.METADATA_ID
                                .eq(metadataId)
                                .or(MEDIA_LINK.ROOT_METADATA_ID.eq(metadataId))
                                .or(MEDIA_LINK.METADATA_ID.`in`(children))
                                .or(MEDIA_LINK.ID.`in`(withOtherEpisodes)),
                        ).and(MEDIA_LINK.DESCRIPTOR.`in`(Descriptor.VIDEO, Descriptor.AUDIO, Descriptor.BOOK))
                        .fetchAsync()
                        .await()
                        .map { it.value1()!! }
                }

                else -> {
                    emptyList()
                }
            }

        private suspend fun isHeldAgain(job: JobRow): Boolean =
            tx.fetchCountAsync(
                JOB,
                JOB.TARGET_KIND.eq(job.targetKind.name),
                JOB.TARGET_ID.eq(job.targetId),
                JOB.STAGE.eq(job.stage.name),
                JOB.STATE.eq(JobState.PENDING.name),
                JOB.PARENT_JOB_ID.isNotNull,
            ) > 0

        suspend fun succeeded(
            job: JobRow,
            result: JobResult,
            now: Long,
        ) {
            // The file waits for its title to be loaded, so nothing is solved yet.
            if (result == JobResult.None && job.stage == Stage.IDENTIFY && isHeldAgain(job)) return
            val actor = runs.actor(job.runId)
            val target = problemTarget(job)
            for (file in filesOf(job)) {
                touchedFiles += file
                val cleared = runs.clearProblem(file, job.stage, target)
                val change = result.change
                    ?: ItemChange(ItemChangeKind.RESOLVED).takeIf { cleared && result.problem == null }
                val isSettled = change?.kind in MATCH_CHANGES || result.change?.kind == ItemChangeKind.RESOLVED
                if (isSettled) runs.clearProblem(file, Stage.IDENTIFY, null)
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
                val problemTarget = problem.target ?: target
                val payload = if (problem.isRetriedLater(job)) job.retryPayload() else null
                // The job is over, ProviderRetries starts another one at this time.
                val nextAt = retryAt ?: if (problem.isRetriedLater(job)) {
                    problem.laterRetry(since = runs.waitingSince(listOf(file), job.stage, problemTarget) ?: now, now)
                } else {
                    null
                }
                runs.raiseProblem(file, job.stage, problemTarget, problem, nextAt, actor, now, payload)
                if (retryAt == null && job.targetKind == TargetKind.MEDIA_LINK && problem.code.blocking) {
                    val links = anystream.db.MediaLinkDao(tx)
                    // Renamed files can be played with their old title, or are identified again by the scan that found them.
                    val isRenamed = links.findById(file)?.run { renamedAt != null || lifecycleState == LifecycleState.NEW.name }
                    // Like those that keep their title when the one in their NFO file isn't found.
                    val keepsTitle = isRenamed == true || job.payload.replacesTitle()
                    if (job.stage != Stage.IDENTIFY || !keepsTitle) links.setLifecycleState(file, LifecycleState.FAILED)
                }
            }
            if (retryAt == null && problem.code != ProblemCode.WAITING_FOR_DETAILS) runs.recordLastProblem(job.runId, problem)
        }

        /**
         * Tries [job] again when its provider wants to be asked. After [QUICK_WAIT] the run ends without it and
         * [ProviderRetries] goes on.
         */
        suspend fun postpone(
            job: JobRow,
            problem: JobProblem,
            now: Long,
        ) {
            val held = heldBy(job)
            val since = listOfNotNull(
                job.createdAt,
                runs.waitingSince(filesOf(job), job.stage, problemTarget(job)),
                runs.waitingSince(held.flatMap { filesOf(it) }, Stage.IDENTIFY, target = ""),
            ).min()
            val retryAt = maxOf(problem.retryAt ?: 0, now + MIN_WAIT)
            when {
                now - since >= MAX_WAIT -> {
                    end(job, problem.message.orEmpty(), problem.copy(code = ProblemCode.PROVIDER_UNAVAILABLE), now)
                }

                retryAt <= job.createdAt + QUICK_WAIT -> {
                    // It can take as many attempts as it needs.
                    retry(job, problem, problem.message.orEmpty(), retryAt, (job.attemptCount - 1).coerceAtLeast(0), now)
                    held.forEach { failed(it, problem, retryAt, now) }
                }

                else -> {
                    end(job, "$WAITING_ERROR: ${problem.message.orEmpty()}", problem, now)
                }
            }
        }

        suspend fun retry(
            job: JobRow,
            problem: JobProblem,
            error: String,
            retryAt: Long,
            attemptCount: Int,
            now: Long,
        ) {
            tx
                .update(JOB)
                .set(JOB.STATE, JobState.PENDING.name)
                .set(JOB.ATTEMPT_COUNT, attemptCount)
                .set(JOB.NEXT_ATTEMPT_AT, retryAt)
                .set(JOB.LAST_ERROR, error)
                .setNull(JOB.CLAIMED_AT)
                .setNull(JOB.CLAIMED_BY)
                .set(JOB.UPDATED_AT, now)
                .where(JOB.ID.eq(job.id.value.toInt()))
                .awaitFirstOrNull()
            count(job, JobState.PENDING)
            failed(job, problem, retryAt, now)
        }

        /** Without another attempt in the same run. */
        suspend fun end(
            job: JobRow,
            error: String,
            problem: JobProblem,
            now: Long,
        ) {
            setState(job, JobState.FAILED, now, error = error)
            val failedJob = job.copy(state = JobState.FAILED)
            failed(failedJob, problem, null, now)
            failDependents(failedJob, problem, now)
            finish(failedJob, now)
        }

        /** Its other images are complete, so the whole title would only be loaded again after months. */
        suspend fun refreshSoon(
            job: JobRow,
            now: Long,
        ) {
            val nextAt = now + IMAGE_AGAIN_AFTER
            val title = select(DSL.coalesce(METADATA.ROOT_ID, METADATA.ID))
                .from(METADATA)
                .where(METADATA.ID.eq(MetadataId(job.targetId)))
            tx
                .update(METADATA)
                .set(METADATA.NEXT_REFRESH_AT, nextAt)
                .where(METADATA.ID.`in`(title), METADATA.NEXT_REFRESH_AT.gt(nextAt))
                .awaitFirstOrNull()
        }

        private suspend fun heldBy(job: JobRow): List<JobRow> =
            tx
                .selectFrom(JOB)
                .where(JOB.PARENT_JOB_ID.eq(job.id.value.toInt()))
                .and(JOB.STATE.eq(JobState.PENDING.name))
                .fetchAsync()
                .await()
                .map { it.toJobRow() }

        /** Fails work held under [parent]; files waiting on another file's job keep only that file's problem. */
        suspend fun failDependents(
            parent: JobRow,
            problem: JobProblem?,
            now: Long,
        ) {
            for (child in heldBy(parent)) {
                val sameFile = parent.targetKind == TargetKind.MEDIA_LINK && parent.targetId == child.targetId
                val inherited = when {
                    sameFile -> null
                    problem != null && problem.code in WAITING_CODES -> problem.copy(target = null)
                    else -> JobProblem(ProblemCode.DEPENDENCY_FAILED, problem?.message ?: DEPENDENCY_CANCELLED)
                }
                val message = inherited?.message ?: problem?.message ?: DEPENDENCY_CANCELLED
                val isWaiting = problem?.code == ProblemCode.WAITING_FOR_DETAILS
                setState(child, JobState.FAILED, now, error = if (isWaiting) "$WAITING_ERROR: $message" else message)
                val failedChild = child.copy(state = JobState.FAILED)
                if (inherited != null) failed(failedChild, inherited, null, now)
                failDependents(failedChild, inherited ?: problem, now)
                finish(failedChild, now)
            }
        }

        /** Fails what waits for the jobs with [condition] that failed or were cancelled. */
        suspend fun failOrphans(
            now: Long,
            condition: Condition = DSL.noCondition(),
        ) {
            val orphanedParents = tx
                .selectDistinct(JOB.PARENT_JOB_ID)
                .from(JOB)
                .where(JOB.STATE.eq(JobState.PENDING.name))
                .and(
                    JOB.PARENT_JOB_ID.`in`(
                        select(JOB.ID).from(JOB).where(JOB.STATE.`in`(JobState.FAILED.name, JobState.CANCELLED.name), condition),
                    ),
                ).fetchAsync()
                .await()
                .mapNotNull { it.value1() }
            orphanedParents.forEach { id -> job(JobId(id.toLong()))?.let { failDependents(it, null, now) } }
        }

        private suspend fun activeJobs(
            rows: List<NewJobRow>,
            condition: Condition = DSL.noCondition(),
        ): List<JobRow> =
            tx
                .selectFrom(JOB)
                .where(
                    JOB.TARGET_KIND.`in`(rows.map { it.targetKind.name }.distinct()),
                    JOB.TARGET_ID.`in`(rows.map { it.targetId }),
                    JOB.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name),
                    condition,
                ).fetchAsync()
                .await()
                .map { it.toJobRow() }

        /** The user accepted the titles of [files], so they are only changed by the user from now on. */
        suspend fun chooseTitles(
            files: Collection<MediaLinkId>,
            now: Long,
        ) {
            tx
                .update(MEDIA_LINK)
                .set(MEDIA_LINK.CHOSEN_AT, now)
                .where(MEDIA_LINK.ID.`in`(files), MEDIA_LINK.METADATA_ID.isNotNull)
                .awaitFirstOrNull()
        }

        /** Returns the [rows] without any work, and adds the targets that are being processed to [skipped]. */
        suspend fun startWaiting(
            rows: List<NewJobRow>,
            now: Long,
            skipped: MutableSet<String>,
        ): List<NewJobRow> {
            val active = activeJobs(rows)
            // Files can also wait for the next attempt to load their show.
            val parentIds = active.filter { it.state == JobState.PENDING }.mapNotNull { it.parentJobId?.value?.toInt() }.distinct()
            val parents = if (parentIds.isEmpty()) {
                emptyList()
            } else {
                tx
                    .selectFrom(JOB)
                    .where(JOB.ID.`in`(parentIds))
                    .fetchAsync()
                    .await()
                    .map { it.toJobRow() }
            }
            val waiting = (active + parents).filter { it.state == JobState.PENDING && it.nextAttemptAt > now }.associateBy { it.id }
            if (waiting.isNotEmpty()) {
                tx
                    .update(JOB)
                    .set(JOB.NEXT_ATTEMPT_AT, now)
                    .set(JOB.UPDATED_AT, now)
                    .where(JOB.ID.`in`(waiting.keys.map { it.value.toInt() }))
                    .awaitFirstOrNull()
                touchedRuns += waiting.values.map { it.runId }
            }
            val started = active.filter { it.id in waiting || it.parentJobId in waiting }.map { it.targetId }.toSet()
            val known = active.map { it.targetId }.toSet()
            skipped += known - started
            return rows.filter { it.targetId !in known }
        }

        /** Returns the [rows] without the same work, and adds the targets that are being identified to [skipped]. */
        suspend fun replaceWaiting(
            rows: List<NewJobRow>,
            now: Long,
            skipped: MutableSet<String>,
        ): List<NewJobRow> {
            val payloads = rows.associate { it.targetId to it.payload }
            val (same, other) = activeJobs(rows, JOB.STAGE.eq(Stage.IDENTIFY.name)).partition { it.payload == payloads[it.targetId] }
            val done = same.map { it.targetId }.toSet()
            val running = other.filter { it.state == JobState.RUNNING }.map { it.targetId }.toSet() - done
            cancelWaiting(other.filter { it.state == JobState.PENDING && it.targetId !in running }, now)
            skipped += running
            return rows.filter { it.targetId !in done && it.targetId !in running }
        }

        private suspend fun cancelWaiting(
            jobs: List<JobRow>,
            now: Long,
        ) {
            if (jobs.isEmpty()) return
            val isCancelled = JOB.ID.`in`(jobs.map { it.id.value.toInt() })
            tx
                .update(JOB)
                .set(JOB.STATE, JobState.CANCELLED.name)
                .set(JOB.SHOULD_CANCEL, 1)
                .set(JOB.UPDATED_AT, now)
                .set(JOB.COMPLETED_AT, now)
                .where(isCancelled)
                .awaitFirstOrNull()
            jobs.groupingBy { it.runId to it.stage }.eachCount().forEach { (key, count) ->
                runs.countJob(key.first, key.second, JobState.PENDING, JobState.CANCELLED, count)
            }
            failOrphans(now, isCancelled)
            jobs.groupBy { it.runId }.forEach { (runId, ofRun) ->
                runs.finishFiles(runId, ofRun.map { MediaLinkId(it.targetId) }, cancelled = true)
                runs.checkSettle(runId, now)
                touchedRuns += runId
            }
        }

        /**
         * Adds [rows] to [root], or to a new run whose first job only starts after [HOLD_TIME]. Otherwise the run
         * could end before all of its jobs are added.
         */
        suspend fun addJobs(
            rows: List<NewJobRow>,
            root: JobId?,
            now: Long,
        ): JobId {
            val firstId = tx
                .update(JOB_SEQUENCE)
                .set(JOB_SEQUENCE.NEXT_ID, JOB_SEQUENCE.NEXT_ID.plus(rows.size))
                .where(JOB_SEQUENCE.ID.eq(1))
                .returningResult(JOB_SEQUENCE.NEXT_ID.minus(rows.size))
                .fetchAsync()
                .await()
                .single()
                .value1()!!
            val runId = root ?: JobId(firstId.toLong())
            val records = rows.mapIndexed { index, row ->
                val startsAt = if (root == null && index == 0) now + HOLD_TIME else now
                jobRecord(row.copy(nextAttemptAt = startsAt), firstId + index, runId.value.toInt(), JobState.PENDING, now)
            }
            tx.insertInto(JOB).set(records).awaitFirstOrNull()
            if (root == null) runs.createRun(runId, rows.first().copy(nextAttemptAt = now))
            rows.groupingBy { it.stage }.eachCount().forEach { (stage, count) ->
                runs.countJob(runId, stage, null, JobState.PENDING, count)
            }
            runs.addFiles(runId, rows.filter { it.targetKind == TargetKind.MEDIA_LINK }.map { MediaLinkId(it.targetId) })
            if (root == null) runs.deleteReplacedRuns()
            touchedRuns += runId
            return runId
        }

        /** Otherwise [ProviderRetries] would start the files of a cancelled run again within a minute. */
        suspend fun postponeRetries(
            runId: JobId,
            now: Long,
        ) {
            val retryAt = now + CANCELLED_RETRY_DELAY
            val isOfRun = JOB.ROOT_JOB_ID.eq(runId.value.toInt())
            val files = select(JOB.TARGET_ID.coerce(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID))
                .from(JOB)
                .where(isOfRun, JOB.TARGET_KIND.eq(TargetKind.MEDIA_LINK.name))
            val titles = select(JOB.TARGET_ID.coerce(METADATA.ID))
                .from(JOB)
                .where(isOfRun, JOB.TARGET_KIND.eq(TargetKind.METADATA.name))
            val filesOfTitles = select(MEDIA_LINK.ID)
                .from(MEDIA_LINK)
                .where(MEDIA_LINK.ROOT_METADATA_ID.`in`(titles).or(MEDIA_LINK.METADATA_ID.`in`(titles)))
            tx
                .update(MEDIA_LINK_PROBLEM)
                .set(MEDIA_LINK_PROBLEM.RETRY_AT, retryAt)
                .where(
                    MEDIA_LINK_PROBLEM.CODE.`in`(WAITING_CODES.map { it.name }),
                    MEDIA_LINK_PROBLEM.RETRY_AT.lt(retryAt),
                    MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.`in`(files).or(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.`in`(filesOfTitles)),
                ).awaitFirstOrNull()
        }

        suspend fun finish(
            job: JobRow,
            now: Long,
        ) {
            if (job.targetKind == TargetKind.MEDIA_LINK) {
                runs.finishFiles(job.runId, listOf(MediaLinkId(job.targetId)), cancelled = job.state == JobState.CANCELLED)
            }
            runs.checkSettle(job.runId, now)
            touchedRuns += job.runId
        }
    }

    override suspend fun reconcileRuns(now: Long) {
        transaction {
            failOrphans(now)
            runs.unsettledRuns().forEach { run ->
                runs.rebuild(run, now)
                touchedRuns += run
            }
        }
        // The server can have stopped before that was finished.
        compact()
    }

    override suspend fun recordScanFiles(
        rootJobId: JobId,
        before: List<MediaLinkId>,
        current: List<MediaLinkId>,
    ) {
        val existing = before.toSet()
        current.chunked(FILE_BATCH_SIZE).forEach { files ->
            transaction(wakesWorkers = false) {
                runs.addFiles(rootJobId, files)
                runs.finishFiles(rootJobId, files.filter { it in existing })
                touchedRuns += rootJobId
            }
        }
        (existing - current.toSet()).chunked(FILE_BATCH_SIZE).forEach { files ->
            transaction(wakesWorkers = false) {
                runs.recordRemoved(rootJobId, files)
                touchedRuns += rootJobId
            }
        }
    }

    override suspend fun cancelRun(
        rootJobId: JobId,
        now: Long,
    ): Int =
        transaction {
            runs.requestCancel(rootJobId)
            val isOfRun = JOB.ROOT_JOB_ID.eq(rootJobId.value.toInt())
            val running = tx
                .update(JOB)
                .set(JOB.SHOULD_CANCEL, 1)
                .set(JOB.UPDATED_AT, now)
                .where(isOfRun, JOB.STATE.eq(JobState.RUNNING.name))
                .awaitFirstOrNull() ?: 0
            val pending = tx
                .select(JOB.STAGE, DSL.count())
                .from(JOB)
                .where(isOfRun, JOB.STATE.eq(JobState.PENDING.name))
                .groupBy(JOB.STAGE)
                .fetchAsync()
                .await()
                .associate { (stage, count) -> Stage.valueOf(stage!!) to count }
            tx
                .update(JOB)
                .set(JOB.STATE, JobState.CANCELLED.name)
                .set(JOB.SHOULD_CANCEL, 1)
                .set(JOB.UPDATED_AT, now)
                .set(JOB.COMPLETED_AT, now)
                .where(isOfRun, JOB.STATE.eq(JobState.PENDING.name))
                .awaitFirstOrNull()
            pending.forEach { (stage, count) ->
                runs.countJob(rootJobId, stage, JobState.PENDING, JobState.CANCELLED, count)
            }
            // Those of the run itself are cancelled by now.
            failOrphans(now, isOfRun)
            postponeRetries(rootJobId, now)
            runs.finishFiles(rootJobId, cancelled = true)
            runs.checkSettle(rootJobId, now)
            touchedRuns += rootJobId
            running + pending.values.sum()
        }

    override suspend fun enqueue(row: NewJobRow): JobId {
        return transaction {
            val allocated = tx
                .update(JOB_SEQUENCE)
                .set(JOB_SEQUENCE.NEXT_ID, JOB_SEQUENCE.NEXT_ID.plus(1))
                .where(JOB_SEQUENCE.ID.eq(1))
                .returningResult(JOB_SEQUENCE.NEXT_ID.minus(1))
                .fetchAsync()
                .await()
                .single()
                .value1()!!
            val cancelled = row.rootJobId?.let { runs.isCancelRequested(it) } == true
            val state = if (cancelled) JobState.CANCELLED else JobState.PENDING
            val record = jobRecord(row, allocated, row.rootJobId?.value?.toInt() ?: allocated, state, row.nextAttemptAt)
            tx
                .insertInto(JOB)
                .set(record)
                .awaitFirstOrNull()
            val id = JobId(allocated.toLong())
            val runId = row.rootJobId ?: id
            if (row.rootJobId == null) runs.createRun(id, row)
            runs.countJob(runId, row.stage, null, state)
            touchedRuns += runId
            if (row.targetKind == TargetKind.MEDIA_LINK) runs.addFiles(runId, listOf(MediaLinkId(row.targetId)))
            if (cancelled) {
                job(id)?.let { finish(it, row.nextAttemptAt) }
            } else {
                // Nothing would release this job when the one it waits for has just failed.
                row.parentJobId
                    ?.let { job(it) }
                    ?.takeIf { it.state == JobState.FAILED || it.state == JobState.CANCELLED }
                    ?.let { failDependents(it, null, row.nextAttemptAt) }
            }
            if (row.rootJobId == null) runs.deleteReplacedRuns()
            id
        }
    }

    override suspend fun enqueueRun(
        rows: List<NewJobRow>,
        existing: ExistingWork,
        now: Long,
    ): Set<String> {
        val skipped = mutableSetOf<String>()
        var root: JobId? = null
        rows.chunked(FILE_BATCH_SIZE).forEach { batch ->
            transaction {
                val runId = root
                if (runId != null && job(runId)?.state != JobState.PENDING) {
                    skipped += batch.map { it.targetId }
                    return@transaction
                }
                val new = when (existing) {
                    ExistingWork.START -> startWaiting(batch, now, skipped)
                    ExistingWork.REPLACE -> replaceWaiting(batch, now, skipped)
                }
                if (new.isNotEmpty()) root = addJobs(new, runId, now)
            }
        }
        root?.let { runId ->
            transaction {
                tx
                    .update(JOB)
                    .set(JOB.NEXT_ATTEMPT_AT, now)
                    .where(JOB.ID.eq(runId.value.toInt()), JOB.STATE.eq(JobState.PENDING.name))
                    .awaitFirstOrNull()
                touchedRuns += runId
            }
        }
        return skipped
    }

    override suspend fun claim(
        stage: Stage,
        claimedBy: String,
        now: Long,
        scanInflightCap: Int,
    ): ClaimedJob? {
        // HOLD policy enforcement: rows with a non-null parent_job_id are
        // skipped until the parent reaches DONE.
        val parent = JOB.`as`("p")
        val parentDone = exists(
            db
                .selectOne()
                .from(parent)
                .where(parent.ID.eq(JOB.PARENT_JOB_ID))
                .and(parent.STATE.eq(JobState.DONE.name)),
        )
        // As a constant, so that SQLite can use the partial index.
        val isPending = JOB.STATE.eq(inline(JobState.PENDING.name))
        // Per-scan in-flight cap: skip a candidate whose scan already has the
        // cap-many RUNNING jobs across all stages.
        val applyCap = scanInflightCap < Int.MAX_VALUE
        repeat(MAX_CLAIM_RETRIES) {
            val claimed: JobRow? = transaction(wakesWorkers = false) {
                var query = tx
                    .select(JOB.ID, JOB.ATTEMPT_COUNT)
                    .from(JOB)
                    .where(isPending)
                    .and(JOB.STAGE.eq(stage.name))
                    .and(JOB.NEXT_ATTEMPT_AT.le(now))
                    .and(JOB.PARENT_JOB_ID.isNull.or(parentDone))
                if (applyCap) {
                    val running = JOB.`as`("r")
                    val runningCountForRoot = tx
                        .selectCount()
                        .from(running)
                        .where(running.ROOT_JOB_ID.eq(JOB.ROOT_JOB_ID))
                        .and(running.STATE.eq(JobState.RUNNING.name))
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
            db
                .selectOne()
                .from(JOB)
                .where(isPending)
                .and(JOB.STAGE.eq(stage.name))
                .and(JOB.NEXT_ATTEMPT_AT.le(now))
                .and(JOB.PARENT_JOB_ID.isNull.or(parentDone))
                .limit(1)
                .awaitFirstOrNull() ?: return null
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
        // More attempts follow later, when its run is finished.
        val maxAttempts = if (reported.code == ProblemCode.PROVIDER_UNAVAILABLE) QUICK_ATTEMPTS else Int.MAX_VALUE
        transaction {
            val job = job(jobId)?.takeUnless { it.state.terminal } ?: return@transaction
            if (job.shouldCancel) {
                // Its run would stay active until the retry.
                setState(job, JobState.CANCELLED, now, error = null)
                val cancelled = job.copy(state = JobState.CANCELLED)
                failDependents(cancelled, null, now)
                finish(cancelled, now)
            } else if (reported.code == ProblemCode.WAITING_FOR_DETAILS) {
                postpone(job, reported, now)
            } else if (!terminal && job.attemptCount < minOf(job.maxAttempts, maxAttempts)) {
                // attemptCount is 1-based (incremented at claim). First retry
                // uses schedule[0], so index by (attemptCount - 1).
                val next = retryAt ?: (now + computeBackoffMs((job.attemptCount - 1).coerceAtLeast(0)))
                retry(job, reported, error, next, job.attemptCount, now)
            } else {
                end(job, error, reported, now)
                if (!terminal && job.stage == Stage.FETCH_IMAGE) refreshSoon(job, now)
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
                // The interrupted attempt was counted by its claim.
                val exhausted = job.attemptCount >= job.maxAttempts
                val message = "stale RUNNING claim from ${job.claimedBy ?: "<unknown>"}; attempt=${job.attemptCount}/${job.maxAttempts}"
                val to = if (exhausted) JobState.FAILED else JobState.PENDING
                tx
                    .update(JOB)
                    .set(JOB.STATE, to.name)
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

    override suspend fun isMatchingAgain(
        showId: MetadataId,
        now: Long,
    ): Boolean =
        db
            .select(JOB.PAYLOAD)
            .from(JOB)
            .where(JOB.STAGE.eq(Stage.IDENTIFY.name), JOB.TARGET_KIND.eq(TargetKind.MEDIA_LINK.name))
            .and(
                JOB.STATE
                    .eq(JobState.RUNNING.name)
                    // Others wait until the provider is ready.
                    .or(JOB.STATE.eq(JobState.PENDING.name).and(JOB.NEXT_ATTEMPT_AT.le(now))),
            ).and(
                JOB.TARGET_ID.`in`(
                    select(MEDIA_LINK.ID.cast(String::class.java)).from(MEDIA_LINK).where(MEDIA_LINK.ROOT_METADATA_ID.eq(showId)),
                ),
            ).awaitInto<String?>()
            .any { it.replacesTitle() }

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

    override suspend fun runningJobs(): List<JobRow> {
        return db
            .selectFrom(JOB)
            .where(JOB.STATE.eq(JobState.RUNNING.name))
            .orderBy(JOB.CLAIMED_AT.asc(), JOB.ID.asc())
            .fetchAsync()
            .await()
            .map { it.toJobRow() }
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

    override suspend fun targetLabels(rows: List<JobRow>): Map<JobId, String> {
        fun ids(kind: TargetKind) = rows.filter { it.targetKind == kind }.map { it.targetId }.distinct()
        val labels = mutableMapOf<Pair<TargetKind, String>, String>()

        suspend fun <T : Any> load(
            kind: TargetKind,
            query: (List<String>) -> org.jooq.ResultQuery<org.jooq.Record2<T?, String?>>,
            label: (String) -> String = { it },
        ) {
            val ids = ids(kind).ifEmpty { return }
            query(ids).fetchAsync().await().forEach { record ->
                val id = record.value1() ?: return@forEach
                val text = record.value2()?.takeIf { it.isNotBlank() } ?: return@forEach
                labels[kind to id.toString()] = label(text)
            }
        }
        load(TargetKind.MEDIA_LINK, { ids ->
            db.select(MEDIA_LINK.ID, MEDIA_LINK.FILE_PATH).from(MEDIA_LINK).where(MEDIA_LINK.ID.`in`(ids.map(::MediaLinkId)))
        }) { it.substringAfterLast('/').substringAfterLast('\\') }
        load(TargetKind.METADATA, { ids ->
            db.select(METADATA.ID, METADATA.TITLE).from(METADATA).where(METADATA.ID.`in`(ids.map(::MetadataId)))
        })
        load(TargetKind.DIRECTORY, { ids ->
            db.select(DIRECTORY.ID, DIRECTORY.FILE_PATH).from(DIRECTORY).where(DIRECTORY.ID.`in`(ids.map(::DirectoryId)))
        })
        load(TargetKind.LIBRARY, { ids ->
            db.select(LIBRARY.ID, LIBRARY.NAME).from(LIBRARY).where(LIBRARY.ID.`in`(ids.map(::LibraryId)))
        })
        return rows.mapNotNull { row -> labels[row.targetKind to row.targetId]?.let { row.id to it } }.toMap()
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
        var condition = isPresent()
        if (libraryId != null) condition = condition.and(DIRECTORY.LIBRARY_ID.eq(libraryId))
        if (state != null) condition = condition.and(MEDIA_LINK.LIFECYCLE_STATE.eq(state.name))
        if (directoryId != null) condition = condition.and(folderCondition(directoryId) ?: return emptyList())
        if (problem != null) condition = condition.and(hasProblem(listOf(problem)))
        val healthy = MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.READY.name)
        val unmatched = isUnmatched()
        val broken = isBroken()
        val waiting = isWaitingForDetails()
        val attention = healthy.not().or(hasProblem(ATTENTION_CODES)).andNot(waiting)
        condition = when (verbState) {
            anystream.models.api.ItemVerbState.ATTENTION -> condition.and(attention.and(itemProcessing().not()))
            anystream.models.api.ItemVerbState.BROKEN -> condition.and(broken.and(itemProcessing().not()))
            anystream.models.api.ItemVerbState.HEALTHY -> condition.and(attention.or(waiting).not().and(itemProcessing().not()))
            anystream.models.api.ItemVerbState.UNMATCHED -> condition.and(unmatched.and(itemProcessing().not()))
            anystream.models.api.ItemVerbState.IN_FLIGHT -> condition.and(itemProcessing()).andNot(waiting)
            anystream.models.api.ItemVerbState.WAITING -> condition.and(waiting)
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
                METADATA.ID,
                METADATA.TITLE,
                DIRECTORY.LIBRARY_ID,
                itemProcessing().`as`("processing"),
            ).from(MEDIA_LINK)
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(DSL.coalesce(MEDIA_LINK.METADATA_ID, MEDIA_LINK.ROOT_METADATA_ID)))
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

    override suspend fun findItemSummaries(mediaLinkIds: Collection<MediaLinkId>): List<ItemSummaryRow> =
        mediaLinkIds.chunked(ITEM_CHUNK_SIZE).flatMap { itemSummaries(MEDIA_LINK.ID.`in`(it), it.size) }

    override suspend fun itemDetail(mediaLinkId: MediaLinkId): ItemDetailRow? {
        val summary = findItemSummary(mediaLinkId) ?: return null
        val change = db
            .selectFrom(MEDIA_LINK_CHANGE)
            .where(MEDIA_LINK_CHANGE.MEDIA_LINK_ID.eq(mediaLinkId))
            .awaitFirstOrNull()
            ?.let {
                ItemChangeRow(
                    kind = ItemChangeKind.valueOf(it.change),
                    at = it.at,
                    cause = RunCause.valueOf(it.cause),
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
        var condition = isPresent()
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

    override suspend fun findRetryPayloads(files: Collection<MediaLinkId>): Map<MediaLinkId, String> =
        files
            .chunked(FILE_BATCH_SIZE)
            .flatMap { batch ->
                db
                    .select(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID, MEDIA_LINK_PROBLEM.STAGE, MEDIA_LINK_PROBLEM.CODE, MEDIA_LINK_PROBLEM.PAYLOAD)
                    .from(MEDIA_LINK_PROBLEM)
                    .where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.`in`(batch))
                    .fetchAsync()
                    .await()
            }.groupBy { (id) -> id!! }
            .mapNotNull { (id, problems) ->
                val payload = problems
                    .firstOrNull { (_, stage, code) -> stage == Stage.IDENTIFY.name && WAITING_CODES.any { it.name == code } }
                    ?.value4()
                    // Looking for another title doesn't start the later stages again when nothing changes.
                    ?.takeIf { payload -> !payload.replacesTitle() || problems.all { (_, stage) -> stage == Stage.IDENTIFY.name } }
                payload?.let { id to it }
            }.toMap()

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
            if (problem.code == ProblemCode.UNCERTAIN_MATCH) chooseTitles(listOf(problem.mediaLinkId), now)
            val actor = userId?.let { RunActor(problem.runId ?: JobId(0), RunCause.USER, it) }
            runs.recordChange(problem.mediaLinkId, ItemChange(ItemChangeKind.RESOLVED), actor, now)
            touchedFiles += problem.mediaLinkId
            true
        }

    override suspend fun acceptMatches(
        files: List<MediaLinkId>,
        userId: UserId?,
        now: Long,
    ): Int =
        files
            .chunked(FILE_BATCH_SIZE)
            .map { batch ->
                transaction(wakesWorkers = false) {
                    val isAccepted = MEDIA_LINK_PROBLEM.CODE
                        .eq(ProblemCode.UNCERTAIN_MATCH.name)
                        .and(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.`in`(batch))
                    val runIds = tx
                        .select(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID, MEDIA_LINK_PROBLEM.RUN_ID)
                        .from(MEDIA_LINK_PROBLEM)
                        .where(isAccepted)
                        .fetchAsync()
                        .await()
                        .associate { it.value1()!! to it.value2() }
                    if (runIds.isEmpty()) return@transaction 0
                    tx.deleteFrom(MEDIA_LINK_PROBLEM).where(isAccepted).awaitFirstOrNull()
                    chooseTitles(runIds.keys, now)
                    val changes = runIds.map { (file, runId) ->
                        MediaLinkChangeRecord(
                            mediaLinkId = file,
                            change = ItemChangeKind.RESOLVED.name,
                            at = now,
                            cause = (if (userId == null) RunCause.SYSTEM else RunCause.USER).name,
                            userId = userId,
                            runId = runId,
                        )
                    }
                    tx
                        .insertInto(MEDIA_LINK_CHANGE)
                        .set(changes)
                        .onConflict(MEDIA_LINK_CHANGE.MEDIA_LINK_ID)
                        .doUpdate()
                        .setNonKeyToExcluded()
                        .awaitFirstOrNull()
                    touchedFiles += runIds.keys
                    runIds.size
                }
            }.sum()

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

    private fun jobRecord(
        row: NewJobRow,
        id: Int,
        runId: Int,
        state: JobState,
        now: Long,
    ): JobRecord {
        val cancelled = state == JobState.CANCELLED
        return JobRecord(
            id = id,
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
            rootJobId = runId,
            priority = row.priority,
            shouldCancel = if (cancelled) 1 else 0,
            attemptCount = 0,
            maxAttempts = row.maxAttempts,
            nextAttemptAt = row.nextAttemptAt,
            claimedAt = null,
            claimedBy = null,
            lastError = null,
            createdAt = now,
            updatedAt = now,
            completedAt = now.takeIf { cancelled },
        )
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
        val code = runCatching { ProblemCode.valueOf(code) }.getOrNull() ?: return null
        return ItemProblemRow(
            id = id!!.toLong(),
            mediaLinkId = mediaLinkId,
            stage = Stage.valueOf(stage),
            target = target.orEmpty(),
            code = code,
            message = message,
            retryAt = retryAt,
            firstAt = firstAt,
            lastAt = lastAt,
            cause = RunCause.valueOf(cause),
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

        /** How many files and jobs are written in one transaction, others wait for that long. */
        private const val FILE_BATCH_SIZE = 500
        private const val DELETE_BATCH_SIZE = 5000

        /** How many files are read with one query. */
        private const val ITEM_CHUNK_SIZE = 500

        /** Long enough to add all jobs of a run, and how late it starts when the server was stopped meanwhile. */
        private const val HOLD_TIME = 10 * 60_000L

        /** Whoever cancels a run doesn't expect the same work again soon. */
        private const val CANCELLED_RETRY_DELAY = 24 * 60 * 60_000L

        /** Between two attempts, also when the provider asks for none. */
        private const val MIN_WAIT = 1_000L

        /** When a title is refreshed because one of its images couldn't be loaded. */
        private const val IMAGE_AGAIN_AFTER = 24 * 60 * 60_000L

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
