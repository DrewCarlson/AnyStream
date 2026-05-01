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
package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.commands.JobId
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.LifecycleState
import anystream.models.Stage
import anystream.models.api.ActivityEventView
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemSummaryView
import anystream.models.api.JobLogEntryView
import anystream.models.api.JobView
import anystream.models.api.ScanDetailView
import anystream.models.api.ScanStateView
import anystream.models.api.ScanSummaryView
import app.softwork.routingcompose.RouteBuilder
import app.softwork.routingcompose.Router
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.DisplayStyle
import org.jetbrains.compose.web.css.borderRadius
import org.jetbrains.compose.web.css.display
import org.jetbrains.compose.web.css.flexShrink
import org.jetbrains.compose.web.css.fontSize
import org.jetbrains.compose.web.css.fontWeight
import org.jetbrains.compose.web.css.gap
import org.jetbrains.compose.web.css.gridTemplateColumns
import org.jetbrains.compose.web.css.height
import org.jetbrains.compose.web.css.letterSpacing
import org.jetbrains.compose.web.css.margin
import org.jetbrains.compose.web.css.marginBottom
import org.jetbrains.compose.web.css.marginTop
import org.jetbrains.compose.web.css.opacity
import org.jetbrains.compose.web.css.padding
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

private val STAGES_DISPLAY = listOf(
    "Discover" to Stage.DISCOVER,
    "Identify" to Stage.IDENTIFY,
    "Analyze" to Stage.ANALYZE,
    "Enrich" to Stage.ENRICH,
    "Refresh Metadata" to Stage.REFRESH_METADATA,
    "Download Images" to Stage.FETCH_IMAGE,
)

/**
 * Routed entry-point for the `/settings/activity` subtree. URLs:
 * - `/settings/activity` defaults to the scans tab
 * - `/settings/activity/scans` / `/settings/activity/scans/{rootJobId}`
 * - `/settings/activity/items` / `/settings/activity/items/{mediaLinkId}`
 * - `/settings/activity/tasks` / `/settings/activity/tasks/{jobId}`
 *
 * Drilldowns are real URLs so the browser back button, deep links, and
 * refresh-restores all behave correctly.
 */
@Composable
fun RouteBuilder.ActivityRoutes() {
    // Single shared state for the entire Activity surface: hydrated once
    // via HTTP, kept live by the activity websocket (server-pushed,
    // server-debounced). Tabs and drilldowns read from this map; no per-
    // screen polling.
    val state = rememberActivityState(LocalAnyStreamClient.current)
    route("scans") {
        string { rootJobId ->
            val parsed = rootJobId.toLongOrNull()
            if (parsed != null) ScanDrillIn(parsed, state) else ActivityHome("scans", state)
        }
        noMatch { ActivityHome("scans", state) }
    }
    route("items") {
        string { mediaLinkId -> ItemDrillIn(mediaLinkId, state) }
        noMatch { ActivityHome("items", state) }
    }
    route("tasks") {
        string { jobId ->
            val parsed = jobId.toLongOrNull()
            if (parsed != null) TaskDrillIn(parsed, state) else ActivityHome("tasks", state)
        }
        noMatch { ActivityHome("tasks", state) }
    }
    noMatch { ActivityHome("scans", state) }
}

@Composable
private fun ActivityHome(
    activeTab: String,
    state: ActivityState,
) {
    val router = Router.current
    val scans = state.scans
    val items = state.items
    val tasks = state.tasks

    H2({
        style {
            margin(0.px)
            marginBottom(6.px)
            fontSize(24.px)
            letterSpacing((-0.4).px)
        }
    }) { Text("Activity") }
    P({
        style {
            opacity(0.55)
            fontSize(13.px)
            margin(0.px)
            marginBottom(22.px)
        }
    }) {
        Text(
            "Discover, Identify, Analyze, Enrich, plus background Refresh Metadata and Download Images — all the work AnyStream does to bring your library online.",
        )
    }

    Div({ classes("as-activity-tabs") }) {
        ActivityTab("scans", "Scans", scans.size, activeTab) { router.navigate("/settings/activity/scans") }
        ActivityTab("items", "Items", items.size, activeTab) { router.navigate("/settings/activity/items") }
        ActivityTab("tasks", "Tasks", tasks.size, activeTab) { router.navigate("/settings/activity/tasks") }
    }

    when (activeTab) {
        "scans" -> ScansTab(scans = scans) { router.navigate("/settings/activity/scans/$it") }
        "items" -> ItemsTab(items = items) { router.navigate("/settings/activity/items/$it") }
        "tasks" -> TasksTab(tasks = tasks) { router.navigate("/settings/activity/tasks/$it") }
    }
}

@Composable
private fun ActivityTab(
    key: String,
    label: String,
    count: Int,
    current: String,
    onClick: () -> Unit,
) {
    Button({
        classes("as-activity-tab")
        if (current == key) classes("active")
        onClick { onClick() }
    }) {
        Text(label)
        Span({ classes("as-activity-tab-count") }) { Text(count.toString()) }
    }
}

// ── Status / lifecycle pills ─────────────────────────────────────

