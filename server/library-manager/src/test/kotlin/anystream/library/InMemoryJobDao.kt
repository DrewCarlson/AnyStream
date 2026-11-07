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
package anystream.library

import anystream.commands.JobId
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.CommandTarget
import anystream.library.jobs.FolderActivitySnapshot
import anystream.library.jobs.ItemDetailRow
import anystream.library.jobs.ItemSummaryRow
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobLogEntry
import anystream.library.jobs.JobRow
import anystream.library.jobs.JobState
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.ScanDetailRow
import anystream.library.jobs.ScanState
import anystream.library.jobs.ScanSummaryRow
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.Stage
import java.util.concurrent.atomic.AtomicLong

/**
 * Test double for [JobDao]. Captures every enqueued row in [enqueued] for
 * later assertions and resolves `target_path` as a single-segment
 * `/{kind}/{id}` so the coordinator never rejects with `TargetNotFound`.
 */
class InMemoryJobDao : JobDao {
    private val nextId = AtomicLong(1)
    val enqueued: MutableList<Pair<JobId, NewJobRow>> = mutableListOf()
    var resolveTargetPath: ((CommandTarget) -> String?) =
        { target -> "/${target.kind.name.lowercase()}/${target.id}" }

    override suspend fun enqueue(row: NewJobRow): JobId {
        val id = JobId(nextId.getAndIncrement())
        enqueued += id to row
        return id
    }

    override suspend fun claim(
        stage: Stage,
        claimedBy: String,
        now: Long,
        scanInflightCap: Int,
    ): ClaimedJob? = null

    override suspend fun complete(
        jobId: JobId,
        now: Long,
        result: anystream.library.jobs.JobResult,
    ) = Unit

    override suspend fun fail(
        jobId: JobId,
        error: String,
        now: Long,
        retryAt: Long?,
        terminal: Boolean,
        problem: anystream.library.jobs.JobProblem?,
    ) = Unit

    override suspend fun cancel(
        jobId: JobId,
        now: Long,
    ) = Unit

    override suspend fun shouldCancel(jobId: JobId): Boolean = false

    override suspend fun markShouldCancel(
        jobId: JobId,
        now: Long,
    ) = Unit

    override suspend fun heartbeat(
        jobId: JobId,
        now: Long,
    ) = Unit

    override suspend fun recoverStaleClaims(now: Long): Int = 0

    override suspend fun listByTarget(
        targetKind: String,
        targetId: String,
    ): List<JobRow> = emptyList()

    override suspend fun listByPathPrefix(
        pathPrefix: String,
        stage: Stage?,
        states: Set<JobState>?,
    ): List<JobRow> = emptyList()

    override suspend fun get(jobId: JobId): JobRow? = null

    override suspend fun recentJobs(limit: Int): List<JobRow> = emptyList()

    override suspend fun countByStateAndStage(): Map<Pair<JobState, Stage>, Int> = emptyMap()

    override suspend fun runningJobs(): List<JobRow> = emptyList()

    override suspend fun jobLog(jobId: JobId): List<JobLogEntry> = emptyList()

    override suspend fun lifecycleStateCounts(): Map<LifecycleState, Int> = emptyMap()

    override suspend fun lookupTargetPath(target: CommandTarget): String? = resolveTargetPath(target)

    override suspend fun listScans(
        state: ScanState?,
        libraryId: LibraryId?,
        limit: Int,
        beforeRootJobId: JobId?,
    ): List<ScanSummaryRow> = emptyList()

    override suspend fun scanDetail(rootJobId: JobId): ScanDetailRow? = null

    override suspend fun scanSummary(rootJobId: JobId): ScanSummaryRow? = null

    override suspend fun findItemSummary(mediaLinkId: MediaLinkId): ItemSummaryRow? = null

    override suspend fun scanTasksPage(
        rootJobId: JobId,
        limit: Int,
        beforeJobId: JobId?,
    ): List<JobRow> = emptyList()

    override suspend fun activeScansPerLibrary(): List<ScanSummaryRow> = emptyList()

    override suspend fun listItems(
        libraryId: LibraryId?,
        state: LifecycleState?,
        limit: Int,
        beforeUpdatedAt: Long?,
        beforeMediaLinkId: MediaLinkId?,
        verbState: anystream.models.api.ItemVerbState?,
        directoryId: anystream.models.DirectoryId?,
        problem: anystream.models.ProblemCode?,
    ): List<ItemSummaryRow> = emptyList()

    override suspend fun itemDetail(mediaLinkId: MediaLinkId): ItemDetailRow? = null

    override suspend fun folderActivity(
        libraryId: LibraryId,
        directoryId: DirectoryId,
    ): FolderActivitySnapshot? = null

    override suspend fun activeFolderActivity(): List<FolderActivitySnapshot> = emptyList()

    override suspend fun listOperations(
        libraryId: LibraryId?,
        directoryId: DirectoryId?,
        kind: anystream.library.jobs.OperationKind?,
        status: anystream.library.jobs.ScanState?,
        limit: Int,
        beforeJobId: anystream.commands.JobId?,
    ): List<anystream.library.jobs.OperationSummaryRow> = emptyList()

    override suspend fun activeOperations(): List<anystream.library.jobs.OperationSummaryRow> = emptyList()

    override suspend fun operationDetail(rootJobId: anystream.commands.JobId): anystream.library.jobs.OperationDetailRow? = null

    override suspend fun operationSummary(rootJobId: anystream.commands.JobId): anystream.library.jobs.OperationSummaryRow? = null
}
