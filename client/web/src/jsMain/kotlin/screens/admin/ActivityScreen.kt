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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.activity.FilterSelect
import anystream.components.activity.FolderCard
import anystream.components.activity.OperationTable
import anystream.components.activity.PageControls
import anystream.components.activity.Pagination
import anystream.components.activity.TasksDrawer
import anystream.components.activity.label
import anystream.components.activity.rememberActivityPager
import anystream.components.activity.usePaged
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.api.LibraryFoldersView
import anystream.models.api.OperationKindView
import anystream.models.api.OperationSummaryView
import app.softwork.routingcompose.RouteBuilder
import app.softwork.routingcompose.Router
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * Routed entry-point for `/settings/activity`. Tabs:
 *   /settings/activity[/folders]    → Activity tab (folder cards)
 *   /settings/activity/folders/{id} → folder drill-in
 *   /settings/activity/history      → operation audit
 *   /settings/activity/items        → triage queue
 *   /settings/activity/items/{id}   → item drill-in
 */
@Composable
fun RouteBuilder.ActivityRoutes() {
    val state = rememberActivityState(LocalAnyStreamClient.current)
    var drawerOp by remember { mutableStateOf<OperationSummaryView?>(null) }

    route("folders") {
        string { directoryId ->
            FolderDrillIn(
                directoryId = DirectoryId(directoryId),
                state = state,
                onOpenTasks = { drawerOp = it },
            )
        }
        noMatch { ActivityHome("activity", state) { drawerOp = it } }
    }
    route("history") {
        noMatch { ActivityHome("history", state) { drawerOp = it } }
    }
    route("items") {
        string { mediaLinkId -> ItemDrillIn(MediaLinkId(mediaLinkId)) }
        noMatch { ActivityHome("items", state) { drawerOp = it } }
    }
    noMatch { ActivityHome("activity", state) { drawerOp = it } }

    drawerOp?.let { op ->
        TasksDrawer(operation = op, onClose = { drawerOp = null })
    }
}

@Composable
private fun ActivityHome(
    activeTab: String,
    state: ActivityState,
    onOpenTasks: (OperationSummaryView) -> Unit,
) {
    val router = Router.current
    val activeFolders = state.activeFolderCount

    H2({ classes("as-screen-title") }) { Text("Activity") }
    P({ classes("as-screen-subtitle") }) {
        Text(
            "Per-folder live state, audit history, and the triage queue. Discover, " +
                "Identify, Analyze, Enrich, plus background image and metadata refreshes — " +
                "every scope of work lands here.",
        )
    }

    Div({ classes("as-activity-tabs") }) {
        ActivityTab("activity", "Activity", state.foldersTotal, activeTab, accent = activeFolders > 0) {
            router.navigate("/settings/activity/folders")
        }
        ActivityTab("history", "History", null, activeTab) {
            router.navigate("/settings/activity/history")
        }
        ActivityTab("items", "Items", null, activeTab) {
            router.navigate("/settings/activity/items")
        }
    }

    when (activeTab) {
        "activity" -> {
            val client = LocalAnyStreamClient.current
            val scope = rememberCoroutineScope()
            if (state.failed) {
                P { Text("Could not refresh folders.") }
                Button({ onClick { scope.launch { state.refresh(client) } } }) { Text("Retry") }
            }
            if (state.loading && state.foldersByLibrary.isEmpty()) {
                P { Text("Loading…") }
            } else {
                FolderActivityTab(state.foldersByLibrary)
            }
        }

        "history" -> {
            HistoryTab(state.foldersByLibrary, onOpenTasks)
        }

        "items" -> {
            ItemsTab()
        }
    }
}

@Composable
private fun ActivityTab(
    key: String,
    label: String,
    count: Int?,
    current: String,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        classes("as-activity-tab")
        if (current == key) classes("active")
        onClick { onClick() }
    }) {
        Text(label)
        if (count != null) Span({ classes("as-activity-tab-count") }) { Text(count.toString()) }
        if (accent && current != key) {
            Span({ classes("as-activity-tab-accent-dot") })
        }
    }
}