@Composable
fun ScanStatusPill(
    state: ScanStateView,
    sizeMd: Boolean = false,
) {
    val (label, tone) = when (state) {
        ScanStateView.Running -> "Running" to "running"
        ScanStateView.Completed -> "Completed" to "completed"
        ScanStateView.Failed -> "Failed" to "failed"
        ScanStateView.Cancelled -> "Cancelled" to "cancelled"
        ScanStateView.Partial -> "Partial" to "partial"
    }
    Span({
        classes("as-activity-pill", "tone-$tone")
        if (sizeMd) classes("size-md")
    }) { Text(label) }
}

@Composable
fun JobStatusPill(
    state: anystream.models.api.JobState,
    sizeMd: Boolean = false,
) {
    val (label, tone) = when (state) {
        anystream.models.api.JobState.PENDING -> "Pending" to "pending"
        anystream.models.api.JobState.RUNNING -> "Running" to "running"
        anystream.models.api.JobState.DONE -> "Completed" to "completed"
        anystream.models.api.JobState.FAILED -> "Failed" to "failed"
        anystream.models.api.JobState.CANCELLED -> "Cancelled" to "cancelled"
    }
    Span({
        classes("as-activity-pill", "tone-$tone")
        if (sizeMd) classes("size-md")
    }) { Text(label) }
}

@Composable
fun LifecyclePill(state: LifecycleState) {
    val (label, cls) = when (state) {
        LifecycleState.NEW, LifecycleState.SCANNED -> "Discovered" to "lc-default"
        LifecycleState.MATCHED -> "Identified" to "lc-identified"
        LifecycleState.ANALYZED -> "Analyzed" to "lc-analyzed"
        LifecycleState.ENRICHED -> "Enriched" to "lc-enriched"
        LifecycleState.READY -> "Ready" to "lc-ready"
        LifecycleState.FAILED -> "Failed" to "lc-failed"
        LifecycleState.SKIPPED -> "Skipped" to "lc-skipped"
        LifecycleState.STALE -> "Stale" to "lc-skipped"
    }
    Span({ classes("as-lifecycle-pill", cls) }) { Text(label) }
}

// ── Scans tab ────────────────────────────────────────────────────

@Composable
private fun ScansTab(
    scans: List<ScanSummaryView>,
    onOpen: (Long) -> Unit,
) {
    Div({
        style {
            display(DisplayStyle.Grid)
            gridTemplateColumns("minmax(180px, 1.2fr) 110px minmax(140px, 1fr) minmax(220px, 1.4fr) 100px")
            fontSize(10.px)
            fontWeight(700)
            letterSpacing(1.px)
            opacity(0.55)
            padding(0.px, 14.px, 10.px)
            property("text-transform", "uppercase")
        }
    }) {
        Div { Text("Library") }
        Div { Text("Status") }
        Div { Text("Started · duration") }
        Div { Text("Items") }
        Div {}
    }
    Div({ classes("as-activity-card") }) {
        if (scans.isEmpty()) {
            EmptyState("No scans yet. Add a library to begin importing media.")
        } else {
            scans.forEach { ScanRow(it, onOpen) }
        }
    }
}

@Composable
private fun ScanRow(
    scan: ScanSummaryView,
    onOpen: (Long) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val running = scan.state == ScanStateView.Running
    val total = scan.totalDescendants
    val done = scan.doneCount + scan.failedCount + scan.cancelledCount
    val pct = if (total > 0) (done.toDouble() / total.toDouble() * 100.0).coerceIn(0.0, 100.0) else 0.0
    Div({
        classes("as-activity-row")
        style {
            display(DisplayStyle.Grid)
            gridTemplateColumns("minmax(180px, 1.2fr) 110px minmax(140px, 1fr) minmax(220px, 1.4fr) 100px")
            padding(14.px)
            property("align-items", "center")
        }
        onClick { onOpen(scan.rootJobId) }
    }) {
        Div({ style { property("min-width", "0") } }) {
            Div({
                classes("d-flex", "align-items-center")
                style { gap(8.px) }
            }) {
                I({ classes("bi", "bi-folder") })
                Span({
                    style {
                        fontSize(13.px)
                        fontWeight(600)
                    }
                }) {
                    Text(scan.libraryName ?: scan.libraryId?.value ?: "—")
                }
            }
            Div({
                classes("text-truncate")
                style {
                    property("font-family", "var(--bs-font-monospace)")
                    fontSize(11.px)
                    opacity(0.55)
                    marginTop(3.px)
                }
            }) { Text(scan.targetPath) }
        }
        Div { ScanStatusPill(scan.state) }
        Div({
            style {
                fontSize(12.px)
                opacity(0.78)
            }
        }) {
            Div { Text(formatRelativeMs(scan.startedAt)) }
            Div({
                style {
                    opacity(0.65)
                    fontSize(11.px)
                    marginTop(2.px)
                }
            }) {
                if (running) {
                    Text("in progress")
                } else if (scan.completedAt != null) {
                    Text(formatDuration(scan.completedAt!! - scan.startedAt))
                } else {
                    Text("—")
                }
            }
        }
        Div({ style { fontSize(12.px) } }) {
            if (running && total > 0) {
                Div({
                    classes("d-flex", "justify-content-between")
                    style {
                        property("font-variant-numeric", "tabular-nums")
                        marginBottom(4.px)
                    }
                }) {
                    Span { Text("$done / $total") }
                    val dom = scan.dominantStage?.let { stageLabel(it) }
                        ?: if (!scan.discoveryComplete) "Discovering" else "Working"
                    Span({ style { property("color", "var(--bs-primary)") } }) { Text(dom) }
                }
                Div({ classes("as-activity-progress") }) { Div({ style { width(pct.percent) } }) }
            } else if (running && total == 0) {
                Span({ style { opacity(0.55) } }) { Text("discovering…") }
                Div({
                    classes("as-activity-progress-shimmer")
                    style { marginTop(4.px) }
                }) { Div { } }
            } else {
                Div({
                    classes("d-flex")
                    style {
                        gap(12.px)
                        opacity(0.78)
                    }
                }) {
                    Span {
                        Span({ style { property("color", "#7cf2a0") } }) { Text("+${scan.itemsAdded}") }
                        Text(" added")
                    }
                    if (scan.itemsFailed > 0) {
                        Span {
                            Span({ style { property("color", "#ff6168") } }) { Text(scan.itemsFailed.toString()) }
                            Text(" failed")
                        }
                    }
                    if (scan.itemsSkipped > 0) {
                        Span({ style { opacity(0.55) } }) { Text("${scan.itemsSkipped} skipped") }
                    }
                }
            }
        }
        Div({
            classes("d-flex", "justify-content-end")
            style { gap(6.px) }
        }) {
            if (running) {
                Button({
                    classes("as-iconbtn")
                    style {
                        width(30.px)
                        height(30.px)
                    }
                    attr("title", "Cancel scan")
                    onClick { ev ->
                        ev.stopPropagation()
                        scope.launch {
                            runCatching { client.activity.cancelScan(scan.rootJobId) }
                                .onSuccess { toaster.show("Scan cancelled", ToastLevel.Info) }
                                .onFailure { toaster.show("Cancel failed: ${it.message}", ToastLevel.Error) }
                        }
                    }
                }) { I({ classes("bi", "bi-x-lg") }) }
            }
        }
    }
}

