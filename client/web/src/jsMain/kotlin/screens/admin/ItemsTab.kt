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
import anystream.components.activity.ItemStatePill
import anystream.components.activity.PageControls
import anystream.components.activity.rememberActivityPager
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
import org.jetbrains.compose.web.dom.H3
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
    VerbCategory("attention", "Needs attention", "broken", "Choose a match for unidentified files, or review processing errors and retry."),
    VerbCategory("all", "All files", "all", "Everything tracked"),
    VerbCategory("broken", "Broken", "broken", "Files with processing errors. Check the details, fix the cause, then retry."),
    VerbCategory("unmatched", "Unmatched", "unmatched", "Files without a matching title. Choose a movie or series to continue."),
    VerbCategory("inflight", "In flight", "inflight", "Files currently being processed"),
    VerbCategory("ok", "Healthy", "ok", "Files ready to watch"),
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

    H3({ classes("as-attention-title") }) { Text("Review library files") }
    P({ classes("as-items-verb-descr") }) { Text(active.descr) }
    Div({ classes("as-activity-toolbar") }) {
        Div({ classes("as-items-verb-chips") }) {
            VERB_CATEGORIES.forEach { c ->
                Button({
                    classes("as-items-verb-chip", "tone-${c.tone}")
                    if (filter == c.key) classes("active")
                    attr("aria-pressed", (filter == c.key).toString())
                    onClick { filter = c.key }
                }) {
                    Text(c.label)
                }
            }
        }
        Div({ classes("as-activity-toolbar-spacer") })
        Span({ classes("as-activity-toolbar-count") }) { Text("${page.items.size} items loaded") }
    }

    if (page.loading && page.items.isEmpty()) ItemLoading()
    if (page.items.isNotEmpty() || (!page.loading && !page.failed)) {
        ItemTable(page.items) { mediaLinkId ->
            router.navigate("/settings/library/items/${mediaLinkId.value}")
        }
    }
    PageControls(pager, page, showLoading = page.items.isNotEmpty())
}

@Composable
fun ItemTable(
    items: List<ItemSummaryView>,
    onOpen: ((MediaLinkId) -> Unit)? = null,
) {
    Div({ classes("as-item-table") }) {
        if (items.isEmpty()) {
            Div({ classes("as-attention-empty") }) {
                anystream.components.activity.BiIcon("bi-check2-circle")
                H3 { Text("No files to show") }
                P { Text("Files in this category will appear here after a library scan.") }
            }
            return@Div
        }
        items.forEachIndexed { i, item ->
            Div({
                classes("as-item-row")
                if (i < items.size - 1) classes("with-divider")
                if (onOpen != null) {
                    attr("role", "link")
                    attr("tabindex", "0")
                    onKeyDown {
                        if (it.key == "Enter") onOpen(item.mediaLinkId)
                    }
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
                    if (item.metadataTitle != null) {
                        Div({ classes("as-item-path") }) { Text(item.filePath.substringAfterLast('/')) }
                    }
                    Div({ classes("as-item-hint") }) {
                        Text(
                            when (item.verbState) {
                                ItemVerbState.UNMATCHED -> "Choose a matching title"
                                ItemVerbState.BROKEN -> item.lifecycleError ?: "Review the error and retry processing"
                                ItemVerbState.IN_FLIGHT -> "Processing this file…"
                                else -> "Ready to watch"
                            },
                        )
                    }
                }
                Div { ItemStatePill(item.verbState) }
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

    val view = page.items.firstOrNull()
    if (view == null) {
        if (!page.failed) ItemLoading()
        PageControls(pager, page, showLoading = false)
        return
    }
    val item = view.summary
    Div({
        classes("as-item-detail")
        attr("aria-busy", page.loading.toString())
    }) {
        Div({ classes("as-item-overview") }) {
            Div({ classes("as-item-detail-meta") }) {
                Span { Text(item.libraryName.orEmpty()) }
                ItemStatePill(item.verbState)
            }
            H2({ classes("as-screen-title") }) {
                Text(item.metadataTitle ?: item.filePath.substringAfterLast('/'))
            }
            if (item.metadataTitle != null) {
                Div({ classes("as-item-drill-path") }) { Text(item.filePath.substringAfterLast('/')) }
            }
            if (item.verbState == ItemVerbState.BROKEN) {
                item.lifecycleError?.let { err ->
                    Div({ classes("as-item-drill-error") }) { Text(err) }
                }
            }
            ItemActions(item) { client.activityStore.invalidate(item.libraryId) }
        }
        anystream.components.activity.Disclosure("Technical details") {
            Div({ classes("as-item-diagnostics") }) {
                H3 { Text("File location") }
                P({ classes("as-diagnostic-path") }) { Text(item.filePath) }
                item.lifecycleError?.let { error ->
                    H3 { Text("Current issue") }
                    P { Text(error) }
                }
                if (view.timeline.isNotEmpty()) {
                    H3 { Text("Current processing errors") }
                    Div({ classes("as-item-timeline") }) { view.timeline.forEach { TimelineEntry(it) } }
                }
            }
        }
        PageControls(pager, page, showLoading = false)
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

@Composable
private fun ItemLoading() {
    Div({
        classes("as-item-loading")
        attr("role", "status")
        attr("aria-label", "Loading file details")
    }) {
        repeat(3) { Div({ classes("as-skeleton-line") }) }
    }
}
