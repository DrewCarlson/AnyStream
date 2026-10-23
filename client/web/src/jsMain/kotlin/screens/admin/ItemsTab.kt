package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.activity.LifecyclePill
import anystream.components.activity.Pagination
import anystream.components.activity.SectionTitle
import anystream.components.activity.usePaged
import anystream.models.MediaLinkId
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemTimelineEntryView
import anystream.models.api.ItemVerbState
import anystream.util.relativeTimeAgo
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

private data class VerbCategory(val key: String, val label: String, val tone: String, val descr: String)

private val VERB_CATEGORIES = listOf(
    VerbCategory("all", "All", "all", "Everything tracked"),
    VerbCategory("broken", "Broken", "broken", "Failed — retry or rematch"),
    VerbCategory("unmatched", "Unmatched", "unmatched", "Scanned but no candidate"),
    VerbCategory("inflight", "In flight", "inflight", "Currently moving through pipeline"),
    VerbCategory("ok", "Healthy", "ok", "Finished cleanly"),
)

@Composable
fun ItemsTab(items: List<ItemSummaryView>) {
    val router = Router.current
    var filter by remember { mutableStateOf("broken") }

    val counts = remember(items) {
        VERB_CATEGORIES.associate { c ->
            c.key to if (c.key == "all") items.size else items.count { it.verbState.matches(c.key) }
        }
    }
    val filtered = if (filter == "all") items else items.filter { it.verbState.matches(filter) }
    val active = VERB_CATEGORIES.first { it.key == filter }
    val perPage = 25
    val paged = usePaged(filtered, perPage)

    Div({ classes("as-activity-toolbar") }) {
        Div({ classes("as-items-verb-chips") }) {
            VERB_CATEGORIES.forEach { c ->
                Button({
                    classes("as-items-verb-chip", "tone-${c.tone}")
                    if (filter == c.key) classes("active")
                    onClick { filter = c.key }
                }) {
                    Text(c.label)
                    Span({ classes("as-items-verb-count") }) { Text((counts[c.key] ?: 0).toString()) }
                }
            }
        }
        Div({ classes("as-activity-toolbar-spacer") })
        Span({ classes("as-activity-toolbar-count") }) { Text("${filtered.size} items") }
    }

    P({ classes("as-items-verb-descr") }) { Text(active.descr) }

    ItemTable(paged.slice) { mediaLinkId ->
        router.navigate("/settings/activity/items/${mediaLinkId.value}")
    }
    Pagination(page = paged.page, perPage = perPage, total = paged.total, onPage = paged.setPage)
}

@Composable
fun ItemTable(items: List<ItemSummaryView>, onOpen: ((MediaLinkId) -> Unit)? = null) {
    Div({ classes("as-item-table") }) {
        if (items.isEmpty()) {
            Div({ classes("as-tasks-drawer-empty") }) { Text("Nothing matches.") }
            return@Div
        }
        items.forEachIndexed { i, item ->
            Div({
                classes("as-item-row")
                if (i < items.size - 1) classes("with-divider")
                if (onOpen != null) {
                    classes("clickable")
                    onClick { onOpen(item.mediaLinkId) }
                }
            }) {
                Div {
                    Div({
                        classes("as-item-title")
                        if (item.metadataTitle == null) classes("as-item-title-unknown")
                    }) {
                        Text(item.metadataTitle ?: "Unknown title")
                    }
                    Div({ classes("as-item-path") }) { Text(item.filePath) }
                    item.lifecycleError?.let { err ->
                        Div({ classes("as-item-error") }) { Text(err) }
                    }
                }
                Div { LifecyclePill(item.lifecycleState) }
                Div({ classes("as-item-library") }) { Text(item.libraryName.orEmpty()) }
                Div({ classes("as-item-trailing") }) {
                    Text(relativeTimeAgo(item.lifecycleUpdatedAt))
                }
            }
        }
    }
}

@Composable
fun ItemDrillIn(mediaLinkId: MediaLinkId) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    var detail by remember { mutableStateOf<ItemDetailView?>(null) }
    var loadFailed by remember { mutableStateOf(false) }

    LaunchedEffect(mediaLinkId) {
        runCatching { client.activity.itemDetail(mediaLinkId) }
            .onSuccess { detail = it }
            .onFailure { loadFailed = true }
    }

    Button({
        classes("as-back-btn")
        onClick { router.navigate("/settings/activity/items") }
    }) { Text("← Back to Items") }

    if (loadFailed) {
        P { Text("Failed to load item.") }
        return
    }
    val view = detail ?: run {
        P { Text("Loading…") }
        return
    }
    val item = view.summary

    Div({ classes("as-screen-title-row") }) {
        H2({ classes("as-screen-title") }) {
            Text(item.metadataTitle ?: "Unknown title")
        }
        LifecyclePill(item.lifecycleState)
    }
    Div({ classes("as-item-drill-path") }) { Text(item.filePath) }
    item.lifecycleError?.let { err ->
        Div({ classes("as-item-drill-error") }) { Text(err) }
    }

    SectionTitle("Timeline")
    if (view.timeline.isEmpty()) {
        Div({ classes("as-tasks-drawer-empty") }) { Text("No recorded events yet.") }
    } else {
        Div({ classes("as-item-timeline") }) {
            view.timeline.forEach { entry -> TimelineEntry(entry) }
        }
    }
}

@Composable
private fun TimelineEntry(entry: ItemTimelineEntryView) {
    Div({ classes("as-item-timeline-row") }) {
        Span({ classes("as-item-timeline-stage") }) { Text(entry.stage.name) }
        Span({ classes("as-item-timeline-event") }) { Text(entry.event) }
        Span({ classes("as-item-timeline-detail") }) {
            Text(entry.detail ?: "")
        }
        Span({ classes("as-item-timeline-at") }) { Text(relativeTimeAgo(entry.at)) }
    }
}

private fun ItemVerbState.matches(key: String): Boolean = when (key) {
    "broken" -> this == ItemVerbState.BROKEN
    "unmatched" -> this == ItemVerbState.UNMATCHED
    "inflight" -> this == ItemVerbState.IN_FLIGHT
    "ok" -> this == ItemVerbState.HEALTHY
    else -> true
}
