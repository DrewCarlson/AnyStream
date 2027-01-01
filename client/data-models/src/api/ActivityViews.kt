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
import anystream.models.DirectoryId
import anystream.models.ItemChangeKind
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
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

    /** The metadata provider is still loading the title, which is tried again automatically. */
    WAITING,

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
    get() = fileNameOf(filePath)

/** Like [anystream.models.isDisc]. */
val ItemSummaryView.isDisc: Boolean get() = isDiscPath(filePath)

fun isDiscPath(filePath: String): Boolean = filePath.lastSegment().uppercase() in DISC_FOLDERS

/** See [ItemSummaryView.fileName]. */
fun fileNameOf(filePath: String): String {
    val name = filePath.lastSegment()
    return if (isDiscPath(filePath)) filePath.dropLast(name.length + 1).lastSegment().ifEmpty { name } else name
}

@Serializable
data class ItemDetailView(
    val summary: ItemSummaryView,
    val lastChange: ItemChangeView? = null,
    val match: MatchedEpisodes? = null,
    val mediaKind: MediaKind? = null,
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

/**
 * The files with a problem in one folder of a library, usually those of a show. Files next to these folders are on
 * their own.
 *
 * @property directoryId Null for a file without a folder.
 * @property mediaLinkId The file when it is the only one with a problem.
 * @property problems The number of files with each problem. A file can have several.
 * @property processing How many of the [files] are being processed right now.
 * @property seasons The affected ones, going by the names of their folders.
 * @property title What the files were matched with, null when that is unknown or not the same for all.
 * @property retryAt When the server tries again on its own.
 */
@Serializable
data class ProblemGroupView(
    val name: String,
    val libraryId: LibraryId,
    val libraryName: String,
    val mediaKind: MediaKind,
    val files: Int,
    val problems: Map<ProblemCode, Int>,
    val directoryId: DirectoryId? = null,
    val mediaLinkId: MediaLinkId? = null,
    val processing: Int = 0,
    val seasons: List<Int> = emptyList(),
    val title: ProblemGroupTitle? = null,
    val retryAt: Long? = null,
)

@Serializable
data class ProblemGroupTitle(
    val metadataId: MetadataId,
    val title: String,
    val year: Int? = null,
    val remoteId: String? = null,
)

/**
 * @property total The number of all groups.
 * @property files The number of files in all groups.
 */
@Serializable
data class ProblemGroupListView(
    val groups: List<ProblemGroupView>,
    val total: Int = 0,
    val files: Int = 0,
    val nextOffset: Int? = null,
)

/** @property filesTotal All files in the folder, also those without a problem. */
@Serializable
data class ProblemGroupDetailView(
    val group: ProblemGroupView,
    val path: String,
    val filesTotal: Int,
    val sections: List<ProblemSectionView> = emptyList(),
)

/**
 * The files of a season or another folder in a group.
 *
 * @property files Those with a problem.
 * @property unfinished Those that can be tried again, which files with an uncertain match only don't need.
 * @property isOneSeason Whether all files belong to the same season, going by the names of the files and their folders.
 */
@Serializable
data class ProblemSectionView(
    val key: String,
    val name: String,
    val files: Int,
    val unfinished: Int,
    val filesTotal: Int,
    val problems: Map<ProblemCode, Int>,
    val processing: Int = 0,
    val isOneSeason: Boolean = false,
)

/** @property episode What the file was matched with, if that is an episode. */
@Serializable
data class ProblemFileView(
    val mediaLinkId: MediaLinkId,
    val fileName: String,
    val problems: List<ProblemCode>,
    val title: String? = null,
    val message: String? = null,
    val isProcessing: Boolean = false,
    val episode: ProblemFileEpisode? = null,
    val isDisc: Boolean = false,
)

@Serializable
data class ProblemFileEpisode(
    val seasonNumber: Int,
    val number: Int,
    val title: String?,
)

/** @property section The [ProblemSectionView.key], or null for all files of the group. */
@Serializable
data class ProblemGroupBody(
    val section: String? = null,
)

/** All files with this [problem], or only those in a library or library folder. */
@Serializable
data class ProblemRetryBody(
    val problem: ProblemCode,
    val libraryId: LibraryId? = null,
    val directoryId: DirectoryId? = null,
)

/**
 * @property remoteId Of a movie or show, or with a season that the files are in, like `wire:tv:1399-2`.
 * @property includesAllFiles Whether files without a problem get this title too.
 */
@Serializable
data class ProblemGroupMatchBody(
    val remoteId: String,
    val section: String? = null,
    val includesAllFiles: Boolean = false,
)

/**
 * @property files How many files are changed or processed again.
 * @property skipped How many were left out, as they are being processed at the moment.
 */
@Serializable
data class ProblemGroupResult(
    val files: Int,
    val skipped: Int = 0,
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
    /** How many files of each type were left out because it isn't supported. */
    val skippedTypes: Map<String, Int> = emptyMap(),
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
data class ShowMatchesResponse(
    val matches: List<ItemMatchCandidate>,
    /** The [ItemMatchCandidate.remoteId] of the one that the show has now. */
    val currentId: String? = null,
)

/** @property remoteId The [ItemMatchCandidate.remoteId] of the show that all files belong to. */
@Serializable
data class ChooseShowMatchBody(
    val remoteId: String,
)

/** @property isMatching Whether files of the show still have to get their episodes. */
@Serializable
data class ShowMatchProgress(
    val isMatching: Boolean,
)

/** @property episodeIds The [EpisodeOption.remoteId] of all episodes in the file, which belong to the show [remoteId]. */
@Serializable
data class ItemMatchRequest(
    val remoteId: String,
    val episodeIds: List<String> = emptyList(),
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
