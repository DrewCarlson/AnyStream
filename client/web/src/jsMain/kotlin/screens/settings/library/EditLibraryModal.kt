/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
import anystream.models.Directory
import anystream.models.Library
import anystream.models.api.AddLibraryFolderResponse
import anystream.models.api.LibraryFolderList
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

@Composable
fun EditLibraryModal(
    library: Library,
    onClosed: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val libraryActivity by client.admin.libraryActivity.collectAsState()
    var refreshToken by remember { mutableStateOf(0) }
    val directories by produceState<List<Directory>>(emptyList(), library.id, refreshToken) {
        value = try {
            client.library.getDirectories(library.id)
        } catch (t: Throwable) {
            emptyList()
        }
    }
    // Stats are keyed by path. A folder path can only belong to one library,
    // so no secondary libraryId filter is needed.
    val folderStats by produceState(
        initialValue = emptyMap<String, FolderStats>(),
        key1 = refreshToken,
        key2 = libraryActivity.scannerState,
    ) {
        value = runCatching {
            client.library
                .getLibraryFolderList()
                .folders
                .associateBy(LibraryFolderList.RootFolder::path) {
                    FolderStats(it.mediaMatchCount, it.unmatchedCount)
                }
        }.getOrDefault(emptyMap())
    }
    var pickerOpen by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val typeInfo = libraryTypeOf(library.mediaKind)

    LibraryModal(
        title = "Edit library",
        subtitle = "${typeInfo.label} · ${directories.size} folder${if (directories.size == 1) "" else "s"}",
        onClose = onClosed,
        icon = { LibraryTypeBadge(library.mediaKind, size = 40) },
        footer = {
            SecondaryButton("Close") { onClosed() }
        },
    ) {
        SectionLabel("Library name")
        Input(InputType.Text) {
            value(library.name)
            classes("as-text-input")
            disabled()
            title("Renaming libraries is not supported yet")
        }
        Div({
            style {
                fontSize(11.px)
                opacity(0.55)
                marginTop(6.px)
            }
        }) { Text("Renaming is not available yet.") }

        Div({
            classes("d-flex", "align-items-center", "justify-content-between")
            style {
                marginTop(22.px)
                marginBottom(10.px)
            }
        }) {
            SectionLabelInline("Folders")
            AddFolderButton { pickerOpen = true }
        }

        if (errorMessage != null) {
            Div({
                classes("rounded-3", "border")
                style {
                    padding(10.px, 14.px)
                    marginBottom(10.px)
                    fontSize(12.px)
                    background("color-mix(in oklab, #ff6b6b 14%, transparent)")
                    color(Color("#ff9c9c"))
                }
            }) { Text(errorMessage!!) }
        }

        DirectoriesPanel(
            directories = directories,
            stats = folderStats,
            emptyMessage = "No folders yet. Click \"Add folder\" to browse the server.",
            onRemove = { dir ->
                scope.launch {
                    runCatching { client.library.removeDirectory(dir.id) }
                    refreshToken += 1
                }
            },
            onScan = { dir ->
                scope.launch {
                    runCatching { client.library.scanDirectory(dir.id, refreshMetadata = true) }
                }
            },
        )
    }

    if (pickerOpen) {
        LibraryFolderPicker(
            title = "Add folder to ${library.name}",
            excluded = directories.map { it.filePath },
            onCancel = { pickerOpen = false },
            onSelect = { path ->
                scope.launch {
                    val response = runCatching {
                        client.library.addLibraryFolder(library.id, path)
                    }.getOrNull()
                    errorMessage = when (response) {
                        is AddLibraryFolderResponse.Success -> {
                            null
                        }

                        is AddLibraryFolderResponse.LibraryFolderExists -> {
                            "Folder is already in a library."
                        }

                        is AddLibraryFolderResponse.LibraryDoesNotExists -> {
                            "Library no longer exists."
                        }

                        is AddLibraryFolderResponse.FileError -> {
                            "File error — exists=${response.exists} isDirectory=${response.isDirectory}"
                        }

                        is AddLibraryFolderResponse.DatabaseError -> {
                            "Database error while adding folder."
                        }

                        is AddLibraryFolderResponse.RequestError -> {
                            "Invalid request."
                        }

                        null -> {
                            "Failed to add folder."
                        }
                    }
                    refreshToken += 1
                    pickerOpen = false
                }
            },
        )
    }
}

private data class FolderStats(
    val added: Int,
    val unknown: Int,
)

@Composable
private fun DirectoriesPanel(
    directories: List<Directory>,
    stats: Map<String, FolderStats>,
    emptyMessage: String,
    onRemove: (Directory) -> Unit,
    onScan: (Directory) -> Unit,
) {
    Div({
        classes("border", "rounded-3", "overflow-hidden")
        style { minHeight(60.px) }
    }) {
        if (directories.isEmpty()) {
            Div({
                classes("text-center")
                style {
                    padding(28.px)
                    fontSize(13.px)
                    opacity(0.55)
                }
            }) { Text(emptyMessage) }
        } else {
            directories.forEachIndexed { index, directory ->
                DirectoryRow(
                    directory = directory,
                    stats = stats[directory.filePath],
                    showDivider = index < directories.size - 1,
                    onRemove = { onRemove(directory) },
                    onScan = { onScan(directory) },
                )
            }
        }
    }
}

@Composable
private fun DirectoryRow(
    directory: Directory,
    stats: FolderStats?,
    showDivider: Boolean,
    onRemove: () -> Unit,
    onScan: () -> Unit,
) {
    Div({
        classes("d-flex", "align-items-center", "flex-wrap")
        if (showDivider) classes("border-bottom")
        style {
            padding(13.px, 16.px)
            gap(14.px)
            fontSize(13.px)
        }
    }) {
        I({
            classes("bi", "bi-folder")
            style { opacity(0.55) }
        })
        Div({
            classes("flex-grow-1")
            style {
                fontSize(12.px)
                fontFamily("var(--bs-font-monospace)")
                property("word-break", "break-all")
            }
        }) { Text(directory.filePath) }
        if (stats != null) {
            StatChip(
                icon = "bi-check-lg",
                label = "${formatCount(stats.added)} added",
                toneClass = "good",
            )
            StatChip(
                icon = "bi-question-diamond",
                label = "${stats.unknown} unknown",
                toneClass = if (stats.unknown > 0) "warn" else "muted",
            )
        }
        A(attrs = {
            classes("as-iconbtn")
            attr("title", "Rescan")
            onClick { onScan() }
        }) { I({ classes("bi", "bi-arrow-clockwise") }) }
        A(attrs = {
            classes("as-iconbtn")
            attr("title", "Remove folder")
            onClick { onRemove() }
        }) { I({ classes("bi", "bi-trash") }) }
    }
}

@Composable
private fun StatChip(
    icon: String,
    label: String,
    toneClass: String,
) {
    Span({
        classes("as-stat-chip", toneClass)
    }) {
        I({ classes("bi", icon) })
        Text(label)
    }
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
