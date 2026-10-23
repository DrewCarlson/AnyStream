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
package anystream.routes

import anystream.commands.JobId
import anystream.db.LibraryDao
import anystream.di.ServerScope
import anystream.library.jobs.ItemDetailRow
import anystream.library.jobs.ItemSummaryRow
import anystream.library.jobs.ItemTimelineEntryRow
import anystream.library.jobs.JobRow
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.OperationDetailRow
import anystream.library.jobs.OperationKind
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.ScanDetailRow
import anystream.library.jobs.ScanState
import anystream.library.jobs.ScanSummaryRow
import anystream.library.jobs.StageProgress
import anystream.library.observability.ActivityQueries
import anystream.library.observability.FolderRow
import anystream.library.observability.LibraryFoldersRow
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.api.ActiveScansView
import anystream.models.api.FolderListView
import anystream.models.api.FolderView
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemListView
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemTimelineEntryView
import anystream.models.api.LibraryFoldersView
import anystream.models.api.OperationDetailView
import anystream.models.api.OperationKindView
import anystream.models.api.OperationListView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.OperationTasksPageView
import anystream.models.api.ScanDetailView
import anystream.models.api.ScanListView
import anystream.models.api.ScanStateView
import anystream.models.api.ScanSummaryView
import anystream.models.api.ScanTasksPageView
import anystream.models.api.StageProgressView
import anystream.models.api.TriggerView
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import org.drewcarlson.ktor.permissions.withPermission