// ── Items tab ────────────────────────────────────────────────────

@Composable
private fun ItemsTab(
    items: List<ItemSummaryView>,
    onOpen: (String) -> Unit,
) {
    var filter by remember { mutableStateOf<LifecycleState?>(null) }
    val visible = if (filter == null) items else items.filter { matchesFilter(it.lifecycleState, filter!!) }
    Div({
        classes("d-flex")
        style {
            gap(8.px)
            marginBottom(16.px)
            property("align-items", "center")
            property("flex-wrap", "wrap")
        }
    }) {
        FilterPill("All states", filter == null) { filter = null }
        listOf(
            "Discovered" to LifecycleState.SCANNED,
            "Identified" to LifecycleState.MATCHED,
            "Analyzed" to LifecycleState.ANALYZED,
            "Enriched" to LifecycleState.ENRICHED,
            "Failed" to LifecycleState.FAILED,
        ).forEach { (label, st) ->
            FilterPill(label, filter == st) { filter = st }
        }
        Div({ style { property("flex", "1") } })
        Span({
            style {
                fontSize(11.px)
                opacity(0.55)
            }
        }) { Text("${visible.size} items") }
    }
    ItemTable(items = visible, onOpen = onOpen)
}

/**
 * Items can land in NEW *or* SCANNED while in the "discovered" phase, so
 * the chip labelled Discovered should match either state.
 */
private fun matchesFilter(
    state: LifecycleState,
    filter: LifecycleState,
): Boolean =
    when (filter) {
        LifecycleState.SCANNED -> state == LifecycleState.NEW || state == LifecycleState.SCANNED
        else -> state == filter
    }

@Composable
private fun ItemTable(
    items: List<ItemSummaryView>,
    onOpen: ((String) -> Unit)? = null,
) {
    Div({ classes("as-activity-card") }) {
        if (items.isEmpty()) {
            EmptyState("No items match the current filters.")
            return@Div
        }
        items.forEach { ItemRow(it, onOpen) }
    }
}

@Composable
private fun ItemRow(
    item: ItemSummaryView,
    onOpen: ((String) -> Unit)?,
) {
    Div({
        if (onOpen != null) classes("as-activity-row")
        style {
            display(DisplayStyle.Grid)
            gridTemplateColumns("1fr 130px 100px 110px")
            gap(14.px)
            padding(12.px, 14.px)
            property("align-items", "center")
        }
        if (onOpen != null) onClick { onOpen(item.mediaLinkId.value) }
    }) {
        Div({ style { property("min-width", "0") } }) {
            Div({
                style {
                    fontSize(13.px)
                    fontWeight(600)
                    if (item.metadataTitle.isNullOrBlank()) {
                        opacity(0.55)
                        property("font-style", "italic")
                    }
                }
            }) { Text(item.metadataTitle ?: "Unknown title") }
            Div({
                classes("text-truncate")
                style {
                    property("font-family", "var(--bs-font-monospace)")
                    fontSize(11.px)
                    opacity(0.55)
                    marginTop(3.px)
                }
            }) { Text(item.filePath) }
            if (item.lifecycleError != null) {
                Div({
                    style {
                        fontSize(11.px)
                        property("color", "#ff6168")
                        marginTop(4.px)
                    }
                }) {
                    Text(item.lifecycleError!!)
                }
            }
        }
        Div { LifecyclePill(item.lifecycleState) }
        Div({
            style {
                fontSize(11.px)
                opacity(0.55)
            }
        }) {
            Text(item.libraryId?.value ?: "—")
        }
        Div({
            style {
                fontSize(11.px)
                opacity(0.55)
                property("text-align", "right")
            }
        }) {
            Text(formatRelativeMs(item.lifecycleUpdatedAt))
        }
    }
}

