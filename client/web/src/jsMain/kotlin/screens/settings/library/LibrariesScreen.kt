/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.screens.settings.library

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.client.util.CommandAction
import anystream.client.util.activeScan
import anystream.commands.CommandAcceptance
import anystream.components.EmptyState
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.activity.FolderCard
import anystream.components.show
import anystream.components.submit
import anystream.models.Library
import anystream.models.api.ActivityKind
import anystream.models.api.FolderView
import anystream.models.api.OperationSummaryView
import anystream.util.relativeTimeAgo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.*

@Composable
fun LibrariesScreen(onOpenTasks: ((OperationSummaryView) -> Unit)? = null) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    val libraries by client.library.libraries.collectAsState()

    val activity = anystream.screens.admin.rememberActivityState(client)
    val router = app.softwork.routingcompose.Router.current
    var refreshToken by remember { mutableStateOf(0) }
    LaunchedEffect(refreshToken, libraries.size) { client.activityStore.invalidate() }

    val snapshot by client.activityStatus.snapshot.collectAsState()
    var editing by remember { mutableStateOf<Library?>(null) }

    if (!activity.failed && activity.foldersByLibrary.isEmpty() && (activity.loading || libraries.isNotEmpty())) {
        Div({
            classes("as-item-loading")
            attr("role", "status")
            attr("aria-label", "Loading library status")
        }) {
            repeat(3) { Div({ classes("as-skeleton-line") }) }
        }
        return
    }
    if (activity.failed && activity.foldersByLibrary.isEmpty()) {
        ErrorState("Couldn't load your libraries") { scope.launch { activity.refresh(client) } }
        return
    }

    val stats = LibrariesOverview(
        totalItems = activity.foldersByLibrary.sumOf { lib -> lib.folders.sumOf { it.readyCount } },
        totalUnknown = activity.foldersByLibrary.sumOf { lib -> lib.folders.sumOf { it.brokenCount + it.unmatchedCount } },
        perLibrary = activity.foldersByLibrary.associate { lib ->
            lib.libraryId.value to LibrarySummary(
                items = lib.folders.sumOf { it.readyCount },
                unknown = lib.folders.sumOf { it.brokenCount + it.unmatchedCount },
                folderCount = lib.folders.size,
            )
        },
    )

    Div {
        LibrariesHeader(
            libraryCount = libraries.size,
            totalItems = stats.totalItems,
            totalUnknown = stats.totalUnknown,
            onScanAll = {
                scope.launch {
                    val results = mutableListOf<CommandAcceptance>()
                    var failures = 0
                    libraries.filter { stats.perLibrary[it.id.value]?.folderCount != 0 }.forEach { library ->
                        try {
                            results += client.library.scanLibrary(library.id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failures++
                        }
                    }
                    toaster.show(results, CommandAction.Scan, "All libraries", failedRequests = failures)
                    refreshToken += 1
                }
            },
        )

        Div({ classes("d-flex", "flex-column", "gap-3") }) {
            libraries.forEach { library ->
                Div({ classes("as-library-entry") }) {
                    val folders = activity.foldersByLibrary
                        .firstOrNull { it.libraryId == library.id }
                        ?.folders
                        .orEmpty()
                    val scan = libraryScan(library.id, folders, snapshot)
                    val isScanning = scan != null && !scan.isDone
                    LibraryHeading(
                        library = library,
                        folders = folders,
                        isScanning = isScanning,
                        onRescan = {
                            scope.launch {
                                try {
                                    val results = if (stats.perLibrary[library.id.value]?.folderCount == 0) {
                                        emptyList()
                                    } else {
                                        client.library.scanLibrary(library.id)
                                    }
                                    toaster.show(results, CommandAction.Scan, library.name)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    toaster.show(emptyList(), CommandAction.Scan, library.name, failedRequests = 1)
                                }
                                refreshToken += 1
                            }
                        },
                        onEdit = { editing = library },
                    )
                    LibraryStatus(library, folders, snapshot)
                    MissingFiles(
                        library = library,
                        refreshKey = folders.map { it.lastScanCompletedAt },
                        onRemoved = { refreshToken += 1 },
                    )
                    Div({ classes("as-library-folder-list") }) {
                        if (folders.isEmpty() && scan == null) {
                            Div({ classes("as-library-no-folders") }) {
                                P({ classes("as-setting-hint") }) { Text("Add a folder from your server to fill this library.") }
                                Button({
                                    classes("as-btn-secondary")
                                    onClick { editing = library }
                                }) { Text("Add a folder") }
                            }
                        }
                        folders.forEach { folder ->
                            // The library already shows the scan of its only folder, but not what follows, like artwork,
                            // and not that it waits for metadata.
                            val isShownAbove = isScanning && folders.size == 1 &&
                                snapshot?.tasks.orEmpty().any { it.kind == ActivityKind.SCAN && it.libraryId == library.id }
                            FolderCard(
                                folder,
                                showsProgress = onOpenTasks != null && !isShownAbove,
                                onOpenTasks = onOpenTasks,
                                onOpen = { router.navigate("/settings/library/folders/${folder.directoryId.value}") },
                                onOpenProblem = { code ->
                                    router.navigate("/settings/library/items?problem=${code.name}&directoryId=${folder.directoryId.value}")
                                },
                                onRescan = {
                                    scope.launch {
                                        toaster.submit(
                                            CommandAction.Scan,
                                            folder.path,
                                            ToastAction("View folder status", "/settings/library/folders/${folder.directoryId.value}"),
                                        ) { client.library.scanDirectory(folder.directoryId) }
                                        client.activityStore.invalidate()
                                    }
                                },
                                onCancel = {
                                    scope.launch {
                                        folder.activeScan?.let { operation ->
                                            try {
                                                client.activity.cancelOperation(operation.rootJobId)
                                                toaster.show("Canceling…", ToastLevel.Info, folder.path)
                                                client.activityStore.invalidate()
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                toaster.show(
                                                    "Couldn't cancel",
                                                    ToastLevel.Error,
                                                    "Check the folder status and try again.",
                                                )
                                            }
                                        }
                                    }
                                    Unit
                                }.takeIf { onOpenTasks != null && !isShownAbove },
                            )
                        }
                    }
                }
            }
            if (libraries.isEmpty()) {
                EmptyState("bi-collection", "No libraries", "There are no libraries that you can manage.")
            }
        }
    }

    editing?.let { library ->
        EditLibraryModal(
            library = library,
            onClosed = {
                editing = null
                refreshToken += 1
            },
        )
    }
}

