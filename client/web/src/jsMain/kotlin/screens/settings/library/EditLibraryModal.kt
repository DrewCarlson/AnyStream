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
import anystream.client.util.CommandAction
import anystream.client.util.message
import anystream.commands.CommandAcceptance
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.show
import anystream.components.submit
import anystream.models.Directory
import anystream.models.Library
import anystream.models.MediaKind
import anystream.models.api.LibraryFolderList
import anystream.models.api.LibraryNfoOptions
import anystream.screens.settings.SettingsToggleRow
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration.Companion.seconds

@Composable
fun EditLibraryModal(
    library: Library,
    onClosed: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var refreshToken by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(5.seconds)
            refreshToken += 1
        }
    }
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
        title = library.name,
        subtitle = "${typeInfo.label} · ${directories.size} folder${if (directories.size == 1) "" else "s"}",
        onClose = onClosed,
        icon = { LibraryTypeBadge(library.mediaKind, size = 40) },
        footer = {
            SecondaryButton("Close") { onClosed() }
        },
    ) {
        Div({
            classes("d-flex", "align-items-center", "justify-content-between")
            style { marginBottom(10.px) }
        }) {
            SectionLabelInline("Folders")
            AddFolderButton { pickerOpen = true }
        }

        if (errorMessage != null) {
            Div({
                classes("as-setting-problem", "mb-2")
                attr("role", "alert")
            }) { Text(errorMessage!!) }
        }

        DirectoriesPanel(
            directories = directories,
            stats = folderStats,
            emptyMessage = "No folders yet",
            onRemove = { dir ->
                val question = "Remove ${dir.filePath} from ${library.name}? " +
                    "Its titles disappear from AnyStream, but your files stay where they are."
                if (window.confirm(question)) {
                    scope.launch {
                        toaster.submit(CommandAction.RemoveFolder, dir.filePath) { client.library.removeDirectory(dir.id) }
                        refreshToken += 1
                    }
                }
            },
            onScan = { dir ->
                scope.launch {
                    toaster.submit(
                        CommandAction.Scan,
                        dir.filePath,
                        ToastAction("View folder status", "/settings/library/folders/${dir.id.value}"),
                    ) { client.library.scanDirectory(dir.id) }
                }
            },
        )

        if (library.mediaKind == MediaKind.MOVIE || library.mediaKind == MediaKind.TV) NfoOption(library)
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
                        is CommandAcceptance.Accepted,
                        is CommandAcceptance.Coalesced,
                        is CommandAcceptance.Replaced,
                        -> {
                            toaster.show(response, CommandAction.Scan, path)
                            null
                        }

                        is CommandAcceptance.Rejected -> {
                            toaster.show(response, CommandAction.Scan, path)
                            response.reason.message()
                        }

                        null -> {
                            toaster.show("Couldn't add the folder. Check its location and try again.", ToastLevel.Error)
                            "Couldn't add the folder. Check its location and try again."
                        }
                    }
                    refreshToken += 1
                    pickerOpen = false
                }
            },
        )
    }
}

@Composable
private fun NfoOption(library: Library) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var writesFiles by remember(library.id) { mutableStateOf<Boolean?>(null) }
    var isSaving by remember(library.id) { mutableStateOf(false) }
    LaunchedEffect(library.id) {
        writesFiles = runCatching { client.library.getNfoOptions(library.id).writesFiles }.getOrNull()
    }

    SectionLabel("Other apps", topMargin = 22)
    SettingsToggleRow(
        label = "Write NFO files",
        description = "Saves details next to the media, so that apps like Kodi and Jellyfin can read them. " +
            "Files that other apps wrote are never changed.",
        checked = writesFiles == true,
        isEnabled = writesFiles != null && !isSaving,
        onCheckedChange = { isOn ->
            isSaving = true
            scope.launch {
                runCatching { client.library.setNfoOptions(library.id, LibraryNfoOptions(isOn)) }
                    .onSuccess { writesFiles = isOn }
                    .onFailure { toaster.show("Couldn't change this option. Try again.", ToastLevel.Error) }
                isSaving = false
            }
        },
    )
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
                label = "${formatCount(stats.added)} ready",
                toneClass = "good",
            )
            if (stats.unknown > 0) StatChip("bi-question-diamond", "${formatCount(stats.unknown)} not recognized", "warn")
        }
        IconButton("bi-arrow-clockwise", "Scan ${directory.filePath}") { onScan() }
        IconButton("bi-trash", "Remove ${directory.filePath}") { onRemove() }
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