// ── Tasks tab ────────────────────────────────────────────────────

@Composable
private fun TasksTab(
    tasks: List<JobView>,
    onOpen: (Long) -> Unit,
) {
    var stage by remember { mutableStateOf<Stage?>(null) }
    var status by remember { mutableStateOf<anystream.models.api.JobState?>(null) }
    val filtered = tasks
        .filter { stage == null || it.stage == stage }
        .filter { status == null || it.state == status }
    Div({
        classes("d-flex")
        style {
            gap(14.px)
            marginBottom(16.px)
            property("align-items", "center")
            property("flex-wrap", "wrap")
        }
    }) {
        FilterSelect(
            label = "Stage",
            value = stage?.let { stageLabel(it) } ?: "All",
            options = listOf("All") + STAGES_DISPLAY.map { it.first },
        ) { picked ->
            stage = STAGES_DISPLAY.firstOrNull { it.first == picked }?.second
        }
        FilterSelect(
            label = "Status",
            value = status?.let { jobStatusLabel(it) } ?: "All",
            options = listOf("All", "Pending", "Running", "Completed", "Failed", "Cancelled"),
        ) { picked ->
            status = when (picked) {
                "Pending" -> anystream.models.api.JobState.PENDING
                "Running" -> anystream.models.api.JobState.RUNNING
                "Completed" -> anystream.models.api.JobState.DONE
                "Failed" -> anystream.models.api.JobState.FAILED
                "Cancelled" -> anystream.models.api.JobState.CANCELLED
                else -> null
            }
        }
        Div({ style { property("flex", "1") } })
        Span({
            style {
                fontSize(11.px)
                opacity(0.55)
            }
        }) { Text("${filtered.size} tasks") }
    }
    TaskTable(tasks = filtered, onOpen = onOpen)
}

@Composable
private fun TaskTable(
    tasks: List<JobView>,
    onOpen: ((Long) -> Unit)? = null,
) {
    Div({ classes("as-activity-card") }) {
        Div({
            classes("as-activity-thead")
            style {
                display(DisplayStyle.Grid)
                gridTemplateColumns("140px 110px 1fr 80px 110px")
                gap(14.px)
            }
        }) {
            Div { Text("Stage") }
            Div { Text("Status") }
            Div { Text("Target") }
            Div { Text("Attempts") }
            Div({ style { property("text-align", "right") } }) { Text("Actions") }
        }
        if (tasks.isEmpty()) {
            EmptyState("No tasks match the current filters.")
            return@Div
        }
        tasks.forEach { TaskRow(it, onOpen) }
    }
}

@Composable
private fun TaskRow(
    task: JobView,
    onOpen: ((Long) -> Unit)?,
) {
    Div({
        if (onOpen != null) classes("as-activity-row")
        style {
            display(DisplayStyle.Grid)
            gridTemplateColumns("140px 110px 1fr 80px 110px")
            gap(14.px)
            padding(12.px, 14.px)
            property("align-items", "center")
            fontSize(12.px)
        }
        if (onOpen != null) onClick { onOpen(task.id) }
    }) {
        Div({ style { fontWeight(600) } }) { Text(stageLabel(task.stage)) }
        Div { JobStatusPill(task.state) }
        Div({ style { property("min-width", "0") } }) {
            Div({
                classes("text-truncate")
                style {
                    property("font-family", "var(--bs-font-monospace)")
                    opacity(0.78)
                }
            }) { Text("${task.targetKind}: ${task.targetId}") }
            if (task.lastError != null) {
                Div({
                    classes("text-truncate")
                    style {
                        fontSize(11.px)
                        property("color", "#ff6168")
                        marginTop(3.px)
                    }
                }) { Text(task.lastError!!) }
            }
        }
        Div({
            style {
                property("font-variant-numeric", "tabular-nums")
                opacity(0.78)
            }
        }) {
            Text("${task.attemptCount} / ${task.maxAttempts}")
        }
        Div({
            classes("d-flex", "justify-content-end")
            style { gap(4.px) }
        }) {
            Button({
                classes("as-iconbtn")
                style {
                    width(28.px)
                    height(28.px)
                }
                onClick { ev ->
                    ev.stopPropagation()
                    onOpen?.invoke(task.id)
                }
            }) { I({ classes("bi", "bi-chevron-right") }) }
        }
    }
}

// ── Drilldowns ───────────────────────────────────────────────────

