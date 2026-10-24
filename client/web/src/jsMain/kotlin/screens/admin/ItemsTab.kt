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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.components.activity.LifecyclePill
import anystream.components.activity.PageControls
import anystream.components.activity.Pagination
import anystream.components.activity.SectionTitle
import anystream.components.activity.rememberActivityPager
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

private data class VerbCategory(
    val key: String,
    val label: String,
    val tone: String,
    val descr: String,
)

private val VERB_CATEGORIES = listOf(
    VerbCategory("attention", "Needs attention", "broken", "Files that need a match or a retry"),
    VerbCategory("all", "All files", "all", "Everything tracked"),
    VerbCategory("broken", "Broken", "broken", "Failed — retry or rematch"),
    VerbCategory("unmatched", "Unmatched", "unmatched", "Scanned but no candidate"),
    VerbCategory("inflight", "In flight", "inflight", "Currently moving through pipeline"),
    VerbCategory("ok", "Healthy", "ok", "Finished cleanly"),
)

@Composable
fun ItemsTab() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    var filter by remember { mutableStateOf("attention") }

    val category = when (filter) {
        "attention" -> ItemVerbState.ATTENTION
        "broken" -> ItemVerbState.BROKEN
        "unmatched" -> ItemVerbState.UNMATCHED
        "inflight" -> ItemVerbState.IN_FLIGHT
        "ok" -> ItemVerbState.HEALTHY
        else -> null
    }
    val pager = rememberActivityPager<ItemSummaryView, Pair<Long, MediaLinkId>>("items", category) { cursor ->
        val page = client.activity.listItems(
            verbState = category,
            limit = 25,
            beforeUpdatedAt = cursor?.first,
            beforeMediaLinkId = cursor?.second,
        )
        CursorPage(page.items, page.nextBefore?.let { it to checkNotNull(page.nextBeforeId) })
    }
    val page by pager.state.collectAsState()
    val active = VERB_CATEGORIES.first { it.key == filter }
    val perPage = 25

    Div({ classes("as-activity-toolbar") }) {
        Div({ classes("as-items-verb-chips") }) {
            VERB_CATEGORIES.forEach { c ->
                Button({
                    classes("as-items-verb-chip", "tone-${c.tone}")
                    if (filter == c.key) classes("active")
                    onClick { filter = c.key }
                }) {
                    Text(c.label)
                }
            }
        }
        Div({ classes("as-activity-toolbar-spacer") })
        Span({ classes("as-activity-toolbar-count") }) { Text("${page.items.size} items loaded") }
    }

    P({ classes("as-items-verb-descr") }) { Text(active.descr) }

    if (page.items.isNotEmpty() || (!page.loading && !page.failed)) {
        ItemTable(page.items) { mediaLinkId ->
            router.navigate("/settings/library/items/${mediaLinkId.value}")
        }
    }
    PageControls(pager, page)
}

@Composable
fun ItemTable(
    items: List<ItemSummaryView>,
    onOpen: ((MediaLinkId) -> Unit)? = null,
) {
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
                        Text(item.metadataTitle ?: item.filePath.substringAfterLast('/'))
                    }
                    Div({ classes("as-item-path") }) { Text(item.filePath.substringAfterLast('/')) }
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
    val pager = rememberActivityPager<ItemDetailView, Unit>("item", mediaLinkId) {
        CursorPage(listOf(client.activity.itemDetail(mediaLinkId)), null)
    }
    val page by pager.state.collectAsState()

    Button({
        classes("as-back-btn")
        onClick { router.navigate("/settings/library/items") }
    }) { Text("← Back to Needs attention") }

    PageControls(pager, page)
    val view = page.items.firstOrNull() ?: return
    val item = view.summary

    Div({ classes("as-screen-title-row") }) {
        H2({ classes("as-screen-title") }) {
            Text(item.metadataTitle ?: item.filePath.substringAfterLast('/'))
        }
        LifecyclePill(item.lifecycleState)
    }
    Div({ classes("as-item-drill-path") }) { Text(item.filePath.substringAfterLast('/')) }
    item.lifecycleError?.let { err ->
        Div({ classes("as-item-drill-error") }) { Text(err) }
    }

    ItemActions(item) { client.activityStore.invalidate(item.libraryId) }
    anystream.components.activity.Disclosure("Technical details") {
        P { Text(item.filePath) }
        P { Text("Recent errors and retries are kept for up to 7 days. Current file status is retained.") }
        if (view.timeline.isEmpty()) {
            P { Text("No recent diagnostic events.") }
        } else {
            Div({ classes("as-item-timeline") }) { view.timeline.forEach { TimelineEntry(it) } }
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
