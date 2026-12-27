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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CommandAction
import anystream.client.util.activeScan
import anystream.components.EmptyState
import anystream.components.ErrorState
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.activity.SectionTitle
import anystream.components.submit
import anystream.models.DirectoryId
import anystream.models.api.ItemVerbState
import anystream.models.api.OperationSummaryView
import anystream.routing.OverviewPage
import anystream.screens.settings.filesAddress
import anystream.screens.settings.sections.LoadingText
import app.softwork.routingcompose.Router
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

@Composable
fun FolderDrillIn(
    directoryId: DirectoryId,
    state: ActivityState,
    onOpenTasks: ((OperationSummaryView) -> Unit)?,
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
    var isGrouped by remember(directoryId) { mutableStateOf(true) }

    Button({
        classes("as-back-btn")
        onClick { router.navigate(filesAddress()) }
    }) {
        BiIcon("bi-chevron-left")
        Text(OverviewPage.FILES.title)
    }

    if (lib == null || folder == null) {
        when {
            state.loading -> {
                LoadingText()
            }

            state.failed -> {
                ErrorState("Couldn't load this folder") { scope.launch { state.refresh(client) } }
            }

            else -> {
                EmptyState("bi-folder", "This folder is no longer part of a library")
            }
        }
        return
    }

    Div({ classes("as-folder-drill-header") }) {
        H1({ classes("as-screen-title") }) { Text(lib.libraryName) }
        Span({ classes("as-folder-drill-sep") }) { Text("·") }
        Span({ classes("as-folder-drill-path") }) { Text("Folder status") }
    }
    val cancel = {
        scope.launch {
            try {
                folder.activeScan?.let { client.activity.cancelOperation(it.rootJobId) }
                toaster.show("Canceling…", ToastLevel.Info, folder.path)
                client.activityStore.invalidate()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                toaster.show("Couldn't cancel", ToastLevel.Error, "Check the folder status and try again.")
            }
        }
        Unit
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
        onCancel = cancel.takeIf { onOpenTasks != null },
        showsProgress = onOpenTasks != null,
    )

    SectionTitle("Needs attention")
    anystream.components.activity.ProblemGroups(directoryId = directoryId, selected = problem, onSelect = { problem = it })
    Div({ classes("as-activity-toolbar") }) {
        Div({ classes("as-activity-toolbar-spacer") })
        GroupingButton(isGrouped) { isGrouped = it }
    }
    val from = "folders/${directoryId.value}"
    if (isGrouped) {
        ProblemFolders(directoryId, problem, from)
    } else {
        FileList(ItemVerbState.ATTENTION, problem, directoryId, from, folder.path)
    }
}