@Composable
private fun ScanDrillIn(
    rootJobId: Long,
    state: ActivityState,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val router = Router.current
    val scope = rememberCoroutineScope()
    // Detail fetch is now small: just summary + per-stage progress + item
    // count. Tasks come from the paged endpoint below; the stage table is
    // driven by `summary.perStageProgress` which the server keeps fresh on
    // each ScanProgressUpdate, so it stays accurate without loading every
    // descendant task.
    var hydrated by remember(rootJobId) { mutableStateOf(false) }
    var hydratedItemIds by remember(rootJobId) { mutableStateOf<List<anystream.models.MediaLinkId>>(emptyList()) }
    var totalTaskCount by remember(rootJobId) { mutableStateOf(0) }
    LaunchedEffect(rootJobId) {
        runCatching { client.activity.scanDetail(rootJobId) }.onSuccess { d ->
            state.upsertScans(listOf(d.summary))
            hydratedItemIds = d.itemIds
            totalTaskCount = d.totalTaskCount
            hydrated = true
        }
    }
    val summary = state.scansById[rootJobId]

    BackLink("Back to Scans") { router.navigate("/settings/activity/scans") }
    if (!hydrated || summary == null) {
        Div({ style { opacity(0.55) } }) { Text("Loading scan…") }
        return
    }
    Div({
        classes("d-flex", "align-items-center")
        style {
            gap(14.px)
            marginBottom(6.px)
        }
    }) {
        H2({
            style {
                margin(0.px)
                fontSize(22.px)
                letterSpacing((-0.3).px)
            }
        }) {
            Text("Scan · ${summary.libraryName ?: summary.libraryId?.value ?: "—"}")
        }
        ScanStatusPill(summary.state, sizeMd = true)
        Div({ style { property("flex", "1") } })
        if (summary.state == ScanStateView.Running) {
            Button({
                classes("btn", "btn-sm", "btn-outline-danger")
                onClick {
                    scope.launch {
                        runCatching { client.activity.cancelScan(rootJobId) }
                            .onSuccess { toaster.show("Scan cancelled", ToastLevel.Info) }
                            .onFailure { toaster.show("Cancel failed: ${it.message}", ToastLevel.Error) }
                    }
                }
            }) { Text("Cancel scan") }
        }
    }
    Div({
        style {
            property("font-family", "var(--bs-font-monospace)")
            fontSize(12.px)
            opacity(0.55)
            marginBottom(18.px)
        }
    }) { Text(summary.targetPath) }

    Div({
        style {
            display(DisplayStyle.Grid)
            gridTemplateColumns("repeat(4, 1fr)")
            gap(12.px)
            marginBottom(22.px)
        }
    }) {
        StatBlock(
            "Started",
            formatRelativeMs(summary.startedAt),
            sub = if (summary.completedAt != null) "Finished ${formatRelativeMs(summary.completedAt!!)}" else "in progress",
        )
        StatBlock("Duration", summary.completedAt?.let { formatDuration(it - summary.startedAt) } ?: "—")
        StatBlock("Items added", "+${summary.itemsAdded}", tone = "good")
        StatBlock(
            "Failed · skipped",
            "${summary.itemsFailed} · ${summary.itemsSkipped}",
            tone = if (summary.itemsFailed > 0) "warn" else "dim",
        )
    }

    H3({ classes("as-activity-section") }) { Text("Stages") }
    Div({
        classes("as-activity-card")
        style { marginBottom(26.px) }
    }) {
        STAGES_DISPLAY.forEach { (label, stage) ->
            val progress = summary.perStageProgress[stage]
            val total = progress?.total ?: 0
            val done = progress?.done ?: 0
            val running = (progress?.running ?: 0) > 0
            val pct = if (total > 0) (done.toDouble() / total * 100.0).coerceIn(0.0, 100.0) else 0.0
            val allDone = total > 0 && done >= total
            Div({
                style {
                    display(DisplayStyle.Grid)
                    gridTemplateColumns("160px 1fr 120px")
                    gap(14.px)
                    padding(12.px)
                    property("align-items", "center")
                    fontSize(13.px)
                    property("border-bottom", "1px solid var(--bs-border-color)")
                }
            }) {
                Div({
                    classes("d-flex", "align-items-center")
                    style { gap(10.px) }
                }) {
                    I({
                        classes(
                            "bi",
                            when {
                                allDone -> "bi-check-circle"
                                total > 0 -> "bi-arrow-repeat"
                                else -> "bi-clock"
                            },
                        )
                        if (running) classes("as-spin")
                        style {
                            property(
                                "color",
                                when {
                                    allDone -> "#7cf2a0"
                                    total > 0 -> "var(--bs-primary)"
                                    else -> "rgba(255,255,255,0.4)"
                                },
                            )
                        }
                    })
                    Text(label)
                }
                Div {
                    if (total > 0) {
                        Div({ classes("as-activity-progress") }) {
                            Div({
                                style { width(pct.percent) }
                                if (allDone) classes("tone-done")
                            })
                        }
                    } else {
                        Span({
                            style {
                                fontSize(11.px)
                                opacity(0.4)
                            }
                        }) { Text("not run") }
                    }
                }
                Div({
                    style {
                        property("text-align", "right")
                        property("font-variant-numeric", "tabular-nums")
                        opacity(0.78)
                        fontSize(12.px)
                    }
                }) {
                    Text(if (total > 0) "$done / $total" else "—")
                }
            }
        }
    }

    H3({ classes("as-activity-section") }) { Text("Tasks") }
    ScanTasksPaged(
        rootJobId = rootJobId,
        totalTaskCount = totalTaskCount,
        state = state,
    ) { router.navigate("/settings/activity/tasks/$it") }

    if (hydratedItemIds.isNotEmpty()) {
        H3({
            classes("as-activity-section")
            style { marginTop(26.px) }
        }) { Text("Items in this scan") }
        Div({
            classes("as-activity-card")
            style {
                padding(14.px)
                fontSize(12.px)
                opacity(0.65)
            }
        }) {
            Text(
                "${hydratedItemIds.size} items touched · open the Items tab and filter by library to inspect them individually.",
            )
        }
    }
}

private const val SCAN_TASK_PAGE_SIZE = 50

