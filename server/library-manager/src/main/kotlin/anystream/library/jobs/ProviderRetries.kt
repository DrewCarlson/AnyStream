/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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

import anystream.db.LibraryDao
import anystream.db.isPresent
import anystream.db.tables.references.JOB
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.models.Directory
import anystream.models.MediaLink
import anystream.models.ProblemCode
import anystream.models.RefreshDepth
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.UserId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** Attempts of one job while a provider doesn't answer. Its run would stay active for hours with more of them. */
internal const val QUICK_ATTEMPTS = 3

/** How long a job stays in its run while the provider is still loading its title. */
internal val QUICK_WAIT = 10.minutes.inWholeMilliseconds

/** After this time a title that is still loading or a provider that can't be reached is a problem that the user should know of. */
internal val MAX_WAIT = 12.hours.inWholeMilliseconds

/** Both have the same retries, so that waiting for one after the other isn't endless. */
internal val WAITING_CODES = listOf(ProblemCode.PROVIDER_UNAVAILABLE, ProblemCode.WAITING_FOR_DETAILS)

/** When the next attempt follows after the quick ones failed, null when that was tried for a week. */
internal fun JobProblem.laterRetry(
    since: Long,
    now: Long,
): Long? {
    val waited = (now - since).milliseconds
    if (code == ProblemCode.WAITING_FOR_DETAILS) {
        val next = now + (waited / 2).coerceIn(15.minutes, 2.hours).inWholeMilliseconds
        return maxOf(next, retryAt ?: next)
    }
    val pause = when {
        waited < 15.minutes -> 15.minutes
        waited < 1.hours -> 1.hours
        waited < 6.hours -> 6.hours
        waited < 8.days -> 1.days
        else -> return null
    }
    return now + pause.inWholeMilliseconds
}

/** Whether the job ended because the provider was still loading its title. */
internal val JobRow.wasWaiting: Boolean
    get() = state == JobState.FAILED && lastError?.startsWith(WAITING_ERROR) == true

/** How the errors of these jobs start. They didn't fail, so they don't count for the result of their run. */
internal val WAITING_ERROR = ProblemCode.WAITING_FOR_DETAILS.name

internal fun JobProblem.isRetriedLater(job: JobRow): Boolean =
    code in WAITING_CODES &&
        (job.stage == Stage.REFRESH_METADATA || (job.stage == Stage.IDENTIFY && job.targetKind == TargetKind.MEDIA_LINK))

/** What the job has to do when it is started again. */
internal fun JobRow.retryPayload(): String? {
    // Loading the show again is what failed.
    val identify = payload.decodeJobPayload<JobPayload.Identify>()?.takeIf { it.isReloaded } ?: return payload
    return identify.copy(isReloaded = false).encode()
}

/**
 * Starts work again that ended because a provider couldn't be reached or wasn't ready. The times and payloads are kept with
 * the problems of the files, so that they survive a restart and no job stays active until then.
 */
