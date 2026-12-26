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
package anystream.library.problems

import anystream.db.tables.references.DIRECTORY
import anystream.db.util.isWithinPath
import anystream.di.ServerScope
import anystream.library.jobs.CommandTarget
import anystream.library.jobs.ExistingWork
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.ProblemCode
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.RemoteIdExtras
import anystream.models.Stage
import anystream.models.UserId
import anystream.models.api.ProblemGroupResult
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jooq.DSLContext

/** Changes all files of a folder or section at once, with a single run in the activity. */
@SingleIn(ServerScope::class)
@Inject
class ProblemGroupActions(
    private val db: DSLContext,
    private val queries: ProblemGroupQueries,
    private val jobDao: JobDao,
) {
    // The jobs of a run are added in steps, which another request could start or replace before they are complete.
    private val lock = Mutex()

    /** Uncertain matches are left out, as they are already complete. */
    suspend fun retry(
        folder: ProblemFolder,
        section: String?,
        userId: UserId?,
    ): ProblemGroupResult =
        lock.withLock {
            val now = System.currentTimeMillis()
            retry(folder, queries.findFiles(folder, section, now), userId, now)
        }

    /** Tries all files with this [problem] again, with a run for each library folder. Other problems of them are left alone. */
    suspend fun retryAll(
        problem: ProblemCode,
        libraryId: LibraryId?,
        rootId: DirectoryId?,
        userId: UserId?,
    ): ProblemGroupResult =
        lock.withLock {
            val now = System.currentTimeMillis()
            val results = queries.findRoots(libraryId, rootId).map { root ->
                retry(root, queries.findFiles(root, section = null, now, problem), userId, now)
            }
            ProblemGroupResult(files = results.sumOf { it.files }, skipped = results.sumOf { it.skipped })
        }

    private suspend fun retry(
        folder: ProblemFolder,
        files: List<ProblemFile>,
        userId: UserId?,
        now: Long,
    ): ProblemGroupResult {
        val open = files
            .filter { it.isUnfinished }
            .associateWith { file ->
                file.problems
                    .filter { it.code != ProblemCode.UNCERTAIN_MATCH }
                    .map { it.stage }
                    .toSet()
            }
        if (open.isEmpty()) return ProblemGroupResult(files = 0)
        // The files of these are complete, only the information or images of their title are missing.
        val (ofTitles, ofFiles) = open.entries.partition { (file, stages) -> file.titleId != null && TITLE_STAGES.containsAll(stages) }
        val titleRows = ofTitles.groupBy({ it.key.titleId!! }, { it.value }).map { (titleId, stages) ->
            val refetchImages = stages.any { Stage.FETCH_IMAGE in it }
            folder.newJob(
                stage = Stage.REFRESH_METADATA,
                kind = TargetKind.METADATA,
                targetId = titleId.value,
                path = "/metadata/${titleId.value}",
                payload = JobPayload.RefreshMetadata(RefreshDepth.SELF_ONLY, refetchImages).encode(),
                userId = userId,
                now = now,
            )
        }
        val payloads = jobDao.findRetryPayloads(ofFiles.map { it.key.id })
        val fileRows = fileRows(folder, ofFiles.map { it.key }, userId, now) { payloads[it] }
        val skipped = jobDao.enqueueRun(fileRows + titleRows, ExistingWork.START, now)
        val skippedFiles = ofFiles.count { it.key.id.value in skipped } + ofTitles.count { it.key.titleId!!.value in skipped }
        return ProblemGroupResult(files = open.size - skippedFiles, skipped = skippedFiles)
    }

    /**
     * Matches the files with [remoteId]. The numbers of their episodes still come from their names, and also those of
     * their seasons unless [remoteId] is a season.
     *
     * @return Null when [remoteId] is a season but the files belong to several, as their episodes would get mixed up.
     */
    suspend fun match(
        folder: ProblemFolder,
        section: String?,
        remoteId: RemoteId,
        includesAllFiles: Boolean,
        userId: UserId?,
    ): ProblemGroupResult? =
        lock.withLock {
            val now = System.currentTimeMillis()
            val files = queries.findFiles(folder, section, now).filter { includesAllFiles || it.problems.isNotEmpty() }
            val isSeason = (remoteId.extras as? RemoteIdExtras.TvShowExtras)?.seasonNumber != null
            if (isSeason && files.isNotEmpty() && !queries.isOneSeason(folder, files)) return@withLock null
            val payload = JobPayload.ManualMatch(remoteId).encode()
            val rows = fileRows(folder, files, userId, now) { payload }
            val skipped = jobDao.enqueueRun(rows, ExistingWork.REPLACE, now).size
            ProblemGroupResult(files = files.size - skipped, skipped = skipped)
        }

    suspend fun keepMatches(
        folder: ProblemFolder,
        section: String?,
        userId: UserId?,
    ): ProblemGroupResult {
        val now = System.currentTimeMillis()
        val files = queries.findFiles(folder, section, now).filter { file ->
            file.problems.any { it.code == ProblemCode.UNCERTAIN_MATCH }
        }
        return ProblemGroupResult(files = jobDao.acceptMatches(files.map { it.id }, userId, now))
    }

    private suspend fun fileRows(
        folder: ProblemFolder,
        files: List<ProblemFile>,
        userId: UserId?,
        now: Long,
        payloadOf: (MediaLinkId) -> String?,
    ): List<NewJobRow> {
        if (files.isEmpty()) return emptyList()
        val basePath = jobDao.lookupTargetPath(CommandTarget.Directory(folder.directory.id)) ?: return emptyList()
        val parents = db
            .select(DIRECTORY.ID, DIRECTORY.PARENT_ID)
            .from(DIRECTORY)
            .where(DIRECTORY.FILE_PATH.isWithinPath(folder.directory.filePath))
            .fetchAsync()
            .await()
            .associate { (id, parentId) -> id!! to parentId }
        val paths = mutableMapOf(folder.directory.id to basePath)

        fun pathOf(id: DirectoryId): String = paths[id] ?: "${parents[id]?.let(::pathOf) ?: basePath}/${id.value}".also { paths[id] = it }
        return files.map { file ->
            folder.newJob(
                stage = Stage.IDENTIFY,
                kind = TargetKind.MEDIA_LINK,
                targetId = file.id.value,
                path = "${pathOf(file.directoryId)}/${file.id.value}",
                payload = payloadOf(file.id),
                userId = userId,
                now = now,
            )
        }
    }

    /** All jobs belong to the folder of the group, which is what the run is called after. */
    private fun ProblemFolder.newJob(
        stage: Stage,
        kind: TargetKind,
        targetId: String,
        path: String,
        payload: String?,
        userId: UserId?,
        now: Long,
    ) = NewJobRow(
        stage = stage,
        targetKind = kind,
        targetId = targetId,
        targetPath = path,
        libraryId = library.id,
        directoryId = directory.id,
        trigger = JobTrigger.MANUAL,
        payload = payload,
        nextAttemptAt = now,
        requestedBy = userId,
    )

    private companion object {
        val TITLE_STAGES = setOf(Stage.REFRESH_METADATA, Stage.FETCH_IMAGE)
    }
}
