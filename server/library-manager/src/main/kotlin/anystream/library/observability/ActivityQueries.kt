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
package anystream.library.observability

import anystream.commands.JobId
import anystream.db.LibraryDao
import anystream.di.ServerScope
import anystream.library.jobs.FolderActivitySnapshot
import anystream.library.jobs.ItemDetailRow
import anystream.library.jobs.ItemSummaryRow
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobRow
import anystream.library.jobs.JobState
import anystream.library.jobs.OperationDetailRow
import anystream.library.jobs.OperationKind
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.ScanState
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.Stage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

@SingleIn(ServerScope::class)
@Inject
class ActivityQueries(
    private val jobDao: JobDao,
    private val jobQueue: JobQueue,
    private val libraryDao: LibraryDao,
) {
    suspend fun cancelOperation(rootJobId: JobId): Int {
        return jobDao.cancelRun(rootJobId, System.currentTimeMillis())
    }

    /** Unified operation list — every kind (SCAN / REFRESH_METADATA / …). */
    suspend fun listOperations(
        libraryId: LibraryId? = null,
        directoryId: DirectoryId? = null,
        kind: OperationKind? = null,
        status: ScanState? = null,
        limit: Int = 50,
        beforeJobId: JobId? = null,
    ): List<OperationSummaryRow> = jobDao.listOperations(libraryId, directoryId, kind, status, limit, beforeJobId)

    suspend fun activeOperations(): List<OperationSummaryRow> = jobDao.activeOperations()

    suspend fun operationDetail(rootJobId: JobId): OperationDetailRow? =
        jobDao.operationSummary(rootJobId)?.let {
            OperationDetailRow(it, emptyList(), emptyList())
        }

    suspend fun operationTasksPage(
        rootJobId: JobId,
        limit: Int,
        beforeJobId: JobId?,
    ): List<JobRow> = jobDao.scanTasksPage(rootJobId, limit, beforeJobId)

    suspend fun taskLabels(rows: List<JobRow>): Map<JobId, String> = jobDao.targetLabels(rows)

    /**
     * The folder list rendered as the front-door of the Activity surface:
     * one entry per library, each with its root directories' rollups and
     * the most-recent active operation if any.
     */
    suspend fun folderList(): List<LibraryFoldersRow> {
        val libraries = libraryDao.fetchLibraries()
        val skippedFiles = libraryDao.findSkippedFiles()
        return libraries.map { library ->
            val roots = libraryDao.fetchLibraryRootDirectories(library.id)
            val folders = roots.map { directory ->
                val rollup = jobDao.folderActivity(library.id, directory.id)
                FolderRow(
                    directoryId = directory.id,
                    libraryId = library.id,
                    path = directory.filePath,
                    rollup = rollup,
                    activeOperation = rollup?.activeOperation,
                    skippedTypes = skippedFiles[directory.id].orEmpty(),
                )
            }
            LibraryFoldersRow(library = library, folders = folders)
        }
    }

    /**
     * Items list with optional library / lifecycle-state filters.
     */
    suspend fun listItems(
        libraryId: LibraryId? = null,
        state: LifecycleState? = null,
        limit: Int = 100,
        beforeUpdatedAt: Long? = null,
        beforeMediaLinkId: MediaLinkId? = null,
        verbState: anystream.models.api.ItemVerbState? = null,
        directoryId: anystream.models.DirectoryId? = null,
        problem: anystream.models.ProblemCode? = null,
    ): List<ItemSummaryRow> = jobDao.listItems(libraryId, state, limit, beforeUpdatedAt, beforeMediaLinkId, verbState, directoryId, problem)

    suspend fun itemDetail(mediaLinkId: MediaLinkId): ItemDetailRow? = jobDao.itemDetail(mediaLinkId)

    suspend fun problemCounts(
        libraryId: LibraryId?,
        directoryId: DirectoryId?,
    ): Map<anystream.models.ProblemCode, Int> = jobDao.problemCounts(libraryId, directoryId)

    suspend fun findProblem(id: Long): anystream.library.jobs.ItemProblemRow? = jobDao.findProblem(id)

    suspend fun dismissProblem(
        id: Long,
        userId: anystream.models.UserId?,
    ): Boolean = jobDao.dismissProblem(id, userId, System.currentTimeMillis())
}

/** One folder card row, before view conversion. */
data class FolderRow(
    val directoryId: DirectoryId,
    val libraryId: LibraryId,
    val path: String,
    val rollup: FolderActivitySnapshot?,
    val activeOperation: OperationSummaryRow?,
    val skippedTypes: Map<String, Int> = emptyMap(),
)

/** Library + its root folders + per-folder rollups. */
data class LibraryFoldersRow(
    val library: Library,
    val folders: List<FolderRow>,
)
