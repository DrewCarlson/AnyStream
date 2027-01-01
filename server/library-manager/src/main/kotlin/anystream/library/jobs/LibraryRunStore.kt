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
import anystream.db.tables.records.LibraryRunRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.JOB
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.LIBRARY_RUN
import anystream.db.tables.references.LIBRARY_RUN_ITEM
import anystream.db.tables.references.LIBRARY_RUN_STAGE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_CHANGE
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitRows
import anystream.db.util.fetchCountAsync
import anystream.models.DirectoryId
import anystream.models.ItemChangeKind
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.UserId
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.TableField
import org.jooq.impl.DSL
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.inline
import org.jooq.impl.DSL.max
import org.jooq.impl.DSL.min
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.selectOne

internal enum class ItemOutcome { PENDING, ADDED, UPDATED, UNCHANGED, REMOVED, ISSUE, CANCELLED }

internal data class RunActor(
    val runId: JobId,
    val cause: RunCause,
    val userId: UserId?,
)

/**
 * Run bookkeeping: counters, per-file outcomes, file problems and last changes.
 * Every write here is a fixed number of indexed statements so a job transition
 * costs the same regardless of how many files the run holds.
 */
internal class LibraryRunStore(
    private val db: DSLContext,
) {
    private val settled = mutableSetOf<JobId>()

    /** The runs that were settled with this, whose work can be deleted after the transaction. */
    val settledRuns: Set<JobId> get() = settled

    suspend fun createRun(
        id: JobId,
        row: NewJobRow,
    ) {
        val wholeLibrary = row.targetKind == TargetKind.LIBRARY && row.payload == null
        var topFolder = row.directoryId
        for (depth in 0 until MAX_FOLDER_DEPTH) {
            topFolder = db
                .select(DIRECTORY.PARENT_ID)
                .from(DIRECTORY)
                .where(DIRECTORY.ID.eq(topFolder))
                .awaitFirstOrNull()
                ?.value1() ?: break
        }
        val path = if (wholeLibrary) {
            "All folders"
        } else {
            db
                .select(DIRECTORY.FILE_PATH)
                .from(DIRECTORY)
                .where(DIRECTORY.ID.eq(row.directoryId))
                .awaitFirstOrNull()
                ?.value1() ?: row.targetPath
        }
        db
            .insertInto(LIBRARY_RUN)
            .set(LIBRARY_RUN.ID, id.value.toInt())
            .set(LIBRARY_RUN.LIBRARY_ID, row.libraryId)
            .set(LIBRARY_RUN.DIRECTORY_ID, topFolder.takeUnless { wholeLibrary })
            .set(LIBRARY_RUN.TARGET_PATH, path)
            .set(LIBRARY_RUN.KIND, row.toOperationKind().name)
            .set(LIBRARY_RUN.CAUSE, row.cause.name)
            .set(LIBRARY_RUN.REQUESTED_BY, row.requestedBy?.value)
            .set(LIBRARY_RUN.STARTED_AT, row.nextAttemptAt)
            .awaitFirstOrNull()
    }

    suspend fun isCancelRequested(runId: JobId): Boolean =
        db
            .select(LIBRARY_RUN.CANCEL_REQUESTED)
            .from(LIBRARY_RUN)
            .where(LIBRARY_RUN.ID.eq(runId.value.toInt()))
            .awaitFirstOrNull()
            ?.value1() == 1

    suspend fun requestCancel(runId: JobId) {
        db
            .update(LIBRARY_RUN)
            .set(LIBRARY_RUN.CANCEL_REQUESTED, 1)
            .where(LIBRARY_RUN.ID.eq(runId.value.toInt()))
            .and(LIBRARY_RUN.SETTLED_AT.isNull)
            .awaitFirstOrNull()
    }

    suspend fun actor(runId: JobId): RunActor? =
        db
            .select(LIBRARY_RUN.CAUSE, LIBRARY_RUN.REQUESTED_BY)
            .from(LIBRARY_RUN)
            .where(LIBRARY_RUN.ID.eq(runId.value.toInt()))
            .awaitFirstOrNull()
            ?.let { RunActor(runId, RunCause.valueOf(it.value1()!!), it.value2()?.let(::UserId)) }

    /** Moves [count] jobs between states in their run's counters; [from] is null for new ones. */
    suspend fun countJob(
        runId: JobId,
        stage: Stage,
        from: JobState?,
        to: JobState,
        count: Int = 1,
    ) {
        if (from == to) return
        val id = runId.value.toInt()
        val deltas = mutableMapOf(jobCounter(to) to count)
        if (from != null) deltas[jobCounter(from)] = -count
        if (stage == Stage.FETCH_IMAGE && (from == JobState.FAILED || to == JobState.FAILED)) {
            deltas[LIBRARY_RUN.BACKGROUND_FAILED] = if (to == JobState.FAILED) count else -count
        }
        val updated = adjust(id, deltas)
        if (updated == 0) return
        val total = if (from == null) count else 0
        val running = (if (to == JobState.RUNNING) count else 0) - (if (from == JobState.RUNNING) count else 0)
        val finished = (if (to.terminal) count else 0) - (if (from?.terminal == true) count else 0)
        db
            .insertInto(LIBRARY_RUN_STAGE)
            .set(LIBRARY_RUN_STAGE.RUN_ID, id)
            .set(LIBRARY_RUN_STAGE.STAGE, stage.name)
            .set(LIBRARY_RUN_STAGE.TOTAL, total)
            .set(LIBRARY_RUN_STAGE.RUNNING, running)
            .set(LIBRARY_RUN_STAGE.FINISHED, finished)
            .onConflict(LIBRARY_RUN_STAGE.RUN_ID, LIBRARY_RUN_STAGE.STAGE)
            .doUpdate()
            .set(LIBRARY_RUN_STAGE.TOTAL, LIBRARY_RUN_STAGE.TOTAL.plus(total))
            .set(LIBRARY_RUN_STAGE.RUNNING, LIBRARY_RUN_STAGE.RUNNING.plus(running))
            .set(LIBRARY_RUN_STAGE.FINISHED, LIBRARY_RUN_STAGE.FINISHED.plus(finished))
            .awaitFirstOrNull()
    }

    /** A folder that can't be read is more important than the files of the others. */
    suspend fun recordLastProblem(
        runId: JobId,
        problem: JobProblem,
    ) {
        db
            .update(LIBRARY_RUN)
            .set(LIBRARY_RUN.LAST_PROBLEM_CODE, problem.code.name)
            .set(LIBRARY_RUN.LAST_PROBLEM_MESSAGE, problem.message ?: problem.code.name)
            .where(LIBRARY_RUN.ID.eq(runId.value.toInt()))
            .and(LIBRARY_RUN.SETTLED_AT.isNull)
            .and(LIBRARY_RUN.LAST_PROBLEM_CODE.isDistinctFrom(ProblemCode.PATH_UNAVAILABLE.name))
            .awaitFirstOrNull()
    }

    /** Adds the [files] that aren't part of the run yet, unless it is settled. */
    suspend fun addFiles(
        runId: JobId,
        files: Collection<MediaLinkId>,
    ) {
        val id = runId.value.toInt()
        val isOpen = exists(selectOne().from(LIBRARY_RUN).where(LIBRARY_RUN.ID.eq(id)).and(LIBRARY_RUN.SETTLED_AT.isNull))
        val inserted = db
            .insertInto(LIBRARY_RUN_ITEM, LIBRARY_RUN_ITEM.RUN_ID, LIBRARY_RUN_ITEM.MEDIA_LINK_ID, LIBRARY_RUN_ITEM.WAS_READY)
            .select(
                DSL
                    .select(
                        inline(id),
                        MEDIA_LINK.ID,
                        DSL.`when`(MEDIA_LINK.FIRST_READY_AT.isNotNull, inline(1)).otherwise(inline(0)),
                    ).from(MEDIA_LINK)
                    .where(MEDIA_LINK.ID.`in`(files))
                    .and(isOpen),
            ).onConflictDoNothing()
            .awaitFirstOrNull() ?: 0
        if (inserted > 0) adjust(id, mapOf(LIBRARY_RUN.FILES_TOTAL to inserted))
    }

    suspend fun recordRemoved(
        runId: JobId,
        files: Collection<MediaLinkId>,
    ) {
        val id = runId.value.toInt()
        val inserted = files
            .fold(db.insertInto(LIBRARY_RUN_ITEM, LIBRARY_RUN_ITEM.RUN_ID, LIBRARY_RUN_ITEM.MEDIA_LINK_ID)) { insert, file ->
                insert.values(id, file)
            }.onConflictDoNothing()
            .awaitFirstOrNull() ?: 0
        val isChanged = LIBRARY_RUN_ITEM.RUN_ID
            .eq(id)
            .and(LIBRARY_RUN_ITEM.MEDIA_LINK_ID.`in`(files))
            .and(LIBRARY_RUN_ITEM.OUTCOME.ne(ItemOutcome.REMOVED.name))
        val previous = db
            .select(LIBRARY_RUN_ITEM.OUTCOME)
            .from(LIBRARY_RUN_ITEM)
            .where(isChanged)
            .fetchAsync()
            .await()
            .map { ItemOutcome.valueOf(it.value1()!!) }
        db
            .update(LIBRARY_RUN_ITEM)
            .set(LIBRARY_RUN_ITEM.OUTCOME, ItemOutcome.REMOVED.name)
            .where(isChanged)
            .awaitFirstOrNull()
        if (inserted > 0) adjust(id, mapOf(LIBRARY_RUN.FILES_TOTAL to inserted))
        countOutcomes(id, previous, List(previous.size) { ItemOutcome.REMOVED })
    }

    suspend fun markChanged(
        runId: JobId,
        file: MediaLinkId,
    ) {
        db
            .update(LIBRARY_RUN_ITEM)
            .set(LIBRARY_RUN_ITEM.CHANGED, 1)
            .where(LIBRARY_RUN_ITEM.RUN_ID.eq(runId.value.toInt()))
            .and(LIBRARY_RUN_ITEM.MEDIA_LINK_ID.eq(file))
            .awaitFirstOrNull()
    }

    /** Records the outcome of [files], or of all in the run, once their last foreground job in it has finished. */
    suspend fun finishFiles(
        runId: JobId,
        files: Collection<MediaLinkId>? = null,
        cancelled: Boolean = false,
    ) {
        if (files?.isEmpty() == true) return
        val id = runId.value.toInt()
        val hasActiveJobs = exists(
            selectOne()
                .from(JOB)
                .where(JOB.ROOT_JOB_ID.eq(id))
                .and(JOB.TARGET_ID.eq(LIBRARY_RUN_ITEM.MEDIA_LINK_ID.coerce(JOB.TARGET_ID)))
                .and(JOB.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name)),
        )
        val hasBlockingProblem = exists(
            selectOne()
                .from(MEDIA_LINK_PROBLEM)
                .where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.eq(LIBRARY_RUN_ITEM.MEDIA_LINK_ID))
                .and(MEDIA_LINK_PROBLEM.CODE.`in`(BLOCKING_CODES)),
        )
        val isReady = exists(
            selectOne()
                .from(MEDIA_LINK)
                .where(MEDIA_LINK.ID.eq(LIBRARY_RUN_ITEM.MEDIA_LINK_ID))
                .and(MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.READY.name)),
        )
        val hasIssue = DSL.`when`<String?>(hasBlockingProblem, ItemOutcome.ISSUE.name)
        val outcome = if (cancelled) {
            hasIssue.otherwise(ItemOutcome.CANCELLED.name)
        } else {
            hasIssue
                .`when`(isReady.and(LIBRARY_RUN_ITEM.WAS_READY.eq(0)), ItemOutcome.ADDED.name)
                .`when`(LIBRARY_RUN_ITEM.CHANGED.eq(1), ItemOutcome.UPDATED.name)
                .otherwise(ItemOutcome.UNCHANGED.name)
        }
        val outcomes = db
            .update(LIBRARY_RUN_ITEM)
            .set(LIBRARY_RUN_ITEM.OUTCOME, outcome)
            .where(LIBRARY_RUN_ITEM.RUN_ID.eq(id))
            .and(files?.let { LIBRARY_RUN_ITEM.MEDIA_LINK_ID.`in`(it) } ?: DSL.noCondition())
            .and(LIBRARY_RUN_ITEM.OUTCOME.eq(ItemOutcome.PENDING.name))
            .andNot(hasActiveJobs)
            .returningResult(LIBRARY_RUN_ITEM.OUTCOME)
            .awaitRows { rows -> rows.map { ItemOutcome.valueOf(it.value1()!!) } }
        countOutcomes(id, List(outcomes.size) { ItemOutcome.PENDING }, outcomes)
    }

    private suspend fun countOutcomes(
        runId: Int,
        previous: List<ItemOutcome>,
        outcomes: List<ItemOutcome>,
    ) {
        if (outcomes.isEmpty()) return
        val deltas = mutableMapOf<TableField<LibraryRunRecord, Int?>, Int>()
        previous.mapNotNull(::outcomeCounter).forEach { deltas[it] = (deltas[it] ?: 0) - 1 }
        outcomes.mapNotNull(::outcomeCounter).forEach { deltas[it] = (deltas[it] ?: 0) + 1 }
        deltas[LIBRARY_RUN.FILES_FINISHED] = previous.count { it == ItemOutcome.PENDING }
        adjust(runId, deltas)
    }

    private suspend fun fileExists(file: MediaLinkId): Boolean = anyRow(selectOne().from(MEDIA_LINK).where(MEDIA_LINK.ID.eq(file)))

    /** @param payload of the job that has to be done again. */
    suspend fun raiseProblem(
        file: MediaLinkId,
        stage: Stage,
        target: String,
        problem: JobProblem,
        retryAt: Long?,
        actor: RunActor?,
        now: Long,
        payload: String? = null,
    ) {
        if (!fileExists(file)) return
        // After the last retry by itself, a manual one starts from the beginning.
        val isSame = if (problem.code in WAITING_CODES) isWaiting() else MEDIA_LINK_PROBLEM.CODE.eq(problem.code.name)
        db
            .insertInto(MEDIA_LINK_PROBLEM)
            .set(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID, file)
            .set(MEDIA_LINK_PROBLEM.STAGE, stage.name)
            .set(MEDIA_LINK_PROBLEM.TARGET, target)
            .set(MEDIA_LINK_PROBLEM.CODE, problem.code.name)
            .set(MEDIA_LINK_PROBLEM.MESSAGE, problem.message)
            .set(MEDIA_LINK_PROBLEM.RETRY_AT, retryAt)
            .set(MEDIA_LINK_PROBLEM.PAYLOAD, payload)
            .set(MEDIA_LINK_PROBLEM.FIRST_AT, now)
            .set(MEDIA_LINK_PROBLEM.LAST_AT, now)
            .set(MEDIA_LINK_PROBLEM.CAUSE, (actor?.cause ?: RunCause.SYSTEM).name)
            .set(MEDIA_LINK_PROBLEM.RUN_ID, actor?.runId?.value?.toInt())
            .onConflict(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID, MEDIA_LINK_PROBLEM.STAGE, MEDIA_LINK_PROBLEM.TARGET)
            .doUpdate()
            .set(MEDIA_LINK_PROBLEM.CODE, problem.code.name)
            .set(MEDIA_LINK_PROBLEM.MESSAGE, problem.message)
            .set(MEDIA_LINK_PROBLEM.RETRY_AT, retryAt)
            .set(MEDIA_LINK_PROBLEM.PAYLOAD, payload)
            .set(MEDIA_LINK_PROBLEM.FIRST_AT, DSL.`when`(isSame, MEDIA_LINK_PROBLEM.FIRST_AT).otherwise(now))
            .set(MEDIA_LINK_PROBLEM.LAST_AT, now)
            .set(MEDIA_LINK_PROBLEM.CAUSE, (actor?.cause ?: RunCause.SYSTEM).name)
            .set(MEDIA_LINK_PROBLEM.RUN_ID, actor?.runId?.value?.toInt())
            .awaitFirstOrNull()
    }

    private fun isWaiting(): Condition =
        MEDIA_LINK_PROBLEM.CODE.`in`(WAITING_CODES.map { it.name }).and(MEDIA_LINK_PROBLEM.RETRY_AT.isNotNull)

    /** Since when the first of the [files] waits for the provider, null when this is the first time. */
    suspend fun waitingSince(
        files: Collection<MediaLinkId>,
        stage: Stage,
        target: String,
    ): Long? =
        db
            .select(min(MEDIA_LINK_PROBLEM.FIRST_AT))
            .from(MEDIA_LINK_PROBLEM)
            .where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.`in`(files))
            .and(MEDIA_LINK_PROBLEM.STAGE.eq(stage.name))
            .and(MEDIA_LINK_PROBLEM.TARGET.eq(target))
            .and(isWaiting())
            .awaitFirstOrNull()
            ?.value1()

    suspend fun clearProblem(
        file: MediaLinkId,
        stage: Stage,
        target: String?,
    ): Boolean {
        var delete = db
            .deleteFrom(MEDIA_LINK_PROBLEM)
            .where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.eq(file))
            .and(MEDIA_LINK_PROBLEM.STAGE.eq(stage.name))
        if (target != null) delete = delete.and(MEDIA_LINK_PROBLEM.TARGET.eq(target))
        return (delete.awaitFirstOrNull() ?: 0) > 0
    }

    suspend fun recordChange(
        file: MediaLinkId,
        change: ItemChange,
        actor: RunActor?,
        now: Long,
    ) {
        if (!fileExists(file)) return
        val current = db
            .select(MEDIA_LINK_CHANGE.CHANGE, MEDIA_LINK_CHANGE.RUN_ID)
            .from(MEDIA_LINK_CHANGE)
            .where(MEDIA_LINK_CHANGE.MEDIA_LINK_ID.eq(file))
            .awaitFirstOrNull()
        // Within one run the match explains the file better than the artwork and
        // metadata fetched right after it, so those don't overwrite it.
        val sameRun = actor != null && current?.value2() == actor.runId.value.toInt()
        if (sameRun && current.value1() in MATCH_CHANGES && change.kind.name !in MATCH_CHANGES) return
        db
            .insertInto(MEDIA_LINK_CHANGE)
            .set(MEDIA_LINK_CHANGE.MEDIA_LINK_ID, file)
            .set(MEDIA_LINK_CHANGE.CHANGE, change.kind.name)
            .set(MEDIA_LINK_CHANGE.AT, now)
            .set(MEDIA_LINK_CHANGE.CAUSE, (actor?.cause ?: RunCause.SYSTEM).name)
            .set(MEDIA_LINK_CHANGE.USER_ID, actor?.userId)
            .set(MEDIA_LINK_CHANGE.RUN_ID, actor?.runId?.value?.toInt())
            .set(MEDIA_LINK_CHANGE.TITLE, change.title)
            .onConflict(MEDIA_LINK_CHANGE.MEDIA_LINK_ID)
            .doUpdate()
            .set(MEDIA_LINK_CHANGE.CHANGE, change.kind.name)
            .set(MEDIA_LINK_CHANGE.AT, now)
            .set(MEDIA_LINK_CHANGE.CAUSE, (actor?.cause ?: RunCause.SYSTEM).name)
            .set(MEDIA_LINK_CHANGE.USER_ID, actor?.userId)
            .set(MEDIA_LINK_CHANGE.RUN_ID, actor?.runId?.value?.toInt())
            .set(MEDIA_LINK_CHANGE.TITLE, change.title)
            .awaitFirstOrNull()
    }

    /**
     * Completes a run once no foreground work is left and settles it once nothing
     * at all is left. A completed run's result stays as it was while background
     * work (artwork) finishes.
     */
    suspend fun checkSettle(
        runId: JobId,
        now: Long,
    ) {
        val id = runId.value.toInt()
        val run = db.selectFrom(LIBRARY_RUN).where(LIBRARY_RUN.ID.eq(id)).awaitFirstOrNull() ?: return
        if (run.settledAt != null) return
        val active = run.jobsPending!! + run.jobsRunning!!
        val background = backgroundActive(run)
        if (run.completedAt == null && active == background) {
            finishFiles(runId, cancelled = run.cancelRequested == 1)
            complete(runId, now)
        }
        if (active == 0) {
            db
                .update(LIBRARY_RUN)
                .set(LIBRARY_RUN.SETTLED_AT, now)
                .where(LIBRARY_RUN.ID.eq(id))
                .awaitFirstOrNull()
            settled += runId
        }
    }

    private suspend fun complete(
        runId: JobId,
        now: Long,
    ) {
        val id = runId.value.toInt()
        val run = db.selectFrom(LIBRARY_RUN).where(LIBRARY_RUN.ID.eq(id)).awaitFirstOrNull() ?: return
        val kind = OperationKind.valueOf(run.kind)
        val fileRun = kind.isFileRun
        // They are continued in another run, nothing went wrong in this one.
        val waiting = db.fetchCountAsync(
            JOB,
            JOB.ROOT_JOB_ID.eq(id),
            JOB.STATE.eq(JobState.FAILED.name),
            JOB.LAST_ERROR.startsWith(WAITING_ERROR),
        )
        val foregroundFailed = run.jobsFailed!! - waiting - if (fileRun) run.backgroundFailed!! else 0
        val issues = run.issues!!
        val state = when {
            run.cancelRequested == 1 || run.jobsCancelled!! > 0 -> {
                ScanState.Cancelled
            }

            issues > 0 || foregroundFailed > 0 -> {
                if (run.filesFinished!! > issues || run.jobsDone!! > 0) ScanState.Partial else ScanState.Failed
            }

            else -> {
                ScanState.Completed
            }
        }
        var lastTask = db
            .select(max(JOB.UPDATED_AT))
            .from(JOB)
            .where(JOB.ROOT_JOB_ID.eq(id))
        if (fileRun) lastTask = lastTask.and(JOB.STAGE.ne(Stage.FETCH_IMAGE.name))
        val completedAt = lastTask.awaitFirstOrNull()?.value1() ?: now
        db
            .update(LIBRARY_RUN)
            .set(LIBRARY_RUN.STATE, state.name)
            .set(LIBRARY_RUN.COMPLETED_AT, completedAt)
            .where(LIBRARY_RUN.ID.eq(id))
            .awaitFirstOrNull()
        if (kind == OperationKind.SCAN) {
            var directories = db
                .update(DIRECTORY)
                .set(DIRECTORY.LAST_SCANNED_AT, DSL.greatest(DSL.coalesce(DIRECTORY.LAST_SCANNED_AT, 0L), DSL.`val`(completedAt)))
                .where(DIRECTORY.LIBRARY_ID.eq(run.libraryId))
                .and(DIRECTORY.PARENT_ID.isNull)
            // The target is a folder in the library folder when only that one was scanned.
            run.directoryId?.let { directories = directories.and(DIRECTORY.ID.eq(it)).and(DIRECTORY.FILE_PATH.eq(run.targetPath)) }
            directories.awaitFirstOrNull()
        }
    }

    private suspend fun backgroundActive(run: LibraryRunRecord): Int {
        if (!OperationKind.valueOf(run.kind).isFileRun) return 0
        return db
            .select(LIBRARY_RUN_STAGE.TOTAL.minus(LIBRARY_RUN_STAGE.FINISHED))
            .from(LIBRARY_RUN_STAGE)
            .where(LIBRARY_RUN_STAGE.RUN_ID.eq(run.id))
            .and(LIBRARY_RUN_STAGE.STAGE.eq(Stage.FETCH_IMAGE.name))
            .awaitFirstOrNull()
            ?.value1() ?: 0
    }

    /** Recomputes an unsettled run's counters from its job rows and run items. */
    suspend fun rebuild(
        runId: JobId,
        now: Long,
    ) {
        val id = runId.value.toInt()
        val counts = db
            .select(JOB.STAGE, JOB.STATE, DSL.count())
            .from(JOB)
            .where(JOB.ROOT_JOB_ID.eq(id))
            .groupBy(JOB.STAGE, JOB.STATE)
            .fetchAsync()
            .await()
            .map { Triple(Stage.valueOf(it.value1()!!), JobState.valueOf(it.value2()!!), it.value3()) }
        val outcomes = db
            .select(LIBRARY_RUN_ITEM.OUTCOME, DSL.count())
            .from(LIBRARY_RUN_ITEM)
            .where(LIBRARY_RUN_ITEM.RUN_ID.eq(id))
            .groupBy(LIBRARY_RUN_ITEM.OUTCOME)
            .fetchAsync()
            .await()
            .associate { ItemOutcome.valueOf(it.value1()!!) to it.value2() }

        fun jobs(state: JobState) = counts.filter { it.second == state }.sumOf { it.third }
        db
            .update(LIBRARY_RUN)
            .set(LIBRARY_RUN.JOBS_PENDING, jobs(JobState.PENDING))
            .set(LIBRARY_RUN.JOBS_RUNNING, jobs(JobState.RUNNING))
            .set(LIBRARY_RUN.JOBS_DONE, jobs(JobState.DONE))
            .set(LIBRARY_RUN.JOBS_FAILED, jobs(JobState.FAILED))
            .set(LIBRARY_RUN.JOBS_CANCELLED, jobs(JobState.CANCELLED))
            .set(
                LIBRARY_RUN.BACKGROUND_FAILED,
                counts.filter { it.first == Stage.FETCH_IMAGE && it.second == JobState.FAILED }.sumOf { it.third },
            ).set(LIBRARY_RUN.FILES_TOTAL, outcomes.values.sum())
            .set(LIBRARY_RUN.FILES_FINISHED, outcomes.filterKeys { it != ItemOutcome.PENDING }.values.sum())
            .set(LIBRARY_RUN.ADDED, outcomes[ItemOutcome.ADDED] ?: 0)
            .set(LIBRARY_RUN.UPDATED, outcomes[ItemOutcome.UPDATED] ?: 0)
            .set(LIBRARY_RUN.UNCHANGED, outcomes[ItemOutcome.UNCHANGED] ?: 0)
            .set(LIBRARY_RUN.REMOVED, outcomes[ItemOutcome.REMOVED] ?: 0)
            .set(LIBRARY_RUN.ISSUES, outcomes[ItemOutcome.ISSUE] ?: 0)
            .where(LIBRARY_RUN.ID.eq(id))
            .and(LIBRARY_RUN.SETTLED_AT.isNull)
            .awaitFirstOrNull()
        db.deleteFrom(LIBRARY_RUN_STAGE).where(LIBRARY_RUN_STAGE.RUN_ID.eq(id)).awaitFirstOrNull()
        counts.groupBy { it.first }.forEach { (stage, rows) ->
            db
                .insertInto(LIBRARY_RUN_STAGE)
                .set(LIBRARY_RUN_STAGE.RUN_ID, id)
                .set(LIBRARY_RUN_STAGE.STAGE, stage.name)
                .set(LIBRARY_RUN_STAGE.TOTAL, rows.sumOf { it.third })
                .set(LIBRARY_RUN_STAGE.RUNNING, rows.filter { it.second == JobState.RUNNING }.sumOf { it.third })
                .set(LIBRARY_RUN_STAGE.FINISHED, rows.filter { it.second.terminal }.sumOf { it.third })
                .awaitFirstOrNull()
        }
        checkSettle(runId, now)
    }

    suspend fun unsettledRuns(): List<JobId> =
        db
            .select(LIBRARY_RUN.ID)
            .from(LIBRARY_RUN)
            .where(LIBRARY_RUN.SETTLED_AT.isNull)
            .fetchAsync()
            .await()
            .map { JobId(it.value1()!!.toLong()) }

    /** Settled runs with jobs and files that nothing in another run waits on. */
    suspend fun runsToCompact(): List<JobId> {
        val child = JOB.`as`("child")
        val parent = JOB.`as`("parent")
        return db
            .select(LIBRARY_RUN.ID)
            .from(LIBRARY_RUN)
            .where(LIBRARY_RUN.SETTLED_AT.isNotNull)
            .and(exists(selectOne().from(JOB).where(JOB.ROOT_JOB_ID.eq(LIBRARY_RUN.ID))))
            .and(
                notExists(
                    selectOne()
                        .from(child)
                        .join(parent)
                        .on(child.PARENT_JOB_ID.eq(parent.ID))
                        .where(parent.ROOT_JOB_ID.eq(LIBRARY_RUN.ID))
                        .and(child.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name)),
                ),
            ).fetchAsync()
            .await()
            .map { JobId(it.value1()!!.toLong()) }
    }

    /** Deletes up to [limit] files and jobs of a settled run, false when nothing was left. */
    suspend fun deleteWork(
        runId: JobId,
        limit: Int,
    ): Boolean {
        val id = runId.value.toInt()
        val files = DSL
            .select(LIBRARY_RUN_ITEM.rowid())
            .from(LIBRARY_RUN_ITEM)
            .where(LIBRARY_RUN_ITEM.RUN_ID.eq(id))
            .limit(limit)
        // The root is the oldest and has to be the last, as the others are found by it.
        val jobs = DSL
            .select(JOB.ID)
            .from(JOB)
            .where(JOB.ROOT_JOB_ID.eq(id))
            .orderBy(JOB.ID.desc())
            .limit(limit)
        val deletedFiles = db.deleteFrom(LIBRARY_RUN_ITEM).where(LIBRARY_RUN_ITEM.rowid().`in`(files)).awaitFirstOrNull() ?: 0
        if (deletedFiles > 0) return true
        return (db.deleteFrom(JOB).where(JOB.ID.`in`(jobs)).awaitFirstOrNull() ?: 0) > 0
    }

    /** Keeps only the latest settled run per library, folder and kind, and those whose jobs are still needed. */
    suspend fun deleteReplacedRuns() {
        val newer = LIBRARY_RUN.`as`("newer")
        db
            .deleteFrom(LIBRARY_RUN)
            .where(LIBRARY_RUN.SETTLED_AT.isNotNull)
            .and(notExists(selectOne().from(JOB).where(JOB.ROOT_JOB_ID.eq(LIBRARY_RUN.ID))))
            .and(
                exists(
                    selectOne()
                        .from(newer)
                        .where(newer.LIBRARY_ID.eq(LIBRARY_RUN.LIBRARY_ID))
                        .and(newer.DIRECTORY_ID.isNotDistinctFrom(LIBRARY_RUN.DIRECTORY_ID))
                        .and(newer.KIND.eq(LIBRARY_RUN.KIND))
                        .and(newer.ID.gt(LIBRARY_RUN.ID)),
                ),
            ).awaitFirstOrNull()
        // Whole-library scans are split into folder scans, so a settled one adds nothing.
        db
            .deleteFrom(LIBRARY_RUN)
            .where(LIBRARY_RUN.KIND.eq(OperationKind.SCAN.name))
            .and(LIBRARY_RUN.DIRECTORY_ID.isNull)
            .and(LIBRARY_RUN.SETTLED_AT.isNotNull)
            .and(notExists(selectOne().from(JOB).where(JOB.ROOT_JOB_ID.eq(LIBRARY_RUN.ID))))
            .awaitFirstOrNull()
    }

    suspend fun list(
        libraryId: LibraryId?,
        directoryId: DirectoryId?,
        kind: OperationKind?,
        state: ScanState?,
        limit: Int,
        before: JobId?,
    ): List<OperationSummaryRow> {
        var condition = DSL.noCondition()
        if (libraryId != null) condition = condition.and(LIBRARY_RUN.LIBRARY_ID.eq(libraryId))
        if (directoryId != null) {
            condition = condition.and(
                LIBRARY_RUN.DIRECTORY_ID.eq(directoryId).or(
                    LIBRARY_RUN.DIRECTORY_ID.isNull.and(
                        LIBRARY_RUN.LIBRARY_ID.eq(
                            DSL.select(DIRECTORY.LIBRARY_ID).from(DIRECTORY).where(DIRECTORY.ID.eq(directoryId)),
                        ),
                    ),
                ),
            )
        }
        if (kind != null) condition = condition.and(LIBRARY_RUN.KIND.eq(kind.name))
        if (state != null) condition = condition.and(LIBRARY_RUN.STATE.eq(state.name))
        if (before != null) {
            val cursor = db
                .select(LIBRARY_RUN.STARTED_AT)
                .from(LIBRARY_RUN)
                .where(LIBRARY_RUN.ID.eq(before.value.toInt()))
                .awaitFirstOrNull()
                ?.value1() ?: return emptyList()
            condition = condition.and(
                LIBRARY_RUN.STARTED_AT
                    .lt(cursor)
                    .or(LIBRARY_RUN.STARTED_AT.eq(cursor).and(LIBRARY_RUN.ID.lt(before.value.toInt()))),
            )
        }
        return summaries(condition, limit)
    }

    suspend fun active(): List<OperationSummaryRow> = summaries(LIBRARY_RUN.SETTLED_AT.isNull, Int.MAX_VALUE)

    suspend fun summary(id: JobId): OperationSummaryRow? = summaries(LIBRARY_RUN.ID.eq(id.value.toInt()), 1).firstOrNull()

    private suspend fun summaries(
        condition: org.jooq.Condition,
        limit: Int,
    ): List<OperationSummaryRow> {
        val runs = db
            .select(LIBRARY_RUN.asterisk(), LIBRARY.NAME)
            .from(LIBRARY_RUN)
            .leftJoin(LIBRARY)
            .on(LIBRARY.ID.eq(LIBRARY_RUN.LIBRARY_ID))
            .where(condition)
            .orderBy(LIBRARY_RUN.STARTED_AT.desc(), LIBRARY_RUN.ID.desc())
            .limit(limit)
            .fetchAsync()
            .await()
        if (runs.isEmpty()) return emptyList()
        val stages = db
            .selectFrom(LIBRARY_RUN_STAGE)
            .where(LIBRARY_RUN_STAGE.RUN_ID.`in`(runs.map { it.get(LIBRARY_RUN.ID) }))
            .fetchAsync()
            .await()
            .groupBy { it.runId }
        return runs.map { record ->
            val run = record.into(LIBRARY_RUN)
            toSummary(run, record.get(LIBRARY.NAME), stages[run.id].orEmpty())
        }
    }

    private fun toSummary(
        run: LibraryRunRecord,
        libraryName: String?,
        stages: List<anystream.db.tables.records.LibraryRunStageRecord>,
    ): OperationSummaryRow {
        val kind = OperationKind.valueOf(run.kind)
        val cause = RunCause.valueOf(run.cause!!)
        val progress = stages.associate {
            Stage.valueOf(it.stage) to StageProgress(it.total!!, it.finished!!, it.running!!)
        }
        val background = if (kind.isFileRun) progress[Stage.FETCH_IMAGE]?.let { it.total - it.done } ?: 0 else 0
        val discovery = progress[Stage.DISCOVER]
        return OperationSummaryRow(
            rootJobId = JobId(run.id!!.toLong()),
            kind = kind,
            trigger = if (cause == RunCause.USER) JobTrigger.MANUAL else JobTrigger.AUTO,
            libraryId = run.libraryId,
            libraryName = libraryName,
            directoryId = run.directoryId,
            targetPath = run.targetPath,
            state = ScanState.valueOf(run.state!!),
            startedAt = run.startedAt,
            completedAt = run.completedAt,
            totalDescendants = progress.values.sumOf { it.total },
            pendingCount = run.jobsPending!!,
            runningCount = run.jobsRunning!!,
            doneCount = run.jobsDone!!,
            failedCount = run.jobsFailed!!,
            cancelledCount = run.jobsCancelled!!,
            perStageProgress = progress,
            dominantStage = null,
            itemsAdded = run.added!!,
            itemsFailed = run.issues!!,
            itemsSkipped = run.unchanged!!,
            lastError = run.lastProblemMessage,
            filesTotal = run.filesTotal!!,
            filesProcessed = run.filesFinished!!,
            itemsUpdated = run.updated!!,
            itemsRemoved = run.removed!!,
            discoveryComplete = discovery == null || discovery.total == discovery.done,
            backgroundTasks = background,
            diagnosticsAvailable = run.settledAt == null,
            cause = cause,
            requestedBy = run.requestedBy?.let(::UserId),
            lastProblemCode = run.lastProblemCode?.let { runCatching { ProblemCode.valueOf(it) }.getOrNull() },
        )
    }

    private suspend fun adjust(
        runId: Int,
        deltas: Map<TableField<LibraryRunRecord, Int?>, Int>,
    ): Int {
        if (deltas.isEmpty()) return 0
        val values: Map<Field<*>, Field<*>> = deltas.mapValues { (field, delta) -> field.plus(delta) }
        return db
            .update(LIBRARY_RUN)
            .set(values)
            .where(LIBRARY_RUN.ID.eq(runId))
            .awaitFirstOrNull() ?: 0
    }

    private suspend fun anyRow(query: org.jooq.Select<*>): Boolean =
        db.select(DSL.field(exists(query))).awaitFirstOrNull()?.value1() == true

    private fun jobCounter(state: JobState): TableField<LibraryRunRecord, Int?> =
        when (state) {
            JobState.PENDING -> LIBRARY_RUN.JOBS_PENDING
            JobState.RUNNING -> LIBRARY_RUN.JOBS_RUNNING
            JobState.DONE -> LIBRARY_RUN.JOBS_DONE
            JobState.FAILED -> LIBRARY_RUN.JOBS_FAILED
            JobState.CANCELLED -> LIBRARY_RUN.JOBS_CANCELLED
        }

    private fun outcomeCounter(outcome: ItemOutcome): TableField<LibraryRunRecord, Int?>? =
        when (outcome) {
            ItemOutcome.ADDED -> LIBRARY_RUN.ADDED
            ItemOutcome.UPDATED -> LIBRARY_RUN.UPDATED
            ItemOutcome.UNCHANGED -> LIBRARY_RUN.UNCHANGED
            ItemOutcome.REMOVED -> LIBRARY_RUN.REMOVED
            ItemOutcome.ISSUE -> LIBRARY_RUN.ISSUES
            ItemOutcome.PENDING, ItemOutcome.CANCELLED -> null
        }

    private companion object {
        const val MAX_FOLDER_DEPTH = 64
        val BLOCKING_CODES = ProblemCode.entries.filter { it.blocking }.map { it.name }
        val MATCH_CHANGES = setOf(
            ItemChangeKind.MATCHED.name,
            ItemChangeKind.MATCH_CHANGED.name,
            ItemChangeKind.MANUALLY_MATCHED.name,
        )
    }
}

internal val JobState.terminal: Boolean
    get() = this == JobState.DONE || this == JobState.FAILED || this == JobState.CANCELLED

internal val OperationKind.isFileRun: Boolean
    get() = this == OperationKind.SCAN || this == OperationKind.IDENTIFY