internal class ProviderRetries(
    private val db: DSLContext,
    private val jobDao: JobDao,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val libraryDao = LibraryDao(db)

    suspend fun run() {
        while (true) {
            try {
                tick()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                logger.error("Couldn't start the next attempts to reach the metadata providers", e)
            }
            delay(1.minutes)
        }
    }

    suspend fun tick(now: Long = System.currentTimeMillis()) {
        val rows = findFiles(now) + findTitles(now)
        if (rows.isEmpty()) return
        val active = db
            .select(JOB.TARGET_ID)
            .from(JOB)
            .where(JOB.TARGET_ID.`in`(rows.map { it.targetId }))
            .and(JOB.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name))
            .fetchAsync()
            .await()
            .map { it.value1() }
            .toSet()
        rows
            .filter { it.targetId !in active }
            .groupBy { it.directoryId }
            .values
            .forEach { jobDao.enqueueRun(it, ExistingWork.START, now) }
    }

    private suspend fun findFiles(now: Long): List<NewJobRow> {
        val roots = libraryDao.fetchLibraryRootDirectories()
        return db
            .select(
                MEDIA_LINK.ID,
                MEDIA_LINK.DIRECTORY_ID,
                MEDIA_LINK.FILE_PATH,
                MEDIA_LINK.METADATA_ID,
                MEDIA_LINK.RENAMED_AT,
                MEDIA_LINK_PROBLEM.PAYLOAD,
            ).from(MEDIA_LINK_PROBLEM)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID))
            .where(isDue(Stage.IDENTIFY, now))
            .orderBy(MEDIA_LINK_PROBLEM.RETRY_AT)
            .limit(MAX_FILES)
            .fetchAsync()
            .await()
            .mapNotNull { (id, directoryId, filePath, metadataId, renamedAt, kept) ->
                val root = roots.containing(filePath) ?: return@mapNotNull null
                // Without one, a file with a title has a problem of an older version of the server.
                val payload = kept?.takeUnless { metadataId == null && it.replacesTitle() }
                    ?: JobPayload.Recheck.takeIf { metadataId != null && renamedAt == null }?.encode()
                root.newJob(
                    stage = Stage.IDENTIFY,
                    kind = TargetKind.MEDIA_LINK,
                    targetId = id!!.value,
                    path = "/${directoryId!!.value}/${id.value}",
                    payload = payload,
                    now = now,
                )
            }
    }

    private suspend fun findTitles(now: Long): List<NewJobRow> {
        val roots = libraryDao.fetchLibraryRootDirectories()
        return db
            .select(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID, MEDIA_LINK.FILE_PATH, MEDIA_LINK_PROBLEM.PAYLOAD)
            .from(MEDIA_LINK_PROBLEM)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID))
            .where(isDue(Stage.REFRESH_METADATA, now))
            .orderBy(MEDIA_LINK_PROBLEM.RETRY_AT)
            .limit(MAX_FILES)
            .fetchAsync()
            .await()
            .mapNotNull { (rootId, metadataId, filePath, kept) ->
                val titleId = rootId ?: metadataId ?: return@mapNotNull null
                roots.containing(filePath)?.newJob(
                    stage = Stage.REFRESH_METADATA,
                    kind = TargetKind.METADATA,
                    targetId = titleId.value,
                    path = "/metadata/${titleId.value}",
                    payload = kept ?: JobPayload.RefreshMetadata(RefreshDepth.SELF_ONLY).encode(),
                    now = now,
                )
            }.distinctBy { it.targetId }
            .take(MAX_TITLES)
    }

    private fun isDue(
        stage: Stage,
        now: Long,
    ): Condition =
        MEDIA_LINK_PROBLEM.CODE
            .`in`(WAITING_CODES.map { it.name })
            .and(MEDIA_LINK_PROBLEM.STAGE.eq(stage.name))
            .and(MEDIA_LINK_PROBLEM.RETRY_AT.le(now))
            .and(isPresent())

    private companion object {
        /** The rest follows in the next minutes. */
        const val MAX_FILES = 1000
        const val MAX_TITLES = 20
    }
}

internal fun List<Directory>.containing(filePath: String?): Directory? {
    val path = Path.of(filePath ?: return null)
    return firstOrNull { path.startsWith(Path.of(it.filePath)) }
}

/** A job of a run that belongs to this library folder. */
internal fun Directory.newJob(
    stage: Stage,
    kind: TargetKind,
    targetId: String,
    path: String,
    payload: String?,
    now: Long,
    cause: RunCause = RunCause.SCHEDULE,
    priority: Int = DEFAULT_JOB_PRIORITY,
) = NewJobRow(
    stage = stage,
    targetKind = kind,
    targetId = targetId,
    targetPath = path,
    libraryId = libraryId,
    directoryId = id,
    payload = payload,
    nextAttemptAt = now,
    priority = priority,
    cause = cause,
)

/**
 * Identifies the [files] again with their payloads because the user [userId] wants it, with a run for each library folder.
 *
 * @return the files that are being processed at the moment, which were left out.
 */
internal suspend fun JobDao.identifyAgain(
    files: Map<MediaLink, String?>,
    roots: List<Directory>,
    userId: UserId?,
): Set<String> {
    val now = System.currentTimeMillis()
    val rows = files.mapNotNull { (link, payload) ->
        roots
            .containing(link.filePath)
            ?.newJob(
                stage = Stage.IDENTIFY,
                kind = TargetKind.MEDIA_LINK,
                targetId = link.id.value,
                path = "/${link.directoryId.value}/${link.id.value}",
                payload = payload,
                now = now,
                cause = RunCause.USER,
            )?.copy(trigger = JobTrigger.MANUAL, requestedBy = userId)
    }
    return rows.groupBy { it.directoryId }.values.flatMapTo(mutableSetOf()) { enqueueRun(it, ExistingWork.REPLACE, now) }
}
