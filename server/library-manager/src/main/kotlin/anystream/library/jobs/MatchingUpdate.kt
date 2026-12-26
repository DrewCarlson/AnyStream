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
import anystream.db.MATCHING_VERSION_SETTING
import anystream.db.SettingsDao
import anystream.db.isPresent
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.Stage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.jooq.impl.DSL.or
import org.slf4j.LoggerFactory

/** Has to be increased when files that couldn't be matched before, or only with an uncertain title, can be matched now. */
internal const val MATCHING_VERSION = 2

/** Looks at files with open problems again after an update of the server that changes how they are matched. */
internal class MatchingUpdate(
    private val db: DSLContext,
    private val jobDao: JobDao,
    private val version: Int = MATCHING_VERSION,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val libraryDao = LibraryDao(db)
    private val settings = SettingsDao(db)

    suspend fun run() {
        try {
            recheckOnce()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.error("Couldn't look at the files with problems again", e)
        }
    }

    /** Only does something for the first time with a [version]. */
    suspend fun recheckOnce(now: Long = System.currentTimeMillis()) {
        if (settings.getInt(MATCHING_VERSION_SETTING, default = 0) >= version) return
        val rows = findFiles(now)
        rows.groupBy { it.directoryId }.values.forEach { jobDao.enqueueRun(it, ExistingWork.START, now) }
        settings.saveMatchingVersion(version)
        if (rows.isNotEmpty()) logger.info("Looking at {} files with problems again", rows.size)
    }

    private suspend fun findFiles(now: Long): List<NewJobRow> {
        val roots = libraryDao.fetchLibraryRootDirectories()
        return db
            .selectDistinct(MEDIA_LINK.ID, MEDIA_LINK.DIRECTORY_ID, MEDIA_LINK.FILE_PATH, MEDIA_LINK.METADATA_ID, MEDIA_LINK.RENAMED_AT)
            .from(MEDIA_LINK_PROBLEM)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID))
            .where(
                MEDIA_LINK_PROBLEM.STAGE.eq(Stage.IDENTIFY.name),
                // It has its own retries.
                MEDIA_LINK_PROBLEM.CODE.ne(ProblemCode.PROVIDER_UNAVAILABLE.name),
                or(MEDIA_LINK.METADATA_ID.isNull, MEDIA_LINK.CHOSEN_AT.isNull),
                isPresent(),
            ).orderBy(MEDIA_LINK.FILE_PATH)
            .fetchAsync()
            .await()
            .mapNotNull { (id, directoryId, filePath, metadataId, renamedAt) ->
                roots.containing(filePath)?.newJob(
                    stage = Stage.IDENTIFY,
                    kind = TargetKind.MEDIA_LINK,
                    targetId = id!!.value,
                    path = "/${directoryId!!.value}/${id.value}",
                    payload = JobPayload.Recheck.takeIf { metadataId != null && renamedAt == null }?.encode(),
                    now = now,
                    cause = RunCause.STARTUP,
                    priority = LOOKUP_JOB_PRIORITY,
                )
            }
    }
}
