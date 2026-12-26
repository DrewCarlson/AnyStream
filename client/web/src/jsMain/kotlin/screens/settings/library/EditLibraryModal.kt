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
import anystream.client.util.CursorPage
import anystream.client.util.message
import anystream.client.util.skippedFilesLabel
import anystream.commands.CommandAcceptance
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.activity.rememberActivityPager
import anystream.components.media.count
import anystream.components.show
import anystream.components.submit
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.MediaKind
import anystream.models.api.FolderListView
import anystream.models.api.FolderView
import anystream.models.api.LibraryNfoOptions
import anystream.screens.settings.SettingsToggleRow
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration.Companion.seconds

private val FOLDER_CHANGE_TIME = 2.seconds

@Composable
fun EditLibraryModal(
    library: Library,
    onClosed: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val folders = rememberLoaded { client.library.getDirectories(library.id) }
    val overview by rememberActivityPager<FolderListView, Unit>("folders") { CursorPage(listOf(client.activity.listFolders()), null) }
        .state
        .collectAsState()
    val folderViews = overview.items
        .firstOrNull()
        ?.libraries
        ?.firstOrNull { it.libraryId == library.id }
        ?.folders
    val snapshot by client.activityStatus.snapshot.collectAsState()
    var removed by remember { mutableStateOf(emptySet<DirectoryId>()) }
    val directories = folders.value?.filter { it.id !in removed }
    var pickerOpen by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val typeInfo = libraryTypeOf(library.mediaKind)
    val lookUp = rememberLookUpDetails(library.mediaKind)
    val isNew = directories?.isEmpty() == true
    var looksUpNew by remember { mutableStateOf(true) }

    // Another change of the folders, or the scan of a new one that has just started.
    val knownFolders = folderViews?.map { it.directoryId }?.toSet()
    LaunchedEffect(knownFolders) { if (knownFolders != null && folders.value != null) folders.load() }

    /** The server adds and removes folders in the background, which takes a moment. */
    suspend fun reloadFolders() {
        folders.load()
        delay(FOLDER_CHANGE_TIME)
        folders.load()
        client.activityStore.invalidate(library.id)
    }

    suspend fun saveLookUp(isOn: Boolean) {
        runCatching { lookUp?.save(isOn) }
            .onFailure { toaster.show("Couldn't change this option. Try again.", ToastLevel.Error) }
    }

    LibraryModal(
        title = library.name,
        subtitle = listOfNotNull(typeInfo.label, directories?.let { count(it.size, "folder") }).joinToString(" · "),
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

        LoadingState(folders, "Couldn't load the folders.")
        if (directories != null) {
            DirectoriesPanel(
                directories = directories,
                folders = folderViews.orEmpty().associateBy { it.directoryId },
                emptyMessage = "No folders yet",
                onRemove = { dir ->
                    val question = "Remove ${dir.filePath} from ${library.name}? " +
                        "Its titles will disappear from AnyStream, but your files won't be deleted."
                    if (window.confirm(question)) {
                        scope.launch {
                            val isRemoved = toaster.submit(CommandAction.RemoveFolder, dir.filePath) {
                                client.library.removeDirectory(dir.id)
                            }
                            if (isRemoved) removed += dir.id
                            reloadFolders()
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
            if (folderViews != null) libraryScan(library.id, folderViews, snapshot)?.let { ScanProgress(it) }
        }

        if (library.mediaKind == MediaKind.MOVIE || library.mediaKind == MediaKind.TV) NfoOption(library)
        if (lookUp != null) {
            var isSaving by remember { mutableStateOf(false) }
            SectionLabel("Details", topMargin = 22)
            LookUpOption(lookUp, isOn = lookUp.isOn == true, isEnabled = !isSaving) { isOn ->
                isSaving = true
                scope.launch {
                    saveLookUp(isOn)
                    isSaving = false
                }
            }
        }
    }

    if (pickerOpen) {
        LibraryFolderPicker(
            title = "Add folder to ${library.name}",
            excluded = directories.orEmpty().map { it.filePath },
            onCancel = { pickerOpen = false },
            onSelect = { path ->
                scope.launch {
                    if (isNew && lookUp?.isOn != null) saveLookUp(looksUpNew)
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
                    pickerOpen = false
                    // It can be one that was removed before.
                    removed = emptySet()
                    reloadFolders()
                }
            },
            options = {
                if (isNew && lookUp != null) LookUpOption(lookUp, isOn = looksUpNew) { looksUpNew = it }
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
        description = "Saves metadata next to your media so other media apps can read it. " +
            "Files from other apps are never changed.",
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

@Composable
private fun DirectoriesPanel(
    directories: List<Directory>,
    folders: Map<DirectoryId, FolderView>,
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
                    folder = folders[directory.id],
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
    folder: FolderView?,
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
        }) {
            Text(directory.filePath)
            folder?.let { skippedFilesLabel(it.skippedTypes) }?.let { Div({ classes("as-folder-skipped") }) { Text(it) } }
        }
        // Until the first scan is done there is nothing to count.
        if (folder?.lastScanCompletedAt != null) {
            StatChip(
                icon = "bi-check-lg",
                label = "${formatCount(folder.readyCount)} ready",
                toneClass = "good",
            )
            if (folder.unmatchedCount > 0) {
                StatChip("bi-question-diamond", "${formatCount(folder.unmatchedCount)} not recognized", "warn")
            }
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
