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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.activity.OperationTable
import anystream.components.activity.PageControls
import anystream.components.activity.SectionTitle
import anystream.components.activity.label
import anystream.components.activity.rememberActivityPager
import anystream.models.DirectoryId
import anystream.models.MediaLinkId
import anystream.models.api.FolderView
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.util.relativeTimeAgo
import app.softwork.routingcompose.Router
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * Focused page for one folder. Three sections: Now (live op + per-stage),
 * History (operation rows for this folder), Items in this folder.
 */
@Composable
fun FolderDrillIn(
    directoryId: DirectoryId,
    state: ActivityState,
    onOpenTasks: (OperationSummaryView) -> Unit,
) {
    val router = Router.current
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    val (lib, folder) = remember(directoryId, state.foldersByLibrary.toList()) {
        state.foldersByLibrary.firstNotNullOfOrNull { lib ->
            lib.folders.firstOrNull { it.directoryId == directoryId }?.let { lib to it }
        } ?: (null to null)
    }

    val operationsPager = rememberActivityPager<OperationSummaryView, Long>(directoryId) { cursor ->
        val page = client.activity.listOperations(directoryId = directoryId, limit = 25, before = cursor)
        CursorPage(page.operations, page.nextBefore)
    }
    val operationsPage by operationsPager.state.collectAsState()
    val folderOps = operationsPage.items
    val itemsPager = rememberActivityPager<ItemSummaryView, Pair<Long, MediaLinkId>>(directoryId) { cursor ->
        val page = client.activity.listItems(
            directoryId = directoryId,
            limit = 25,
            beforeUpdatedAt = cursor?.first,
            beforeMediaLinkId = cursor?.second,
        )
        CursorPage(page.items, page.nextBefore?.let { it to checkNotNull(page.nextBeforeId) })
    }
    val itemsPage by itemsPager.state.collectAsState()
    val folderItems = itemsPage.items

    Button({
        classes("as-back-btn")
        onClick { router.navigate("/settings/activity/folders") }
    }) { Text("← Back to Activity") }

    if (lib == null || folder == null) {
        when {
            state.loading -> {
                P { Text("Loading folder…") }
            }

            state.failed -> {
                P { Text("Could not load folder.") }
                Button({ onClick { scope.launch { state.refresh(client) } } }) { Text("Retry") }
            }

            else -> {
                P { Text("Folder not found.") }
            }
        }
        return
    }

    Div({ classes("as-folder-drill-header") }) {
        H2({ classes("as-screen-title") }) { Text(lib.libraryName) }
        Span({ classes("as-folder-drill-sep") }) { Text("·") }
        Span({ classes("as-folder-drill-path") }) { Text(folder.path) }
    }
    Div({ classes("as-folder-drill-summary") }) {
        Text("${folder.itemsCount} items")
        if (folder.unmatchedCount > 0) {
            Text(" · ")
            Span({ classes("tone-unmatched") }) { Text("${folder.unmatchedCount} unmatched") }
        }
        if (folder.brokenCount > 0) {
            Text(" · ")
            Span({ classes("tone-broken") }) { Text("${folder.brokenCount} broken") }
        }
    }

    SectionTitle(
        label = "Now",
        trailing = {
            IconBtnSm("bi-arrow-clockwise", "Rescan") {
                scope.launch {
                    runCatching { client.library.scanDirectory(folder.directoryId) }
                        .onSuccess { toaster.show("Rescan queued for ${folder.path}", ToastLevel.Success) }
                        .onFailure { toaster.show("Rescan failed: ${it.message}", ToastLevel.Error) }
                }
            }
        },
    )
    NowSection(folder) {
        val opId = folder.activeOperation?.rootJobId ?: return@NowSection
        scope.launch {
            runCatching { client.activity.cancelOperation(opId) }
                .onSuccess { toaster.show("Cancel requested", ToastLevel.Success) }
                .onFailure { toaster.show("Cancel failed: ${it.message}", ToastLevel.Error) }
        }
    }

    SectionTitle(
        label = "History",
        trailing = {
            Span({ classes("as-folder-drill-history-count") }) {
                Text("${folderOps.size} operations")
            }
        },
    )
    OperationTable(
        operations = folderOps,
        showFolder = false,
        onOpen = { rootJobId -> folderOps.firstOrNull { it.rootJobId == rootJobId }?.let(onOpenTasks) },
        emptyText = "No operations on this folder yet.",
    )

    PageControls(operationsPager, operationsPage)

    SectionTitle("Items in this folder")
    ItemsInFolderSection(folderItems) { mediaLinkId ->
        router.navigate("/settings/activity/items/${mediaLinkId.value}")
    }
    PageControls(itemsPager, itemsPage)
}

