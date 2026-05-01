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
import anystream.di.ServerScope
import anystream.library.jobs.ItemDetailRow
import anystream.library.jobs.ItemSummaryRow
import anystream.library.jobs.ItemTimelineEntryRow
import anystream.library.jobs.JobRow
import anystream.library.jobs.ScanDetailRow
import anystream.library.jobs.ScanState
import anystream.library.jobs.ScanSummaryRow
import anystream.library.jobs.StageProgress
import anystream.library.observability.ActivityQueries
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.api.ActiveScansView
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemListView
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemTimelineEntryView
import anystream.models.api.ScanDetailView
import anystream.models.api.ScanListView
import anystream.models.api.ScanStateView
import anystream.models.api.ScanSummaryView
import anystream.models.api.ScanTasksPageView
import anystream.models.api.StageProgressView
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
 * Activity screen and the sidebar's "current activity" line.
 *
 * - `/scans`        list of root DISCOVER jobs with descendant rollups
 * - `/scans/{id}`   one Scan with its descendant tasks and touched items
 * - `/items`        list of media links with current lifecycle state
 * - `/items/{id}`   one item plus its derived timeline
 * - `/sidebar`      most-recent active scan per library (sidebar hydration)
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ActivityRoutes(
    private val activityQueries: ActivityQueries,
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
                    route("/items") {
                        get { listItems() }
                        get("/{mediaLinkId}") { itemDetail() }
                    }
                }
            }
        }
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

    private suspend fun RoutingContext.listItems() {
        val libraryId = call.parameters["libraryId"]?.takeIf { it.isNotBlank() }?.let(::LibraryId)
        val state = call.parameters["state"]
            ?.let { runCatching { LifecycleState.valueOf(it) }.getOrNull() }
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 100
        val before = call.parameters["before"]?.toLongOrNull()
        val rows = activityQueries.listItems(libraryId, state, limit, before)
        call.respond(ItemListView(rows.map(ItemSummaryRow::toView)))
    }

    private suspend fun RoutingContext.itemDetail() {
        val raw = call.parameters["mediaLinkId"]?.takeIf(String::isNotBlank)
            ?: return call.respond(UnprocessableEntity)
        val detail = activityQueries.itemDetail(MediaLinkId(raw)) ?: return call.respond(NotFound)
        call.respond(detail.toView())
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

internal fun StageProgress.toView(): StageProgressView = StageProgressView(total = total, done = done, running = running)

internal fun ScanDetailRow.toView(): ScanDetailView =
    ScanDetailView(
        summary = summary.toView(),
        itemIds = itemIds,
        totalTaskCount = tasks.size,
    )

internal fun ItemSummaryRow.toView(): ItemSummaryView =
    ItemSummaryView(
        mediaLinkId = mediaLinkId,
        libraryId = libraryId,
        filePath = filePath,
        lifecycleState = lifecycleState,
        lifecycleError = lifecycleError,
        lifecycleUpdatedAt = lifecycleUpdatedAt,
        metadataId = metadataId,
        metadataTitle = metadataTitle,
    )

internal fun ItemDetailRow.toView(): ItemDetailView =
    ItemDetailView(
        summary = summary.toView(),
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