@Composable
private fun LibrariesHeader(
    libraryCount: Int,
    totalItems: Int,
    totalUnknown: Int,
    onScanAll: () -> Unit,
) {
    Div({ classes("as-libraries-header") }) {
        Div({ classes("as-setting-hint") }) {
            Text("${if (libraryCount == 1) "1 library" else "$libraryCount libraries"} · ${formatCount(totalItems)} ready")
            if (totalUnknown > 0) {
                Span({ classes("as-text-warning") }) {
                    Text(" · ${formatCount(totalUnknown)} ${if (totalUnknown == 1) "needs" else "need"} attention")
                }
            }
        }
        if (libraryCount > 0) {
            Button({
                classes("as-btn-secondary")
                onClick { onScanAll() }
            }) { Text("Scan all libraries") }
        }
    }
}

@Composable
private fun LibraryHeading(
    library: Library,
    folders: List<FolderView>,
    isScanning: Boolean,
    onRescan: () -> Unit,
    onEdit: () -> Unit,
) {
    Div({ classes("as-library-heading") }) {
        LibraryTypeBadge(library.mediaKind, size = 44)
        Div({ classes("as-library-heading-info") }) {
            H3 { Text(library.name) }
            Span { Text(folders.summary() ?: libraryTypeOf(library.mediaKind).label) }
        }
        Div({ classes("as-library-heading-actions") }) {
            if (folders.isNotEmpty() && !isScanning) {
                Button({
                    classes("as-btn-secondary")
                    attr("aria-label", "Scan ${library.name}")
                    onClick { onRescan() }
                }) { Text("Scan") }
            }
            IconButton("bi-folder-plus", "Manage folders in ${library.name}") { onEdit() }
        }
    }
}

/** Like "8,245 files · Checked 2 hours ago", or the path as long as nothing was found. */
private fun List<FolderView>.summary(): String? {
    if (isEmpty()) return null
    if (neverScanned) return singleOrNull()?.path ?: "$size folders"
    val checkedAt = if (all { it.lastScanCompletedAt != null }) minOf { it.lastScanCompletedAt!! } else null
    return listOfNotNull(
        fileCount(sumOf { it.itemsCount }),
        checkedAt?.let { "Checked ${relativeTimeAgo(it)}" },
    ).joinToString(" · ")
}

private data class LibrarySummary(
    val items: Int = 0,
    val unknown: Int = 0,
    val folderCount: Int = 0,
)

private data class LibrariesOverview(
    val totalItems: Int,
    val totalUnknown: Int,
    val perLibrary: Map<String, LibrarySummary>,
)
