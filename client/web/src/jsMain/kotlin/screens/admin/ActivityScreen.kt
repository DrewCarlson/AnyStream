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
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.EmptyState
import anystream.components.activity.RunDrawer
import anystream.models.DirectoryId
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.api.OperationSummaryView
import anystream.screens.settings.library.StorageScreen
import app.softwork.routingcompose.RouteBuilder
import app.softwork.routingcompose.Router
import io.ktor.http.Url
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

@Composable
fun RouteBuilder.ActivityRoutes() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val state = rememberActivityState(client)
    var drawerOp by remember { mutableStateOf<OperationSummaryView?>(null) }
    val path by router.getPath("/")
    val seesRuns = rememberSeesRuns(client)
    val openRun: (OperationSummaryView) -> Unit = { drawerOp = it }
    val onOpenTasks = openRun.takeIf { seesRuns }
    LaunchedEffect(path, seesRuns) {
        if (!seesRuns) return@LaunchedEffect
        val run = Url(window.location.href).parameters["run"]?.toLongOrNull() ?: return@LaunchedEffect
        drawerOp = runCatching { client.activity.operationDetail(run).summary }.getOrNull()
    }

    route("folders") {
        string { directoryId ->
            FolderDrillIn(
                directoryId = DirectoryId(directoryId),
                state = state,
                onOpenTasks = onOpenTasks,
            )
        }
        noMatch { ActivityHome("activity", state, onOpenTasks) }
    }
    route("problems") {
        string { directoryId -> ProblemFolderScreen(DirectoryId(directoryId)) }
        noMatch { ActivityHome("items", state, onOpenTasks) }
    }
    route("items") {
        string { mediaLinkId -> ItemDrillIn(MediaLinkId(mediaLinkId), remember(mediaLinkId) { folderPageOf(window.location.href) }) }
        noMatch { ActivityHome("items", state, onOpenTasks) }
    }
    route("storage") { ActivityHome("storage", state, onOpenTasks) }
    noMatch { ActivityHome("activity", state, onOpenTasks) }

    drawerOp?.let { op ->
        RunDrawer(
            operation = op,
            onClose = { drawerOp = null },
            onOpenProblems = { run ->
                drawerOp = null
                router.navigate("/settings/library/items" + run.directoryId?.let { "?directoryId=${it.value}" }.orEmpty())
            },
        )
    }
}

@Composable
private fun ActivityHome(
    activeTab: String,
    state: ActivityState,
    onOpenTasks: ((OperationSummaryView) -> Unit)?,
) {
    val router = Router.current
    val activeFolders = state.activeFolderCount
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canManage = Permission.check(Permission.ManageCollection, permissions.orEmpty())
    val activity by client.activityStatus.snapshot.collectAsState()

    H2({ classes("as-screen-title") }) { Text("Libraries") }
    Div({ classes("as-activity-tabs") }) {
        ActivityTab("activity", "Overview", activeFolders.takeIf { it > 0 }, activeTab, accent = activeFolders > 0) {
            router.navigate("/settings/library/folders")
        }
        ActivityTab("items", "Needs attention", activity?.attentionCount?.takeIf { it > 0 }, activeTab) {
            router.navigate("/settings/library/items")
        }
        if (canManage) {
            ActivityTab("storage", "Storage", null, activeTab) {
                router.navigate("/settings/library/storage")
            }
        }
    }

    when (activeTab) {
        "activity" -> {
            anystream.screens.settings.library
                .LibrariesScreen(onOpenTasks)
        }

        "items" -> {
            ItemsTab()
        }

        "storage" -> {
            if (canManage) {
                StorageScreen()
            } else {
                EmptyState("bi-lock", "You don't have access to storage", "Ask an administrator for permission to manage libraries.")
            }
        }
    }
}

@Composable
fun ActivityTab(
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