/**
 * Paged tasks table for the scan drilldown. Loads [SCAN_TASK_PAGE_SIZE]
 * rows at a time, newest-first. Live `TaskUpdated` events for tasks already
 * loaded refresh in place via the shared cache; new tasks for this scan
 * appear as the next user-triggered page (or after they roll into an
 * already-loaded range).
 */
@Composable
private fun ScanTasksPaged(
    rootJobId: Long,
    totalTaskCount: Int,
    state: ActivityState,
    onOpen: (Long) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    // The ordered list of task ids we've fetched into the visible table.
    // Rendering reads each row from the shared cache so WS updates apply
    // automatically; this list just controls ordering and page extent.
    val loadedIds = remember(rootJobId) { mutableStateListOf<Long>() }
    var nextBefore by remember(rootJobId) { mutableStateOf<Long?>(null) }
    var initialLoaded by remember(rootJobId) { mutableStateOf(false) }
    var loadingMore by remember(rootJobId) { mutableStateOf(false) }

    // Initial page on mount or when the route id changes.
    LaunchedEffect(rootJobId) {
        loadedIds.clear()
        runCatching { client.activity.scanTasks(rootJobId, limit = SCAN_TASK_PAGE_SIZE) }
            .onSuccess { page ->
                state.upsertTasks(page.tasks)
                loadedIds.addAll(page.tasks.map { it.id })
                nextBefore = page.nextBefore
                initialLoaded = true
            }
    }

    val tasks = loadedIds.mapNotNull { state.tasksById[it] }

    if (!initialLoaded) {
        Div({
            classes("as-activity-card")
            style {
                padding(40.px)
                property("text-align", "center")
                opacity(0.55)
                fontSize(13.px)
            }
        }) { Text("Loading tasks…") }
        return
    }

    TaskTable(tasks = tasks, onOpen = onOpen)

    val canLoadMore = nextBefore != null
    if (canLoadMore || tasks.size < totalTaskCount) {
        Div({
            classes("d-flex", "align-items-center", "justify-content-between")
            style {
                marginTop(12.px)
                fontSize(12.px)
                opacity(0.78)
            }
        }) {
            Span { Text("${tasks.size} of $totalTaskCount tasks") }
            Button({
                classes("btn", "btn-sm", "btn-outline-secondary")
                if (loadingMore || !canLoadMore) attr("disabled", "")
                onClick {
                    val cursor = nextBefore ?: return@onClick
                    loadingMore = true
                    scope.launch {
                        runCatching { client.activity.scanTasks(rootJobId, limit = SCAN_TASK_PAGE_SIZE, before = cursor) }
                            .onSuccess { page ->
                                state.upsertTasks(page.tasks)
                                page.tasks.forEach { if (it.id !in loadedIds) loadedIds.add(it.id) }
                                nextBefore = page.nextBefore
                            }
                        loadingMore = false
                    }
                }
            }) { Text(if (loadingMore) "Loading…" else "Load more") }
        }
    } else {
        Div({
            style {
                marginTop(12.px)
                fontSize(12.px)
                opacity(0.55)
            }
        }) { Text("${tasks.size} of $totalTaskCount tasks") }
    }
}

@Composable
private fun ItemDrillIn(
    mediaLinkId: String,
    state: ActivityState,
) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val targetId = remember(mediaLinkId) { anystream.models.MediaLinkId(mediaLinkId) }
    // One-shot fetch on mount: seed the cache with the summary and grab
    // the timeline (which only the detail endpoint produces). After that,
    // ItemUpdated WS pushes update the summary in the cache; the timeline
    // is shown as-of-mount and refreshes when the user navigates away
    // and back.
    var hydrated by remember(mediaLinkId) { mutableStateOf(false) }
    var timeline by remember(mediaLinkId) {
        mutableStateOf<List<anystream.models.api.ItemTimelineEntryView>>(emptyList())
    }
    LaunchedEffect(mediaLinkId) {
        runCatching { client.activity.itemDetail(targetId) }.onSuccess { d ->
            state.upsertItems(listOf(d.summary))
            timeline = d.timeline
            hydrated = true
        }
    }
    val summary = state.itemsById[targetId]

    BackLink("Back to Items") { router.navigate("/settings/activity/items") }
    if (!hydrated || summary == null) {
        Div({ style { opacity(0.55) } }) { Text("Loading item…") }
        return
    }
    Div({
        classes("d-flex", "align-items-center")
        style {
            gap(14.px)
            marginBottom(6.px)
        }
    }) {
        H2({
            style {
                margin(0.px)
                fontSize(22.px)
                letterSpacing((-0.3).px)
            }
        }) {
            Text(summary.metadataTitle ?: "Unknown title")
        }
        LifecyclePill(summary.lifecycleState)
    }
    Div({
        style {
            property("font-family", "var(--bs-font-monospace)")
            fontSize(12.px)
            opacity(0.55)
            marginBottom(4.px)
        }
    }) { Text(summary.filePath) }
    Div({
        style {
            fontSize(12.px)
            opacity(0.55)
            marginBottom(22.px)
        }
    }) {
        Text("Library: ${summary.libraryId?.value ?: "—"} · last activity ${formatRelativeMs(summary.lifecycleUpdatedAt)}")
    }

    if (summary.lifecycleError != null) {
        Div({
            style {
                padding(12.px)
                borderRadius(8.px)
                marginBottom(22.px)
                property("background", "color-mix(in oklab, #ff6168 8%, transparent)")
                property("border", "1px solid color-mix(in oklab, #ff6168 40%, transparent)")
                property("color", "#ff6168")
                fontSize(12.px)
            }
        }) {
            Div({
                style {
                    fontWeight(700)
                    marginBottom(2.px)
                }
            }) { Text("Failure") }
            Div({ style { property("color", "#ffb3b8") } }) { Text(summary.lifecycleError!!) }
        }
    }

    H3({ classes("as-activity-section") }) { Text("Timeline") }
    Div({ classes("as-activity-timeline") }) {
        if (timeline.isEmpty()) {
            Div({
                style {
                    opacity(0.55)
                    fontSize(12.px)
                }
            }) { Text("No recorded events yet.") }
        }
        timeline.forEach { entry ->
            Div({
                classes("as-activity-timeline-row")
                if (entry.event in setOf("FAILED", "RETRY")) classes("is-failed")
            }) {
                Div({
                    classes("d-flex", "align-items-center")
                    style { gap(10.px) }
                }) {
                    Span({
                        style {
                            fontSize(13.px)
                            fontWeight(600)
                        }
                    }) { Text(stageLabel(entry.stage)) }
                    Span({ classes("as-activity-pill", "tone-" + eventTone(entry.event)) }) {
                        Text(entry.event.lowercase().replaceFirstChar(Char::uppercase))
                    }
                    Span({
                        style {
                            property("font-family", "var(--bs-font-monospace)")
                            fontSize(11.px)
                            opacity(0.55)
                            property("margin-left", "auto")
                        }
                    }) { Text(formatTime(entry.at)) }
                }
                if (entry.detail != null) {
                    Div({
                        style {
                            fontSize(12.px)
                            opacity(0.78)
                            marginTop(4.px)
                        }
                    }) { Text(entry.detail!!) }
                }
            }
        }
    }
}

