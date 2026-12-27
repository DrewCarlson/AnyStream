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
package anystream.screens.settings.overview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.activity.BiIcon
import anystream.components.activity.RunDrawer
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.MediaLinkId
import anystream.models.api.FolderView
import anystream.models.api.OperationSummaryView
import anystream.routing.OverviewPage
import anystream.screens.admin.ActivityState
import anystream.screens.admin.FolderDrillIn
import anystream.screens.admin.ItemDrillIn
import anystream.screens.admin.ItemsTab
import anystream.screens.admin.ProblemFolderScreen
import anystream.screens.admin.folderPageOf
import anystream.screens.admin.rememberActivityState
import anystream.screens.admin.rememberSeesRuns
import anystream.screens.settings.PageMissing
import anystream.screens.settings.filesAddress
import anystream.screens.settings.folderAddress
import anystream.screens.settings.library.MissingFiles
import anystream.screens.settings.library.fileCount
import anystream.screens.settings.navigateTo
import anystream.util.relativeTimeAgo
import app.softwork.routingcompose.Router
import io.ktor.http.Url
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text

/**
 * What needs attention in the libraries, and every single file.
 *
 * @param parts of the address after the one of the files.
 */
@Composable
internal fun FilesPages(parts: List<String>) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val state = rememberActivityState(client)
    val seesRuns = rememberSeesRuns(client)
    val path by router.getPath("/")
    var openRun by remember { mutableStateOf<OperationSummaryView?>(null) }
    LaunchedEffect(path, seesRuns) {
        if (!seesRuns) return@LaunchedEffect
        val run = Url(window.location.href).parameters["run"]?.toLongOrNull() ?: return@LaunchedEffect
        openRun = try {
            client.activity.operationDetail(run).summary
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }
    val id = parts.lastOrNull().orEmpty()
    when {
        parts.isEmpty() -> {
            FilesPage(state)
        }

        parts.size == 1 -> {
            key(id) { ItemDrillIn(MediaLinkId(id), remember(id) { folderPageOf(window.location.href) }) }
        }

        parts.size == 2 && parts.first() == "folders" -> {
            val onOpenRun: (OperationSummaryView) -> Unit = { openRun = it }
            key(id) { FolderDrillIn(DirectoryId(id), state, onOpenRun.takeIf { seesRuns }) }
        }

        parts.size == 2 && parts.first() == "problems" -> {
            key(id) { ProblemFolderScreen(DirectoryId(id)) }
        }

        else -> {
            PageMissing()
        }
    }
    openRun?.let { run ->
        RunDrawer(
            operation = run,
            onClose = { openRun = null },
            onOpenProblems = { shown ->
                openRun = null
                router.navigateTo(filesAddress(shown.directoryId?.let { "directoryId=${it.value}" }.orEmpty()))
            },
        )
    }
}

@Composable
private fun FilesPage(state: ActivityState) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val libraries by client.library.libraries.collectAsState()
    val path by Router.current.getPath("/")
    OverviewPageFrame(OverviewPage.FILES) {
        // Links with a filter lead here while the page is open.
        key(path) { ItemsTab() }
        val folders = state.foldersByLibrary.flatMap { library -> library.folders.map { library.libraryName to it } }
        if (folders.isNotEmpty()) {
            PageGroup("Folders") { folders.forEach { (library, folder) -> key(folder.directoryId.value) { FolderRow(library, folder) } } }
        }
        libraries.forEach { library: Library ->
            key(library.id.value) {
                val scans = state.foldersByLibrary
                    .find { it.libraryId == library.id }
                    ?.folders
                    .orEmpty()
                    .map { it.lastScanCompletedAt }
                MissingFiles(library, refreshKey = scans, onRemoved = { scope.launch { state.refresh(client) } })
            }
        }
    }
}

@Composable
private fun FolderRow(
    library: String,
    folder: FolderView,
) {
    val problems = folder.brokenCount + folder.unmatchedCount
    val details = listOfNotNull(
        library,
        fileCount(folder.itemsCount),
        if (problems > 0) "$problems need attention" else null,
        folder.lastScanCompletedAt?.let { "Checked ${relativeTimeAgo(it)}" } ?: "Not scanned",
    )
    CardLink(folderAddress(folder.directoryId.value), { classes("as-setting-row") }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(folder.path) }
            Div({ classes("as-setting-hint") }) { Text(details.joinToString(" · ")) }
        }
        BiIcon("bi-chevron-right", listOf("as-row-chevron"))
    }
}