@Composable
private fun NowSection(
    folder: FolderView,
    onCancelAll: () -> Unit,
) {
    val op = folder.activeOperation
    if (op == null || op.state != OperationStateView.Running) {
        Div({ classes("as-folder-now-idle") }) {
            BiIcon("bi-check2-circle")
            Div({ classes("as-folder-now-idle-text") }) {
                Div({ classes("as-folder-now-idle-title") }) { Text("Idle") }
                Div({ classes("as-folder-now-idle-sub") }) {
                    val text = folder.lastScanCompletedAt
                        ?.let { "Last scan ${relativeTimeAgo(it)}. Nothing running on this folder." }
                        ?: "Nothing running on this folder."
                    Text(text)
                }
            }
        }
        return
    }

    val total = op.totalDescendants.coerceAtLeast(1)
    val done = op.doneCount + op.failedCount + op.cancelledCount
    val pct = (done.toDouble() / total.toDouble() * 100.0).coerceIn(0.0, 100.0)

    Div({ classes("as-folder-now-active") }) {
        Div({ classes("as-folder-now-header") }) {
            Span({ classes("as-folder-card-live-tag") }) {
                Span({ classes("as-folder-card-live-dot") })
                Text("Live")
            }
            Span({ classes("as-folder-now-label") }) { Text(op.kind.label()) }
            Div({ classes("as-folder-now-spacer") })
            Button({
                classes("as-folder-now-cancel")
                onClick { onCancelAll() }
            }) {
                BiIcon("bi-x")
                Text(" Cancel")
            }
        }
        Div({ classes("as-folder-now-progress-row") }) {
            Span({ classes("as-folder-now-counts") }) { Text("$done / ${op.totalDescendants}") }
            Span({ classes("as-folder-now-pct") }) { Text("${pct.toInt()}%") }
        }
        Div({ classes("as-folder-card-progress") }) {
            Div({
                classes("as-folder-card-progress-fill")
                attr("style", "width: ${pct.toInt()}%;")
            })
        }
        Div({ classes("as-folder-now-stages") }) {
            op.perStageProgress.entries
                .sortedBy { it.key.ordinal }
                .forEach { (stage, p) ->
                    Div({ classes("as-folder-now-stage-row") }) {
                        Span({ classes("as-folder-now-stage-name") }) { Text(stage.name) }
                        Div({ classes("as-folder-card-progress") }) {
                            val sPct = if (p.total > 0) p.done.toDouble() / p.total.toDouble() * 100.0 else 0.0
                            Div({
                                classes("as-folder-card-progress-fill")
                                attr("style", "width: ${sPct.toInt()}%;")
                            })
                        }
                        Span({ classes("as-folder-now-stage-counts") }) {
                            Text("${p.done} / ${p.total}")
                        }
                    }
                }
        }
    }
}

@Composable
private fun ItemsInFolderSection(
    items: List<ItemSummaryView>,
    onOpen: (MediaLinkId) -> Unit,
) {
    val groups = listOf(
        Triple("broken", "Broken", ItemVerbState.BROKEN),
        Triple("unmatched", "Unmatched", ItemVerbState.UNMATCHED),
        Triple("inflight", "In flight", ItemVerbState.IN_FLIGHT),
        Triple("ok", "Healthy", ItemVerbState.HEALTHY),
    )

    Div({ classes("as-folder-drill-stats") }) {
        groups.forEach { (key, label, state) ->
            val count = items.count { it.verbState == state }
            Div({ classes("as-folder-drill-stat", "tone-$key") }) {
                Div({ classes("as-folder-drill-stat-num") }) { Text(count.toString()) }
                Div({ classes("as-folder-drill-stat-label") }) { Text(label) }
            }
        }
    }

    if (items.isEmpty()) {
        Div({ classes("as-activity-empty-shell") }) {
            BiIcon("bi-folder")
            Div({ classes("as-activity-empty-title") }) { Text("No items in this folder yet") }
            Div({ classes("as-activity-empty-body") }) {
                Text("Items will appear here once a scan discovers files.")
            }
        }
        return
    }
    ItemTable(items, onOpen = onOpen)
}

@Composable
private fun IconBtnSm(
    icon: String,
    title: String,
    onClick: () -> Unit,
) {
    Button({
        classes("as-iconbtn", "size-sm")
        attr("title", title)
        onClick { onClick() }
    }) {
        BiIcon(icon)
    }
}