/**
 * Read-only endpoints under `/api/activity/`, powering the Settings →
 * Activity screen.
 *
 * - `/folders`               library → folders tree with rollups + active op
 * - `/operations`            unified history (scans, refreshes, identifies)
 * - `/operations/{id}`       one operation with its descendant tasks
 * - `/operations/{id}/tasks` paginated descendant tasks
 * - `/operations/{id}/cancel`cancel any in-flight operation
 * - `/items`                 media-link triage queue with lifecycle state
 * - `/items/{id}`            one item plus its derived timeline
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ActivityRoutes(
    private val activityQueries: ActivityQueries,
    private val libraryDao: LibraryDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/activity") {
            authenticate {
                withPermission(Permission.ConfigureSystem) {
                    get("/sidebar") { sidebar() }
                    route("/scans") {
                        get { listScans() }
                        get("/{rootJobId}") { scanDetail() }
                        get("/{rootJobId}/tasks") { scanTasks() }
                        post("/{rootJobId}/cancel") { cancelScan() }
                    }
                    get("/folders") { listFolders() }
                    route("/operations") {
                        get { listOperations() }
                        get("/{rootJobId}") { operationDetail() }
                        get("/{rootJobId}/tasks") { operationTasks() }
                        post("/{rootJobId}/cancel") { cancelOperation() }
                    }
                    route("/items") {
                        get { listItems() }
                        get("/{mediaLinkId}") { itemDetail() }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.listFolders() {
        val rows = activityQueries.folderList()
        call.respond(FolderListView(libraries = rows.map(LibraryFoldersRow::toView)))
    }

    private suspend fun RoutingContext.listOperations() {
        val state = call.parameters["state"]
            ?.let { runCatching { ScanState.valueOf(it) }.getOrNull() }
        val libraryId = call.parameters["libraryId"]?.takeIf { it.isNotBlank() }?.let(::LibraryId)
        val directoryId = call.parameters["directoryId"]?.takeIf { it.isNotBlank() }?.let(::DirectoryId)
        val kind = call.parameters["kind"]?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { OperationKind.valueOf(raw) }.getOrNull()
        }
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 200) ?: 50
        val before = call.parameters["before"]?.toLongOrNull()?.let(::JobId)
        val rows = activityQueries.listOperations(libraryId, directoryId, kind, state, limit, before)
        call.respond(OperationListView(operations = rows.map(OperationSummaryRow::toView)))
    }

    private suspend fun RoutingContext.operationDetail() {
        val rootJobId = parseJobIdParam("rootJobId") ?: return
        val detail = activityQueries.operationDetail(rootJobId) ?: return call.respond(NotFound)
        call.respond(detail.toView())
    }

    private suspend fun RoutingContext.operationTasks() {
        val rootJobId = parseJobIdParam("rootJobId") ?: return
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 50
        val before = call.parameters["before"]?.toLongOrNull()?.let(::JobId)
        val rows = activityQueries.operationTasksPage(rootJobId, limit, before)
        val next = if (rows.size < limit) null else rows.last().id.value
        call.respond(OperationTasksPageView(tasks = rows.map(JobRow::toView), nextBefore = next))
    }

    private suspend fun RoutingContext.cancelOperation() {
        val rootJobId = parseJobIdParam("rootJobId") ?: return
        val cancelled = activityQueries.cancelOperation(rootJobId)
        call.respond(CancelOperationResponse(cancelledJobs = cancelled))
    }

    private suspend fun RoutingContext.listItems() {
        val libraryId = call.parameters["libraryId"]?.takeIf { it.isNotBlank() }?.let(::LibraryId)
        val state = call.parameters["state"]
            ?.let { runCatching { LifecycleState.valueOf(it) }.getOrNull() }
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 100
        val before = call.parameters["before"]?.toLongOrNull()
        val rows = activityQueries.listItems(libraryId, state, limit, before)
        val libraryNames = libraryDao.fetchLibraries().associate { it.id to it.name }
        call.respond(ItemListView(rows.map { it.toView(libraryNames) }))
    }

    private suspend fun RoutingContext.itemDetail() {
        val raw = call.parameters["mediaLinkId"]?.takeIf(String::isNotBlank)
            ?: return call.respond(UnprocessableEntity)
        val detail = activityQueries.itemDetail(MediaLinkId(raw)) ?: return call.respond(NotFound)
        val libraryNames = libraryDao.fetchLibraries().associate { it.id to it.name }
        call.respond(detail.toView(libraryNames))
    }

    private suspend fun RoutingContext.listScans() {
        val state = call.parameters["state"]
            ?.let { runCatching { ScanState.valueOf(it) }.getOrNull() }
        val libraryId = call.parameters["libraryId"]?.takeIf { it.isNotBlank() }?.let(::LibraryId)
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 200) ?: 50
        val before = call.parameters["before"]?.toLongOrNull()?.let(::JobId)
        val rows = activityQueries.listScans(state, libraryId, limit, before)
        call.respond(ScanListView(rows.map(ScanSummaryRow::toView)))
    }

    private suspend fun RoutingContext.scanDetail() {
        val rootJobId = parseJobIdParam("rootJobId") ?: return
        val detail = activityQueries.scanDetail(rootJobId) ?: return call.respond(NotFound)
        call.respond(detail.toView())
    }

    private suspend fun RoutingContext.scanTasks() {
        val rootJobId = parseJobIdParam("rootJobId") ?: return
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 50
        val before = call.parameters["before"]?.toLongOrNull()?.let(::JobId)
        val rows = activityQueries.scanTasksPage(rootJobId, limit, before)
        val next = if (rows.size < limit) null else rows.last().id.value
        call.respond(ScanTasksPageView(tasks = rows.map(JobRow::toView), nextBefore = next))
    }

    private suspend fun RoutingContext.cancelScan() {
        val rootJobId = parseJobIdParam("rootJobId") ?: return
        val cancelled = activityQueries.cancelScan(rootJobId)
        call.respond(CancelScanResponse(cancelledJobs = cancelled))
    }

    private suspend fun RoutingContext.sidebar() {
        val rows = activityQueries.activeScansPerLibrary()
        call.respond(ActiveScansView(rows.map(ScanSummaryRow::toView)))
    }

    private suspend fun RoutingContext.parseJobIdParam(name: String): JobId? {
        val raw = call.parameters[name]?.toLongOrNull()
        if (raw == null) {
            call.respond(UnprocessableEntity)
            return null
        }
        return JobId(raw)
    }
}

internal fun StageProgress.toView(): StageProgressView = StageProgressView(total = total, done = done, running = running)

internal fun OperationSummaryRow.toView(): OperationSummaryView =
    OperationSummaryView(
        rootJobId = rootJobId.value,
        kind = kind.toView(),
        trigger = trigger.toView(),
        libraryId = libraryId,
        libraryName = libraryName,
        directoryId = directoryId,
        targetPath = targetPath,
        state = state.toOperationView(),
        startedAt = startedAt,
        completedAt = completedAt,
        totalDescendants = totalDescendants,
        pendingCount = pendingCount,
        runningCount = runningCount,
        doneCount = doneCount,
        failedCount = failedCount,
        cancelledCount = cancelledCount,
        perStageProgress = perStageProgress.mapValues { it.value.toView() },
        dominantStage = dominantStage,
        itemsAdded = itemsAdded,
        itemsFailed = itemsFailed,
        itemsSkipped = itemsSkipped,
        lastError = lastError,
    )

internal fun OperationDetailRow.toView(): OperationDetailView =
    OperationDetailView(
        summary = summary.toView(),
        itemIds = itemIds,
        totalTaskCount = tasks.size,
    )

internal fun OperationKind.toView(): OperationKindView = when (this) {
    OperationKind.SCAN -> OperationKindView.SCAN
    OperationKind.REFRESH_METADATA -> OperationKindView.REFRESH_METADATA
    OperationKind.REFETCH_IMAGES -> OperationKindView.REFETCH_IMAGES
    OperationKind.IDENTIFY -> OperationKindView.IDENTIFY
    OperationKind.OTHER -> OperationKindView.OTHER
}

internal fun JobTrigger.toView(): TriggerView = when (this) {
    JobTrigger.MANUAL -> TriggerView.MANUAL
    JobTrigger.AUTO -> TriggerView.AUTO
}

internal fun FolderRow.toView(): FolderView =
    FolderView(
        directoryId = directoryId,
        libraryId = libraryId,
        path = path,
        itemsCount = rollup?.itemsCount ?: 0,
        unmatchedCount = rollup?.unmatchedCount ?: 0,
        brokenCount = rollup?.brokenCount ?: 0,
        lastScanCompletedAt = rollup?.lastScanCompletedAt,
        activeOperation = activeOperation?.toView(),
    )

internal fun LibraryFoldersRow.toView(): LibraryFoldersView =
    LibraryFoldersView(
        libraryId = library.id,
        libraryName = library.name,
        mediaKind = library.mediaKind,
        folders = folders.map(FolderRow::toView),
    )

internal fun ItemSummaryRow.toView(libraryNames: Map<LibraryId, String>): ItemSummaryView =
    ItemSummaryView(
        mediaLinkId = mediaLinkId,
        libraryId = libraryId,
        libraryName = libraryId?.let(libraryNames::get),
        filePath = filePath,
        lifecycleState = lifecycleState,
        lifecycleError = lifecycleError,
        lifecycleUpdatedAt = lifecycleUpdatedAt,
        metadataId = metadataId,
        metadataTitle = metadataTitle,
        verbState = lifecycleState.toVerbState(metadataId),
    )

/**
 * Map an internal [LifecycleState] to the user-facing triage category.
 * Centralised here so every surface (item list, folder drill-in, item
 * detail) agrees on which bucket an item lands in.
 */