@Composable
private fun TaskDrillIn(
    jobId: Long,
    state: ActivityState,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val router = Router.current
    val scope = rememberCoroutineScope()

    // One-shot fetch on mount: seed the cache with the current row and
    // grab the audit log (only the dedicated endpoint exposes it). After
    // mount the headline reads live from the cache via TaskUpdated WS
    // pushes; the log is shown as-of-mount and refreshes when the user
    // navigates away and back.
    var hydrated by remember(jobId) { mutableStateOf(false) }
    var log by remember(jobId) { mutableStateOf<List<JobLogEntryView>>(emptyList()) }
    LaunchedEffect(jobId) {
        runCatching { client.jobs.get(JobId(jobId)) }.onSuccess { state.upsertTasks(listOf(it)) }
        runCatching { client.jobs.jobLog(JobId(jobId)) }.onSuccess { log = it }
        hydrated = true
    }
    val t = state.tasksById[jobId]

    BackLink("Back to Tasks") { router.navigate("/settings/activity/tasks") }
    if (!hydrated || t == null) {
        Div({ style { opacity(0.55) } }) { Text("Loading task…") }
        return
    }
    Div({
        classes("d-flex", "align-items-center")
        style {
            gap(14.px)
            marginBottom(6.px)
        }
    }) {
        H2({
            style {
                margin(0.px)
                fontSize(22.px)
                letterSpacing((-0.3).px)
            }
        }) {
            Text("${stageLabel(t.stage)} · ${t.targetKind}: ${t.targetId}")
        }
        JobStatusPill(t.state, sizeMd = true)
    }
    Div({
        style {
            fontSize(12.px)
            opacity(0.55)
            marginBottom(22.px)
        }
    }) {
        Text("Attempts ${t.attemptCount} / ${t.maxAttempts} · created ${formatRelativeMs(t.createdAt)}")
    }
    if (t.lastError != null) {
        Div({
            style {
                padding(12.px)
                borderRadius(8.px)
                marginBottom(22.px)
                property("background", "color-mix(in oklab, #ff6168 8%, transparent)")
                property("border", "1px solid color-mix(in oklab, #ff6168 40%, transparent)")
                property("color", "#ff6168")
                fontSize(12.px)
                property("font-family", "var(--bs-font-monospace)")
            }
        }) { Text(t.lastError!!) }
    }

    if (t.state == anystream.models.api.JobState.RUNNING) {
        Div({ style { marginBottom(18.px) } }) {
            Button({
                classes("btn", "btn-sm", "btn-outline-danger")
                onClick {
                    scope.launch {
                        runCatching { client.jobs.cancel(JobId(jobId)) }
                            .onSuccess { toaster.show("Cancelled job $jobId", ToastLevel.Info) }
                            .onFailure { toaster.show("Cancel failed: ${it.message}", ToastLevel.Error) }
                    }
                }
            }) { Text("Cancel") }
        }
    }

    H3({ classes("as-activity-section") }) { Text("Audit log") }
    Div({ classes("as-activity-card") }) {
        if (log.isEmpty()) {
            EmptyState("No audit entries yet.")
        }
        log.forEach { row ->
            Div({
                style {
                    display(DisplayStyle.Grid)
                    gridTemplateColumns("160px 110px 1fr")
                    gap(14.px)
                    padding(10.px, 14.px)
                    property("align-items", "center")
                    fontSize(12.px)
                    property("font-family", "var(--bs-font-monospace)")
                    property("border-bottom", "1px solid var(--bs-border-color)")
                }
            }) {
                Div({ style { opacity(0.55) } }) { Text(formatTime(row.at)) }
                Div({
                    style {
                        property("color", eventToneCss(row.event))
                        fontWeight(700)
                        property("text-transform", "uppercase")
                        fontSize(10.px)
                        letterSpacing(0.6.px)
                    }
                }) { Text(row.event) }
                Div({ style { opacity(0.78) } }) { Text(row.detail ?: "") }
            }
        }
    }
}

