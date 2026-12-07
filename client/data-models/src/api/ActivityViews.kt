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
package anystream.models.api

import anystream.models.DISC_FOLDERS
import anystream.models.ItemChangeKind
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.UserId
import anystream.models.lastSegment
import kotlinx.serialization.Serializable

/**
 * Unified state for any top-level Operation (scan, refresh-metadata,
 * refetch-images, identify, …). Mirrors the server's `ScanState`.
 */
@Serializable
enum class OperationStateView {
    Running,
    Completed,
    Failed,
    Cancelled,
    Partial,
}

/**
 * Per-stage progress carried in [OperationSummaryView]. Drives the
 * "Identify 12 / 87" rows in the operation drilldown without the client
 * needing every descendant task client-side.
 */
@Serializable
data class StageProgressView(
    val total: Int,
    val done: Int,
    val running: Int,
)

/**
 * One page of an operation's descendant tasks, newest-first. [nextBefore]
 * is the cursor to pass as `before` for the next page; null means the
 * current page is the last.
 */
@Serializable
data class OperationTasksPageView(
    val tasks: List<JobView>,
    val nextBefore: Long?,
)

/**
 * Verb-based item category for the triage queue. Maps the internal
 * lifecycle state onto the action an admin would take.
 */
@Serializable
enum class ItemVerbState {
    ATTENTION,

    /** Failed terminally — needs retry / rematch. */
    BROKEN,

    /** Scanned but no candidate matched — needs manual match. */
    UNMATCHED,

    /** Currently moving through the pipeline (matched / analyzed / enriched). */
    IN_FLIGHT,

    /** Finished cleanly, READY. */
    HEALTHY,
}

/**
 * Per-Item summary for the Activity → Items tab. [verbState] is computed
 * server-side from [lifecycleState] (and friends) so every client surface
 * agrees on the triage category without re-deriving it.
 */
@Serializable
data class ItemSummaryView(
    val mediaLinkId: MediaLinkId,
    val libraryId: LibraryId?,
    val libraryName: String?,
    val filePath: String,
    val lifecycleState: LifecycleState,
    val lifecycleUpdatedAt: Long,
    val metadataId: MetadataId?,
    val metadataTitle: String?,
    val verbState: ItemVerbState,
    val problems: List<ItemProblemView> = emptyList(),
)

/** Discs are named after the folder around them, like [anystream.models.filename]. */
val ItemSummaryView.fileName: String
    get() {
        val name = filePath.lastSegment()
        return if (name.uppercase() in DISC_FOLDERS) filePath.dropLast(name.length + 1).lastSegment().ifEmpty { name } else name
    }

@Serializable
data class ItemDetailView(
    val summary: ItemSummaryView,
    val lastChange: ItemChangeView? = null,
)

/** An open problem on a file; [target] separates problems of one stage, such as each image type. */
@Serializable
data class ItemProblemView(
    val id: Long,
    val mediaLinkId: MediaLinkId,
    val stage: Stage,
    val target: String,
    val code: ProblemCode,
    val message: String?,
    val retryAt: Long?,
    val firstAt: Long,
    val lastAt: Long,
    val cause: RunCause,
    val runId: Long?,
)

/** The change that put a file in its current state. */
@Serializable
data class ItemChangeView(
    val kind: ItemChangeKind,
    val at: Long,
    val cause: RunCause,
    val userId: UserId?,
    val userName: String?,
    val runId: Long?,
    val title: String?,
)

@Serializable
data class ProblemCountsView(
    val counts: Map<ProblemCode, Int>,
)

@Serializable
data class ItemListView(
    val items: List<ItemSummaryView>,
    val nextBefore: Long? = null,
    val nextBeforeId: MediaLinkId? = null,
)

// ── Operation views ───────────────────────────────────────────────────────

/**
 * One-row summary of any top-level operation — scans, manual metadata
 * refreshes, image refetches, rematches. Used by Latest runs and folder status.
 */
@Serializable
data class OperationSummaryView(
    val rootJobId: Long,
    val kind: OperationKindView,
    val trigger: TriggerView,
    val libraryId: anystream.models.LibraryId,
    val libraryName: String?,
    val directoryId: anystream.models.DirectoryId?,
    val targetPath: String,
    val state: OperationStateView,
    val startedAt: Long,
    val completedAt: Long?,
    val totalDescendants: Int,
    val pendingCount: Int,
    val runningCount: Int,
    val doneCount: Int,
    val failedCount: Int,
    val cancelledCount: Int,
    val perStageProgress: Map<Stage, StageProgressView>,
    val dominantStage: Stage?,
    val itemsAdded: Int,
    val itemsFailed: Int,
    val itemsSkipped: Int,
    val lastError: String?,
    val filesTotal: Int = 0,
    val filesProcessed: Int = 0,
    val itemsUpdated: Int = 0,
    val itemsRemoved: Int = 0,
    val discoveryComplete: Boolean = false,
    val backgroundTasks: Int = 0,
    val diagnosticsAvailable: Boolean = true,
    val cause: RunCause = if (trigger == TriggerView.MANUAL) RunCause.USER else RunCause.SYSTEM,
    val requestedBy: UserId? = null,
    val lastProblemCode: ProblemCode? = null,
)

@Serializable
data class OperationListView(
    val operations: List<OperationSummaryView>,
    val nextBefore: Long? = null,
)

@Serializable
data class OperationDetailView(
    val summary: OperationSummaryView,
)

// ── Folder views ───────────────────────────────────────────────────────────

/**
 * One folder card payload — path on disk, static media-link rollup
 * counts, and the active operation if any.
 */
@Serializable
data class FolderView(
    val directoryId: anystream.models.DirectoryId,
    val libraryId: anystream.models.LibraryId,
    val path: String,
    val itemsCount: Int,
    val unmatchedCount: Int,
    val brokenCount: Int,
    val lastScanCompletedAt: Long?,
    val activeOperation: OperationSummaryView? = null,
    val readyCount: Int = 0,
    val latestScan: OperationSummaryView? = null,
    val operationErrors: List<OperationSummaryView> = emptyList(),
    val problemCounts: Map<ProblemCode, Int> = emptyMap(),
)

@Serializable
data class LibraryFoldersView(
    val libraryId: anystream.models.LibraryId,
    val libraryName: String,
    val mediaKind: anystream.models.MediaKind,
    val folders: List<FolderView>,
)

@Serializable
data class FolderListView(
    val libraries: List<LibraryFoldersView>,
)

@Serializable
data class ItemMatchCandidate(
    val remoteId: String,
    val title: String,
    val year: Int? = null,
    val overview: String? = null,
    val posterUrl: String? = null,
    val mediaKind: anystream.models.MediaKind = anystream.models.MediaKind.MOVIE,
)

@Serializable
data class ItemMatchRequest(
    val remoteId: String,
)

@Serializable
data class ActiveActivityView(
    val operations: List<OperationSummaryView> = emptyList(),
    val previews: List<PreviewActivityView> = emptyList(),
)

@Serializable
data class PreviewActivityView(
    val mediaLinkId: MediaLinkId,
    val libraryId: LibraryId,
    val libraryName: String,
    val fileName: String,
    val startedAt: Long,
)
