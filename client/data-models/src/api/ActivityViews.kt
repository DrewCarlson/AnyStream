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

import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Stage
import kotlinx.serialization.Serializable

/**
 * Wire mirror of the server's `ScanState`. A Scan is one user-initiated
 * import (DISCOVER root + every descendant). See the design brief in
 * `docs/development/library-and-metadata-architecture-plan.md`.
 */
@Serializable
enum class ScanStateView {
    Running,
    Completed,
    Failed,
    Cancelled,
    Partial,
}

/**
 * Per-Scan summary for the Activity → Scans tab. Counts cover every
 * descendant job under the root, including the root itself.
 */
@Serializable
data class ScanSummaryView(
    val rootJobId: Long,
    val libraryId: LibraryId?,
    val libraryName: String?,
    val targetPath: String,
    val state: ScanStateView,
    val startedAt: Long,
    val completedAt: Long?,
    val totalDescendants: Int,
    val pendingCount: Int,
    val runningCount: Int,
    val doneCount: Int,
    val failedCount: Int,
    val cancelledCount: Int,
    val perStageActiveCounts: Map<Stage, Int>,
    val perStageProgress: Map<Stage, StageProgressView>,
    val discoveryComplete: Boolean,
    val dominantStage: Stage?,
    val itemsAdded: Int,
    val itemsFailed: Int,
    val itemsSkipped: Int,
)

/**
 * Per-stage progress carried in [ScanSummaryView]. Drives the "Identify
 * 12 / 87" rows in the scan drilldown without the client needing every
 * descendant task client-side.
 */
@Serializable
data class StageProgressView(
    val total: Int,
    val done: Int,
    val running: Int,
)

/**
 * Drill-in detail for one scan. The descendant task list is fetched
 * separately via [ScanTasksPageView] so a scan with thousands of jobs
 * doesn't pay the round-trip cost up front.
 */
@Serializable
data class ScanDetailView(
    val summary: ScanSummaryView,
    val itemIds: List<MediaLinkId>,
    val totalTaskCount: Int,
)

/**
 * One page of a scan's descendant tasks, newest-first. [nextBefore] is
 * the cursor to pass as `before` for the next page; null means the
 * current page is the last.
 */
@Serializable
data class ScanTasksPageView(
    val tasks: List<JobView>,
    val nextBefore: Long?,
)

/**
 * Sidebar payload. One entry per library that currently has a non-terminal
 * Scan; only the most recent active scan is returned per library. Empty
 * list = sidebar hidden.
 */
@Serializable
data class ActiveScansView(
    val scans: List<ScanSummaryView>,
)

/**
 * Per-Item summary for the Activity → Items tab.
 */
@Serializable
data class ItemSummaryView(
    val mediaLinkId: MediaLinkId,
    val libraryId: LibraryId?,
    val filePath: String,
    val lifecycleState: LifecycleState,
    val lifecycleError: String?,
    val lifecycleUpdatedAt: Long,
    val metadataId: MetadataId?,
    val metadataTitle: String?,
)

/**
 * Drill-in detail for one item: current lifecycle plus a derived timeline.
 *
 * The timeline is derived from `job_log` rows of jobs whose target was this
 * media link, ordered ascending. We do not persist a separate
 * `lifecycle_event` table.
 */
@Serializable
data class ItemDetailView(
    val summary: ItemSummaryView,
    val timeline: List<ItemTimelineEntryView>,
)

@Serializable
data class ItemTimelineEntryView(
    val at: Long,
    val stage: Stage,
    val event: String,
    val detail: String?,
    val jobId: Long,
)

@Serializable
data class ScanListView(
    val scans: List<ScanSummaryView>,
)

@Serializable
data class ItemListView(
    val items: List<ItemSummaryView>,
)
