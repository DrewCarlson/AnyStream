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
import anystream.components.EmptyState
import anystream.models.Library
import anystream.models.api.LibraryFolderList
import anystream.models.backend.MediaScannerState
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

@Composable
fun LibrariesScreen() {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()

    val libraries by client.library.libraries.collectAsState()
    val libraryActivity by client.admin.libraryActivity.collectAsState()

    var refreshToken by remember { mutableStateOf(0) }

    // Refetch when user triggers a refresh, libraries change, or scanner
    // transitions between active/idle (a scan finishing emits new stats).
    val folderList by produceState<LibraryFolderList?>(
        initialValue = null,
        key1 = refreshToken,
        key2 = libraries.size,
        key3 = libraryActivity.scannerState,
    ) {
        value = runCatching { client.library.getLibraryFolderList() }.getOrNull()
        println(value)
    }

    var editing by remember { mutableStateOf<Library?>(null) }
    var creating by remember { mutableStateOf(false) }

    val stats = remember(libraries, folderList) {
        summarize(libraries, folderList)
    }

    Div {
        LibrariesHeader(
            libraryCount = libraries.size,
            totalItems = stats.totalItems,
            totalUnknown = stats.totalUnknown,
            onScanAll = {
                scope.launch {
                    libraries.forEach { runCatching { client.library.scanLibrary(it.id) } }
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
                val summary = stats.perLibrary[library.id.value] ?: LibrarySummary()
                LibraryCard(
                    library = library,
                    items = summary.items,
                    unknown = summary.unknown,
                    folderCount = summary.folderCount,
                    scanning = isLibraryScanning(summary, libraryActivity.scannerState),
                    onRescan = {
                        scope.launch {
                            runCatching { client.library.scanLibrary(library.id) }
                        }
                    },
                    onEdit = { editing = library },
                )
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
            H2(
                {
                    style {
                        fontSize(24.px)
                        marginTop(0.px)
                        marginBottom(6.px)
                        letterSpacing((-0.4).px)
                        fontWeight(600)
                    }
                },
            ) { Text("Libraries") }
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
                        append(" items indexed")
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
                        Text("· ${formatCount(totalUnknown)} unknown")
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
    items: Int,
    unknown: Int,
    folderCount: Int,
    scanning: Boolean,
    onRescan: () -> Unit,
    onEdit: () -> Unit,
) {
    val typeInfo = libraryTypeOf(library.mediaKind)
    Div(
        {
            classes("as-library-card", "border", "rounded-3", "align-items-center")
            style {
                display(DisplayStyle.Grid)
                gridTemplateColumns("auto 1fr auto")
                gap(18.px)
                padding(16.px, 20.px)
                backgroundColor(rgba(255, 255, 255, 0.03))
            }
        },
    ) {
        LibraryTypeBadge(library.mediaKind, size = 48)

        Div({ style { minWidth(0.px) } }) {
            Div(
                {
                    classes("d-flex", "align-items-center", "flex-wrap")
                    style { gap(10.px) }
                },
            ) {
                Div(
                    {
                        style {
                            fontSize(17.px)
                            fontWeight(600)
                            letterSpacing((-0.2).px)
                            lineHeight(1.2.px)
                        }
                    },
                ) { Text(library.name) }
                Span(
                    {
                        classes("as-type-tag")
                    },
                ) { Text(typeInfo.label) }
            }
            Div(
                {
                    classes("d-flex", "flex-wrap", "align-items-center")
                    style {
                        fontSize(12.px)
                        marginTop(5.px)
                        gap(14.px)
                        opacity(0.78)
                    }
                },
            ) {
                MetricSpan(label = "${formatCount(items)} items", emphasized = true)
                if (unknown > 0) {
                    MetricSpan(
                        label = "${formatCount(unknown)} unknown",
                        emphasized = true,
                        color = "#ffb347",
                    )
                }
                MetricSpan(label = "$folderCount folder${if (folderCount == 1) "" else "s"}")
                MetricSpan(label = "·", faint = true)
                if (scanning) {
                    Span(
                        {
                            style {
                                color(Color("var(--bs-primary)"))
                                fontWeight(500)
                            }
                        },
                    ) { Text("Scanning…") }
                } else {
                    Span({ style { opacity(0.55) } }) { Text("Last scan —") }
                }
            }
        }

        Div(
            {
                classes("d-flex")
                style { gap(8.px) }
            },
        ) {
            A(
                attrs = {
                    classes("as-iconbtn")
                    title(if (scanning) "Scanning" else "Rescan library")
                    onClick { onRescan() }
                },
            ) {
                I(
                    {
                        classes("bi", "bi-arrow-clockwise")
                        if (scanning) classes("as-spin")
                    },
                )
            }
            A(
                attrs = {
                    classes("as-iconbtn")
                    attr("title", "Edit folders")
                    onClick { onEdit() }
                },
            ) { I({ classes("bi", "bi-pencil") }) }
        }
    }
}

@Composable
private fun MetricSpan(
    label: String,
    emphasized: Boolean = false,
    faint: Boolean = false,
    color: String? = null,
) {
    Span(
        {
            style {
                if (emphasized) fontWeight(600)
                if (faint) opacity(0.4)
                if (color != null) color(Color(color))
            }
        },
    ) { Text(label) }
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
    val paths: List<String> = emptyList(),
)

private data class LibrariesOverview(
    val totalItems: Int,
    val totalUnknown: Int,
    val perLibrary: Map<String, LibrarySummary>,
)

private fun summarize(
    libraries: List<Library>,
    folderList: LibraryFolderList?,
): LibrariesOverview {
    val folders = folderList?.folders.orEmpty()
    val byLibrary = folders.groupBy { it.libraryId }
    val perLibrary = libraries.associate { library ->
        val libraryFolders = byLibrary[library.id.value].orEmpty()
        library.id.value to LibrarySummary(
            items = libraryFolders.sumOf { it.mediaMatchCount },
            unknown = libraryFolders.sumOf { it.unmatchedCount },
            folderCount = libraryFolders.size,
            paths = libraryFolders.map { it.path },
        )
    }
    return LibrariesOverview(
        totalItems = perLibrary.values.sumOf { it.items },
        totalUnknown = perLibrary.values.sumOf { it.unknown },
        perLibrary = perLibrary,
    )
}

private fun isLibraryScanning(
    summary: LibrarySummary,
    scannerState: MediaScannerState,
): Boolean {
    val active = scannerState as? MediaScannerState.Active ?: return false
    val scanning = active.directoryNames
    return summary.paths.any { path -> scanning.any { it.startsWith(path) || path.startsWith(it) } }
}

private fun formatCount(count: Int): String {
    if (count < 1000) return count.toString()
    return count
        .toString()
        .reversed()
        .chunked(3)
        .joinToString(",")
        .reversed()
}
