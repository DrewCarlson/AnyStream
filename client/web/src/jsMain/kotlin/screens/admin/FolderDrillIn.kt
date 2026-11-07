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
import anystream.client.util.CommandAction
import anystream.client.util.CursorPage
import anystream.client.util.matches
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.activity.PageControls
import anystream.components.activity.SectionTitle
import anystream.components.activity.rememberActivityPager
import anystream.components.submit
import anystream.models.DirectoryId
import anystream.models.MediaLinkId
import anystream.models.api.FolderView
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import anystream.models.api.OperationSummaryView
import app.softwork.routingcompose.Router
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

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

    var problem by remember(directoryId) { mutableStateOf<anystream.models.ProblemCode?>(null) }
    val itemsPager = rememberActivityPager<ItemSummaryView, Pair<Long, MediaLinkId>>(
        "items",
        directoryId,
        problem,
        itemFilter = { it.matches(ItemVerbState.ATTENTION, problem, folder?.path) },
    ) { cursor ->
        val page = client.activity.listItems(
            directoryId = directoryId,
            verbState = ItemVerbState.ATTENTION.takeIf { problem == null },
            problem = problem,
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
        onClick { router.navigate("/settings/library/folders") }
    }) { Text("← Back to Libraries") }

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
        Span({ classes("as-folder-drill-path") }) { Text("Folder status") }
    }
    anystream.components.activity.FolderCard(
        folder,
        onOpenTasks = onOpenTasks,
        onOpenProblem = { problem = it },
        onRescan = {
            scope.launch {
                toaster.submit(CommandAction.Scan, folder.path) { client.library.scanDirectory(folder.directoryId) }
                client.activityStore.invalidate()
            }
        },
        onCancel = {
            scope.launch {
                try {
                    folder.activeOperation?.let { client.activity.cancelOperation(it.rootJobId) }
                    toaster.show("Cancellation requested", ToastLevel.Info, folder.path)
                    client.activityStore.invalidate()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    toaster.show("Couldn't request cancellation", ToastLevel.Error, "Check the folder status and try again.")
                }
            }
        },
    )

    SectionTitle("Needs attention")
    anystream.components.activity.ProblemGroups(directoryId = directoryId, selected = problem, onSelect = { problem = it })
    if (folderItems.isNotEmpty() || (!itemsPage.loading && !itemsPage.failed)) {
        ItemsInFolderSection(folderItems) { mediaLinkId ->
            router.navigate("/settings/library/items/${mediaLinkId.value}")
        }
    }
    PageControls(itemsPager, itemsPage)
}

@Composable
private fun ItemsInFolderSection(
    items: List<ItemSummaryView>,
    onOpen: (MediaLinkId) -> Unit,
) {
    if (items.isEmpty()) {
        Div({ classes("as-activity-empty-shell") }) {
            BiIcon("bi-folder")
            Div({ classes("as-activity-empty-title") }) { Text("No files need attention") }
            Div({ classes("as-activity-empty-body") }) {
                Text("Any files that need a match or a retry will appear here.")
            }
        }
        return
    }
    ItemTable(items, onOpen = onOpen)
}