@Composable
private fun FolderActivityTab(libraries: List<LibraryFoldersView>) {
    val router = Router.current
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    if (libraries.isEmpty()) {
        EmptyShell("No libraries configured", "Add a library to start importing media.")
        return
    }

    libraries.forEach { lib ->
        val activeCount = lib.folders.count { it.activeOperation != null }
        val folderCount = lib.folders.size
        Div({ classes("as-folders-group") }) {
            Div({ classes("as-folders-group-header") }) {
                Span({ classes("as-folders-group-name") }) { Text(lib.libraryName) }
                Span({ classes("as-folders-group-count") }) {
                    Text("$folderCount folder${if (folderCount == 1) "" else "s"}")
                    if (activeCount > 0) {
                        Text(" · ")
                        Span({ classes("accent") }) { Text("$activeCount active") }
                    }
                }
            }
            Div({ classes("as-folders-group-list") }) {
                lib.folders.forEach { folder ->
                    FolderCard(
                        folder = folder,
                        libraryName = lib.libraryName,
                        mediaKind = lib.mediaKind,
                        onOpen = { router.navigate("/settings/activity/folders/${folder.directoryId.value}") },
                        onRescan = {
                            scope.launch {
                                runCatching { client.library.scanDirectory(folder.directoryId) }
                                    .onSuccess { toaster.show("Rescan queued for ${folder.path}", ToastLevel.Success) }
                                    .onFailure { toaster.show("Rescan failed: ${it.message}", ToastLevel.Error) }
                            }
                        },
                        onCancel = {
                            val opId = folder.activeOperation?.rootJobId ?: return@FolderCard
                            scope.launch {
                                runCatching { client.activity.cancelOperation(opId) }
                                    .onSuccess { toaster.show("Operation cancel requested", ToastLevel.Success) }
                                    .onFailure { toaster.show("Cancel failed: ${it.message}", ToastLevel.Error) }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryTab(
    libraries: List<LibraryFoldersView>,
    onOpenTasks: (OperationSummaryView) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    var libraryFilter by remember { mutableStateOf("all") }
    var kindFilter by remember { mutableStateOf("all") }
    val pager = rememberActivityPager<OperationSummaryView, Long>(libraryFilter, kindFilter) { cursor ->
        val page = client.activity.listOperations(
            libraryId = libraryFilter.takeUnless { it == "all" }?.let(::LibraryId),
            kind = kindFilter.takeUnless { it == "all" },
            limit = 25,
            before = cursor,
        )
        CursorPage(page.operations, page.nextBefore)
    }
    val page by pager.state.collectAsState()
    val paged = usePaged(page.items, 25, pager)
    Div({ classes("as-activity-toolbar") }) {
        FilterSelect(
            label = "Library",
            value = libraryFilter,
            options = listOf("all") + libraries.map { it.libraryId.value },
            optionLabel = { id -> libraries.firstOrNull { it.libraryId.value == id }?.libraryName ?: "All" },
            onChange = { libraryFilter = it },
        )
        FilterSelect(
            label = "Kind",
            value = kindFilter,
            options = listOf("all", "SCAN", "REFRESH_METADATA", "REFETCH_IMAGES", "IDENTIFY", "OTHER"),
            optionLabel = {
                if (it == "all") "All" else OperationKindView.valueOf(it).label()
            },
            onChange = { kindFilter = it },
        )
        Div({ classes("as-activity-toolbar-spacer") })
        Span({ classes("as-activity-toolbar-count") }) {
            Text("${page.items.size} operations loaded")
        }
    }

    if (page.items.isNotEmpty() || (!page.loading && !page.failed)) {
        OperationTable(operations = paged.slice, showFolder = true, onOpen = { id ->
            page.items
                .firstOrNull {
                    it.rootJobId == id
                }?.let(onOpenTasks)
        })
    }
    Pagination(page = paged.page, perPage = 25, total = paged.total, onPage = paged.setPage)
    PageControls(pager, page)
}

@Composable
private fun EmptyShell(
    title: String,
    body: String,
) {
    Div({ classes("as-activity-empty-shell") }) {
        BiIcon("bi-folder")
        Div({ classes("as-activity-empty-title") }) { Text(title) }
        Div({ classes("as-activity-empty-body") }) { Text(body) }
    }
}
