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
import anystream.commands.CommandAcceptance
import anystream.components.LocalToaster
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.show
import anystream.components.submit
import anystream.models.Library
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

@Composable
fun LibrariesScreen(onOpenTasks: (anystream.models.api.OperationSummaryView) -> Unit = {}) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    val libraries by client.library.libraries.collectAsState()

    val activity = anystream.screens.admin.rememberActivityState(client)
    val router = app.softwork.routingcompose.Router.current
    var refreshToken by remember { mutableStateOf(0) }
    LaunchedEffect(refreshToken, libraries.size) { client.activityStore.invalidate() }

    var editing by remember { mutableStateOf<Library?>(null) }
    var creating by remember { mutableStateOf(false) }

    if (activity.loading && activity.foldersByLibrary.isEmpty()) {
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
        P { Text("Could not load library status.") }
        Button({
            classes("as-btn-secondary")
            onClick { scope.launch { activity.refresh(client) } }
        }) { Text("Retry") }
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
            onNewLibrary = { creating = true },
        )

        Div(
            {
                style {
                    marginTop(22.px)
                    display(DisplayStyle.Flex)
                    flexDirection(FlexDirection.Column)
                    gap(12.px)
                }
            },
        ) {
            libraries.forEach { library ->
                Div({ classes("as-library-entry") }) {
                    val summary = stats.perLibrary[library.id.value] ?: LibrarySummary()
                    LibraryCard(
                        library = library,
                        folderCount = summary.folderCount,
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
                    val folders = activity.foldersByLibrary
                        .firstOrNull { it.libraryId == library.id }
                        ?.folders
                        .orEmpty()
                    anystream.components.activity.LibraryReadiness(folders)
                    MissingFiles(
                        library = library,
                        refreshKey = folders.map { it.lastScanCompletedAt },
                        onRemoved = { refreshToken += 1 },
                    )
                    Div({ classes("as-library-folder-list") }) {
                        if (folders.isEmpty()) P { Text("Use Manage folders to add a folder.") }
                        folders.forEach { folder ->
                            anystream.components.activity.FolderCard(
                                folder,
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
                                        folder.activeOperation?.let { operation ->
                                            try {
                                                client.activity.cancelOperation(operation.rootJobId)
                                                toaster.show("Cancellation requested", ToastLevel.Info, folder.path)
                                                client.activityStore.invalidate()
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                toaster.show(
                                                    "Couldn't request cancellation",
                                                    ToastLevel.Error,
                                                    "Check the folder status and try again.",
                                                )
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
            if (libraries.isEmpty()) {
                EmptyState()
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

    if (creating) {
        NewLibraryModal(onClose = { creating = false })
    }
}

@Composable
private fun LibrariesHeader(
    libraryCount: Int,
    totalItems: Int,
    totalUnknown: Int,
    onScanAll: () -> Unit,
    onNewLibrary: () -> Unit,
) {
    Div(
        {
            classes("d-flex", "align-items-end", "flex-wrap")
            style {
                gap(20.px)
                marginBottom(6.px)
            }
        },
    ) {
        Div({ classes("flex-grow-1") }) {
            Div(
                {
                    style {
                        fontSize(13.px)
                        opacity(0.55)
                    }
                },
            ) {
                val libraryString = remember(libraryCount, totalItems) {
                    buildString {
                        append(libraryCount)
                        append(" ")
                        if (libraryCount == 1) {
                            append("library · ")
                        } else {
                            append("libraries · ")
                        }
                        append(" ")
                        append(formatCount(totalItems))
                        append(" ready")
                    }
                }
                Text(libraryString)
                if (totalUnknown > 0) {
                    Span(
                        {
                            style {
                                color(Color("#ffb347"))
                                marginLeft(6.px)
                            }
                        },
                    ) {
                        Text("· ${formatCount(totalUnknown)} need attention")
                    }
                }
            }
        }
        Div(
            {
                classes("d-flex")
                style { gap(10.px) }
            },
        ) {
            Button(
                attrs = {
                    classes("as-btn-secondary", "d-inline-flex", "align-items-center")
                    style { gap(8.px) }
                    onClick { onScanAll() }
                },
            ) {
                I({ classes("bi", "bi-arrow-clockwise") })
                Text("Scan all libraries")
            }
            Button(
                attrs = {
                    classes("as-btn-primary", "d-inline-flex", "align-items-center")
                    style { gap(8.px) }
                    onClick { onNewLibrary() }
                },
            ) {
                I({ classes("bi", "bi-plus-lg") })
                Text("New library")
            }
        }
    }
}

@Composable
private fun LibraryCard(
    library: Library,
    folderCount: Int,
    onRescan: () -> Unit,
    onEdit: () -> Unit,
) {
    Div({ classes("as-library-heading") }) {
        LibraryTypeBadge(library.mediaKind, size = 44)
        Div({ classes("as-library-heading-info") }) {
            H3 { Text(library.name) }
            Span { Text("${libraryTypeOf(library.mediaKind).label} · $folderCount folder${if (folderCount == 1) "" else "s"}") }
        }
        Div({ classes("as-library-heading-actions") }) {
            Button({
                classes("as-iconbtn")
                title("Scan library")
                onClick { onRescan() }
            }) {
                I({ classes("bi", "bi-arrow-clockwise") })
            }
            Button({
                classes("as-iconbtn")
                title("Manage folders")
                onClick { onEdit() }
            }) {
                I({ classes("bi", "bi-pencil") })
            }
        }
    }
}

@Composable
private fun EmptyState() {
    Div(
        {
            classes("text-center", "border", "rounded-3")
            style {
                padding(40.px)
                fontSize(13.px)
                opacity(0.55)
            }
        },
    ) { Text("No libraries yet. Click \"New library\" to create one.") }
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

private fun formatCount(count: Int): String =
    count
        .toString()
        .reversed()
        .chunked(3)
        .joinToString(",")
        .reversed()