// ── Helper composables ───────────────────────────────────────────

@Composable
fun StatBlock(
    label: String,
    value: String,
    sub: String? = null,
    tone: String = "normal",
) {
    Div({ classes("as-activity-stat") }) {
        Div({ classes("as-activity-stat-label") }) { Text(label) }
        Div({
            classes("as-activity-stat-value")
            if (tone != "normal") classes("tone-$tone")
        }) { Text(value) }
        if (sub != null) {
            Div({ classes("as-activity-stat-sub") }) { Text(sub) }
        }
    }
}

@Composable
private fun BackLink(
    label: String,
    onBack: () -> Unit,
) {
    A(attrs = {
        style {
            property("cursor", "pointer")
            fontSize(12.px)
            opacity(0.78)
            property("display", "inline-flex")
            property("align-items", "center")
            gap(6.px)
            property("text-decoration", "none")
            marginBottom(14.px)
        }
        onClick { onBack() }
    }) {
        I({ classes("bi", "bi-chevron-left") })
        Text(label)
    }
}

@Composable
private fun FilterPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-activity-filter-pill")
        if (active) classes("active")
        onClick { onClick() }
    }) { Text(label) }
}

@Composable
private fun FilterSelect(
    label: String,
    value: String,
    options: List<String>,
    onChange: (String) -> Unit,
) {
    Span({
        classes("d-inline-flex", "align-items-center")
        style {
            gap(8.px)
            fontSize(12.px)
            opacity(0.78)
        }
    }) {
        Text(label)
        Select(attrs = {
            classes("form-select", "form-select-sm")
            style { width(160.px) }
            onChange { ev ->
                onChange(ev.target.value)
            }
        }) {
            options.forEach { opt ->
                Option(opt, attrs = {
                    if (opt == value) attr("selected", "")
                }) { Text(opt) }
            }
        }
    }
}

@Composable
private fun EmptyState(message: String) {
    Div({
        style {
            padding(40.px)
            property("text-align", "center")
            opacity(0.55)
            fontSize(13.px)
        }
    }) { Text(message) }
}

// ── Formatting helpers ───────────────────────────────────────────

private fun stageLabel(stage: Stage): String =
    when (stage) {
        Stage.DISCOVER -> "Discover"
        Stage.IDENTIFY -> "Identify"
        Stage.ANALYZE -> "Analyze"
        Stage.ENRICH -> "Enrich"
        Stage.REFRESH_METADATA -> "Refresh Metadata"
        Stage.FETCH_IMAGE -> "Download Images"
    }

private fun jobStatusLabel(state: anystream.models.api.JobState): String =
    when (state) {
        anystream.models.api.JobState.PENDING -> "Pending"
        anystream.models.api.JobState.RUNNING -> "Running"
        anystream.models.api.JobState.DONE -> "Completed"
        anystream.models.api.JobState.FAILED -> "Failed"
        anystream.models.api.JobState.CANCELLED -> "Cancelled"
    }

private fun eventTone(event: String): String =
    when (event) {
        "FAILED", "RECOVERED_FAILED" -> "failed"
        "SUCCEEDED" -> "completed"
        "RETRY" -> "partial"
        "CANCELLED" -> "cancelled"
        "RECOVERED" -> "running"
        "CLAIMED", "HEARTBEAT" -> "pending"
        else -> "pending"
    }

private fun eventToneCss(event: String): String =
    when (event) {
        "FAILED", "RECOVERED_FAILED" -> "#ff6168"
        "SUCCEEDED" -> "#7cf2a0"
        "RETRY" -> "#ffb347"
        "RECOVERED" -> "#5ec8ff"
        "CANCELLED" -> "rgba(255,255,255,0.55)"
        else -> "rgba(255,255,255,0.55)"
    }

private fun formatRelativeMs(epochMs: Long): String {
    val now = kotlin.js.Date
        .now()
        .toLong()
    val delta = now - epochMs
    if (delta < 0) return "just now"
    val s = delta / 1000
    if (s < 5) return "just now"
    if (s < 60) return "${s}s ago"
    val m = s / 60
    if (m < 60) return "${m}m ago"
    val h = m / 60
    if (h < 24) return "${h}h ago"
    val d = h / 24
    return "${d}d ago"
}

private fun formatDuration(deltaMs: Long): String {
    val s = (deltaMs / 1000).coerceAtLeast(0)
    if (s < 60) return "${s}s"
    val m = s / 60
    val rs = s - (m * 60)
    if (m < 60) return "${m}m ${rs}s"
    val h = m / 60
    val rm = m - (h * 60)
    return "${h}h ${rm}m"
}

private fun formatTime(epochMs: Long): String {
    val d = kotlin.js.Date(epochMs.toDouble())
    val hh = d.getHours().toString().padStart(2, '0')
    val mm = d.getMinutes().toString().padStart(2, '0')
    val ss = d.getSeconds().toString().padStart(2, '0')
    return "$hh:$mm:$ss"
}