internal fun anystream.models.LifecycleState.toVerbState(metadataId: anystream.models.MetadataId?): anystream.models.api.ItemVerbState =
    when (this) {
        anystream.models.LifecycleState.FAILED -> anystream.models.api.ItemVerbState.BROKEN
        anystream.models.LifecycleState.READY -> anystream.models.api.ItemVerbState.HEALTHY
        anystream.models.LifecycleState.SCANNED -> if (metadataId == null) {
            anystream.models.api.ItemVerbState.UNMATCHED
        } else {
            anystream.models.api.ItemVerbState.IN_FLIGHT
        }

        anystream.models.LifecycleState.NEW,
        anystream.models.LifecycleState.MATCHED,
        anystream.models.LifecycleState.ANALYZED,
        anystream.models.LifecycleState.ENRICHED,
        anystream.models.LifecycleState.SKIPPED,
        anystream.models.LifecycleState.STALE,
        -> anystream.models.api.ItemVerbState.IN_FLIGHT
    }

internal fun ItemDetailRow.toView(libraryNames: Map<LibraryId, String>): ItemDetailView =
    ItemDetailView(
        summary = summary.toView(libraryNames),
        timeline = timeline.map(ItemTimelineEntryRow::toView),
    )

internal fun ItemTimelineEntryRow.toView(): ItemTimelineEntryView =
    ItemTimelineEntryView(
        at = at,
        stage = stage,
        event = event,
        detail = detail,
        jobId = jobId.value,
    )

@Serializable
private data class CancelOperationResponse(
    val cancelledJobs: Int,
)

internal fun ScanState.toOperationView(): OperationStateView =
    when (this) {
        ScanState.Running -> OperationStateView.Running
        ScanState.Completed -> OperationStateView.Completed
        ScanState.Failed -> OperationStateView.Failed
        ScanState.Cancelled -> OperationStateView.Cancelled
        ScanState.Partial -> OperationStateView.Partial
    }

internal fun ScanSummaryRow.toView(): ScanSummaryView =
    ScanSummaryView(
        rootJobId = rootJobId.value,
        libraryId = libraryId,
        libraryName = libraryName,
        targetPath = targetPath,
        state = state.toView(),
        startedAt = startedAt,
        completedAt = completedAt,
        totalDescendants = totalDescendants,
        pendingCount = pendingCount,
        runningCount = runningCount,
        doneCount = doneCount,
        failedCount = failedCount,
        cancelledCount = cancelledCount,
        perStageActiveCounts = perStageActiveCounts,
        perStageProgress = perStageProgress.mapValues { it.value.toView() },
        discoveryComplete = discoveryComplete,
        dominantStage = dominantStage,
        itemsAdded = itemsAdded,
        itemsFailed = itemsFailed,
        itemsSkipped = itemsSkipped,
    )

internal fun ScanDetailRow.toView(): ScanDetailView =
    ScanDetailView(
        summary = summary.toView(),
        itemIds = itemIds,
        totalTaskCount = tasks.size,
    )

@Serializable
private data class CancelScanResponse(
    val cancelledJobs: Int,
)

internal fun ScanState.toView(): ScanStateView =
    when (this) {
        ScanState.Running -> ScanStateView.Running
        ScanState.Completed -> ScanStateView.Completed
        ScanState.Failed -> ScanStateView.Failed
        ScanState.Cancelled -> ScanStateView.Cancelled
        ScanState.Partial -> ScanStateView.Partial
    }
