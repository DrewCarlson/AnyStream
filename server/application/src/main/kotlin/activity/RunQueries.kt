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
import anystream.db.SettingsDao
import anystream.db.WorkTarget
import anystream.db.isPresent
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.JOB
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.db.tables.references.METADATA
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.library.jobs.JobState
import anystream.library.jobs.TargetKind
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.ProblemCode
import anystream.models.Stage
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private val WAITING_CODES = listOf(ProblemCode.WAITING_FOR_DETAILS, ProblemCode.PROVIDER_UNAVAILABLE).map { it.name }

/** These always ask the provider. */
private val PROVIDER_STAGES = listOf(Stage.REFRESH_METADATA, Stage.FETCH_IMAGE).map { it.name }

/** Files of a cancelled run are tried again after a day, which nobody waits for. */
private val MAX_LATER = 3.hours

internal fun Long.toInstant(): Instant = Instant.fromEpochMilliseconds(this)

/** Files that need a decision of somebody. */
data class Attention(
    val count: Int = 0,
    val newestAt: Instant? = null,
)

/** What the activity has to know about the queue of the libraries, with few and small queries. */
@SingleIn(ServerScope::class)
@Inject
class RunQueries(
    private val db: DSLContext,
    private val settings: SettingsDao,
) {
    /** Those of the [runs] that can only go on with another attempt to reach the provider, with the time of it. */
    suspend fun findWaits(runs: Collection<JobId>): Map<JobId, Instant> {
        if (runs.isEmpty()) return emptyMap()
        val parent = JOB.`as`("parent")
        // Others that wait for one of these are held by it.
        val canStart = JOB.PARENT_JOB_ID.isNull.or(parent.STATE.eq(JobState.DONE.name))
        return runs
            .chunked(MAX_VALUES)
            .flatMap { ids ->
                db
                    .select(JOB.ROOT_JOB_ID, JOB.STAGE, JOB.NEXT_ATTEMPT_AT, JOB.LAST_ERROR)
                    .from(JOB)
                    .leftJoin(parent)
                    .on(parent.ID.eq(JOB.PARENT_JOB_ID))
                    .where(
                        JOB.ROOT_JOB_ID.`in`(ids.map { it.value.toInt() }),
                        JOB.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name),
                        canStart,
                    )
                    // Those with new work come first, then the others don't have to be read.
                    .orderBy(JOB.LAST_ERROR.isNotNull)
                    .limit(MAX_JOBS)
                    .fetchAsync()
                    .await()
            }.groupBy { JobId(it.value1()!!.toLong()) }
            .filterValues { jobs -> jobs.all { it.value4() != null } }
            .let { retried ->
                val failed = findRunsWithoutProvider(retried.keys)
                retried.filter { (id, jobs) -> id in failed || jobs.all { it.value2() in PROVIDER_STAGES } }
            }.mapValues { (_, jobs) -> jobs.minOf { it.value3()!! }.toInstant() }
    }

    private suspend fun findRunsWithoutProvider(runs: Collection<JobId>): Set<JobId> {
        if (runs.isEmpty()) return emptySet()
        return db
            .selectDistinct(MEDIA_LINK_PROBLEM.RUN_ID)
            .from(MEDIA_LINK_PROBLEM)
            .where(
                MEDIA_LINK_PROBLEM.CODE.`in`(WAITING_CODES),
                MEDIA_LINK_PROBLEM.RUN_ID.`in`(runs.map { it.value.toInt() }),
            ).fetchAsync()
            .await()
            .mapNotNull { it.value1()?.let { id -> JobId(id.toLong()) } }
            .toSet()
    }

    /** Starts the next attempt of the [runs] now, the workers look for it every second. */
    suspend fun startNow(
        runs: Collection<JobId>,
        now: Instant,
    ) {
        val time = now.toEpochMilliseconds()
        db
            .update(JOB)
            .set(JOB.NEXT_ATTEMPT_AT, time)
            .set(JOB.UPDATED_AT, time)
            .where(
                JOB.ROOT_JOB_ID.`in`(runs.map { it.value.toInt() }),
                JOB.STATE.eq(JobState.PENDING.name),
                JOB.NEXT_ATTEMPT_AT.gt(time),
            ).awaitFirstOrNull()
    }

    /** The next attempt for files whose title the provider still loads, when their run is over. */
    internal suspend fun findLaterAttempt(now: Instant): LaterAttempt? =
        db
            .select(DSL.min(MEDIA_LINK_PROBLEM.RETRY_AT), DSL.min(MEDIA_LINK_PROBLEM.FIRST_AT))
            .from(MEDIA_LINK_PROBLEM)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID))
            .where(isTriedLater(now))
            .awaitFirstOrNull()
            ?.let { (retryAt, firstAt) -> retryAt?.let { LaterAttempt(it.toInstant(), (firstAt ?: it).toInstant()) } }

    /** What the [runs] wait for, and the files of [findLaterAttempt]. */
    internal suspend fun findWaitingTargets(
        runs: Collection<JobId>,
        now: Instant,
    ): List<WorkTarget> {
        val ofRuns = runs.chunked(MAX_VALUES).flatMap { ids ->
            db
                .select(JOB.TARGET_KIND, JOB.TARGET_ID)
                .from(JOB)
                .where(JOB.ROOT_JOB_ID.`in`(ids.map { it.value.toInt() }), JOB.STATE.eq(JobState.PENDING.name), JOB.LAST_ERROR.isNotNull)
                .limit(MAX_WAITING)
                .fetchAsync()
                .await()
                .mapNotNull { (kind, id) -> workTargetOf(TargetKind.valueOf(kind!!), id!!) }
        }
        val later = db
            .selectDistinct(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID)
            .from(MEDIA_LINK_PROBLEM)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID))
            .where(isTriedLater(now))
            .limit(MAX_WAITING)
            .fetchAsync()
            .await()
            .map { WorkTarget.File(it.value1()!!) }
        return (ofRuns + later).distinct().take(MAX_WAITING)
    }

    private fun isTriedLater(now: Instant): Condition =
        MEDIA_LINK_PROBLEM.CODE
            .eq(ProblemCode.WAITING_FOR_DETAILS.name)
            .and(MEDIA_LINK_PROBLEM.RETRY_AT.le((now + MAX_LATER).toEpochMilliseconds()))
            // Its run continues with the file otherwise.
            .and(
                DSL.notExists(
                    DSL
                        .selectOne()
                        .from(JOB)
                        .where(
                            JOB.ROOT_JOB_ID.eq(MEDIA_LINK_PROBLEM.RUN_ID),
                            JOB.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name),
                        ),
                ),
            ).and(isPresent())

    /** How many titles [anystream.metadata.core.RefreshScheduler] refreshes in the next minutes. */
    suspend fun countDueTitles(now: Instant): Int {
        val isDue = METADATA.NEXT_REFRESH_AT.le(now.toEpochMilliseconds())
        val isNew = METADATA.NEXT_REFRESH_AT.isNull
        var condition = isDue.and(METADATA.MEDIA_KIND.notIn(MediaKind.MUSIC, MediaKind.AUDIOBOOK, MediaKind.BOOK))
        if (settings.get(ServerSettings.LookUpBooks)) {
            condition = condition.or(isDue.or(isNew).and(METADATA.MEDIA_KIND.`in`(MediaKind.AUDIOBOOK, MediaKind.BOOK)))
        }
        if (settings.get(ServerSettings.LookUpMusic)) {
            condition = condition.or(isDue.or(isNew).and(METADATA.MEDIA_TYPE.`in`(MediaType.MUSIC_ALBUM, MediaType.MUSIC_ARTIST)))
        }
        return db.fetchCountAsync(METADATA, METADATA.ROOT_ID.isNull, condition)
    }

    /** Whether files of the library [libraryId] were found for the first time [since] then. */
    suspend fun hasNewFiles(
        libraryId: LibraryId,
        since: Instant,
    ): Boolean =
        db
            .selectOne()
            .from(MEDIA_LINK)
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(DIRECTORY.LIBRARY_ID.eq(libraryId), MEDIA_LINK.CREATED_AT.ge(since), isPresent())
            .limit(1)
            .awaitFirstOrNull() != null

    suspend fun findAttention(): Attention {
        val codes = ProblemCode.entries.filter { it.needsAttention }.map { it.name }
        return db
            .select(DSL.countDistinct(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID), DSL.max(MEDIA_LINK_PROBLEM.FIRST_AT))
            .from(MEDIA_LINK_PROBLEM)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID))
            .where(MEDIA_LINK_PROBLEM.CODE.`in`(codes), isPresent())
            .awaitFirstOrNull()
            ?.let { (count, newestAt) -> Attention(count ?: 0, newestAt?.toInstant()) }
            ?: Attention()
    }

    private companion object {
        /** SQLite limits the number of values in a statement. */
        const val MAX_VALUES = 500
        const val MAX_JOBS = 1000
        const val MAX_WAITING = 50
    }
}
