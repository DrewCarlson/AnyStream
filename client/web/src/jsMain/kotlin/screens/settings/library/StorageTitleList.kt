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
package anystream.screens.settings.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.Chips
import anystream.components.ChoiceChip
import anystream.components.Dialog
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.Pagination
import anystream.components.focusPage
import anystream.components.media.DOWNLOAD_FILE
import anystream.components.media.count
import anystream.components.media.describeVersion
import anystream.components.media.fileSize
import anystream.components.media.rememberFileDownload
import anystream.components.settings.focusInPlace
import anystream.components.settings.hasLostFocus
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.StorageFile
import anystream.models.api.StorageRemovalBody
import anystream.models.api.StorageTitle
import anystream.models.api.StorageVersion
import anystream.models.api.StorageVersions
import anystream.models.filename
import anystream.models.isDisc
import anystream.screens.CancelButton
import anystream.screens.settings.overview.PageGroup
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.SelectRow
import anystream.screens.settings.sections.rememberLoaded
import anystream.state.Selection
import anystream.state.SelectionOf
import anystream.util.relativeTimeAgo
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLElement

private const val PAGE_SIZE = 25
private const val FAILED_HINT =
    "The disk may be read-only or disconnected, the files may have changed, or another file in the library may link to them."

private enum class StorageView(
    val label: String,
) {
    LARGEST("Largest"),
    VERSIONS("Multiple versions"),
    UNWATCHED("Not watched recently"),
}

private val UNWATCHED_DAYS = listOf(90 to "3 months", 180 to "6 months", 365 to "1 year", 730 to "2 years")

/** One page of a list, only one of both is filled. */
private class StoragePage(
    val titles: List<StorageTitle> = emptyList(),
    val versions: List<StorageVersions> = emptyList(),
    val total: Int,
)

/** What a person is asked about. It has its own titles, as the selection can change while the files are loaded. */
private class AskedRemoval(
    val files: List<StorageFile>,
    /** Titles that have no file left. */
    val emptied: List<MetadataId>,
)

/** The movies and shows that take the most space, with what can be done about it. */
@Composable
internal fun StorageTitleList(onRemoved: () -> Unit) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val allLibraries by client.library.libraries.collectAsState()
    var view by remember { mutableStateOf(StorageView.LARGEST) }
    var libraryId by remember { mutableStateOf<LibraryId?>(null) }
    var unwatchedDays by remember { mutableIntStateOf(365) }
    var page by remember { mutableIntStateOf(1) }
    var asked by remember { mutableStateOf<AskedRemoval?>(null) }
    var asking by remember { mutableStateOf<Job?>(null) }
    var isRemoving by remember { mutableStateOf(false) }
    var list by remember { mutableStateOf<HTMLElement?>(null) }
    var removals by remember { mutableIntStateOf(0) }
    LaunchedEffect(removals) {
        // The buttons for the selection are gone with it, and a closed dialog moves the focus to the heading then.
        if (removals > 0 && (hasLostFocus || document.activeElement?.tagName == "H1")) list?.focusInPlace() ?: focusPage()
    }
    val titles = remember { Selection() }
    val files = remember { SelectionOf<MediaLinkId>() }

    /** Starts at the first page of another list. */
    fun show(change: () -> Unit = {}) {
        page = 1
        titles.clear()
        files.clear()
        change()
    }

    val loaded = key(view, libraryId, unwatchedDays, page) {
        val offset = (page - 1) * PAGE_SIZE
        val shownView = view
        val library = libraryId
        val days = unwatchedDays.takeIf { view == StorageView.UNWATCHED }
        rememberLoaded {
            if (shownView == StorageView.VERSIONS) {
                client.storage.versions(library, offset, PAGE_SIZE).run { StoragePage(versions = this.titles, total = total) }
            } else {
                client.storage.titles(library, days, offset, PAGE_SIZE).run { StoragePage(titles = this.titles, total = total) }
            }
        }
    }

    /** Asks about exact files, a title can have others than when the page was loaded. Only the last question is asked. */
    fun ask() {
        if (isRemoving) return
        asking?.cancel()
        val shown = loaded.value?.versions.orEmpty()
        val versions = shown.flatMap { it.files }.filter { it.mediaLink.id in files.ids }.map { StorageFile(it.mediaLink) }
        if (versions.isNotEmpty()) {
            val removed = versions.map { it.id }.toSet()
            asked = AskedRemoval(versions, shown.filter { title -> title.files.all { it.mediaLink.id in removed } }.map { it.id })
            return
        }
        val chosen = titles.ids.toList()
        val library = libraryId
        asking = scope.launch {
            try {
                val found = client.storage.files(chosen, library)
                if (found.isEmpty()) {
                    loaded.load()
                } else {
                    asked = AskedRemoval(found, chosen)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't load the files.", ToastLevel.Error)
            }
        }
    }

    fun remove(
        removed: List<StorageFile>,
        deleteFiles: Boolean,
        unmonitored: List<MetadataId>,
    ) {
        val body = StorageRemovalBody(removed, deleteFiles)
        val verb = if (deleteFiles) "delete" else "remove"
        asked = null
        if (isRemoving) return
        isRemoving = true
        scope.launch {
            try {
                // Before the files are gone, so that nothing is downloaded in between.
                if (unmonitored.isNotEmpty()) client.stopMonitoring(unmonitored)
                val result = client.storage.remove(body)
                if (result.removedFiles > 0) {
                    toaster.show(
                        "${if (deleteFiles) "Deleted" else "Removed"} ${count(result.removedFiles, "video")}",
                        ToastLevel.Success,
                    )
                }
                if (result.failedFiles > 0) {
                    toaster.show(
                        "Couldn't $verb ${count(result.failedFiles, "video")}",
                        ToastLevel.Error,
                        FAILED_HINT.takeIf { deleteFiles },
                    )
                }
                show()
                onRemoved()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't $verb ${count(removed.size, "video")}", ToastLevel.Error)
            } finally {
                isRemoving = false
            }
            loaded.load()
            removals++
        }
    }

    asked?.let { question ->
        RemovalDialog(
            files = question.files,
            emptied = question.emptied,
            onRemove = { deleteFiles, unmonitored -> remove(question.files, deleteFiles, unmonitored) },
            onClose = { asked = null },
        )
    }
    PageGroup("Movies and shows") {
        Chips("List") {
            StorageView.entries.forEach { ChoiceChip(it.label, it == view) { show { view = it } } }
        }
        SelectRow(
            label = "Library",
            description = null,
            options = listOf(null to "All") +
                allLibraries.filter { it.mediaKind == MediaKind.MOVIE || it.mediaKind == MediaKind.TV }.map { it.id to it.name },
            selected = libraryId,
            isEnabled = !isRemoving,
        ) { show { libraryId = it } }
        if (view == StorageView.UNWATCHED) {
            SelectRow(
                label = "Not watched for",
                description = "By any user, with nothing added since",
                options = UNWATCHED_DAYS,
                selected = unwatchedDays,
                isEnabled = !isRemoving,
            ) { show { unwatchedDays = it } }
        }
        LoadingState(loaded, "Couldn't load the titles.")
        val shown = loaded.value ?: return@PageGroup
        if (shown.total == 0) {
            P({ classes("as-setting-hint", "mt-3") }) {
                Text(if (view == StorageView.VERSIONS) "No titles have multiple versions" else "No titles found")
            }
        }
        Ul({
            classes("list-unstyled")
            attr("aria-label", view.label)
            attr("tabindex", "-1")
            ref {
                list = it
                onDispose { list = null }
            }
        }) {
            shown.titles.forEach { title ->
                key(title.id.value) { TitleRow(title, titles, isLastWatchedShown = view == StorageView.UNWATCHED) }
            }
            shown.versions.forEach { title -> key(title.id.value) { VersionsRow(title, files) } }
        }
        Pagination(page, PAGE_SIZE, shown.total) { show { page = it } }
        val order = shown.versions.flatMap { title -> title.files.map { it.mediaLink.id } }
        if (view == StorageView.VERSIONS) {
            RemovalBar(files, order, !isRemoving) { ask() }
        } else {
            RemovalBar(titles, shown.titles.map { it.id }, !isRemoving) { ask() }
        }
    }
}

@Composable
private fun TitleRow(
    title: StorageTitle,
    selection: SelectionOf<MetadataId>,
    isLastWatchedShown: Boolean,
) {
    Li({ classes("as-setting-row", "as-storage-row") }) {
        RowCheckbox(title.title, title.id, selection)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { CardLink("/media/${title.id.value}", {}) { Text(title.title) } }
            val watched = when (val time = title.lastWatchedAt) {
                null -> "Never watched"
                else -> "Watched ${relativeTimeAgo(time.toEpochMilliseconds())}"
            }
            Div({ classes("as-setting-hint") }) {
                Text(listOfNotNull(count(title.files, "video"), watched.takeIf { isLastWatchedShown }).joinToString(" · "))
            }
        }
        Span { Text(title.sizeBytes.fileSize()) }
    }
}

@Composable
private fun VersionsRow(
    title: StorageVersions,
    selection: SelectionOf<MediaLinkId>,
) {
    Li({ classes("as-storage-versions") }) {
        H3({ classes("as-setting-label") }) { CardLink("/media/${title.id.value}", {}) { Text(title.label) } }
        Ul({
            classes("list-unstyled")
            attr("aria-label", "Files for ${title.label}")
        }) {
            title.files.forEach { file ->
                key(file.mediaLink.id.value) { VersionRow(file, title.isDuplicate(file), selection) }
            }
        }
    }
}

@Composable
private fun VersionRow(
    file: StorageVersion,
    isDuplicate: Boolean,
    selection: SelectionOf<MediaLinkId>,
) {
    val path = file.mediaLink.filePath.orEmpty()
    val onDownload = rememberFileDownload().takeUnless { file.mediaLink.isDisc }
    Li({ classes("as-setting-row", "as-storage-row") }) {
        RowCheckbox(path, file.mediaLink.id, selection)
        Div({ classes("as-setting-text") }) {
            Div { Text(file.mediaLink.describeVersion(file.streams)) }
            Div({ classes("as-setting-hint") }) { Text(path) }
        }
        if (isDuplicate) Span({ classes("as-list-tag") }) { Text("Duplicate") }
        onDownload?.let { download ->
            IconButton("bi-download", "Download ${file.mediaLink.filename}", tooltip = DOWNLOAD_FILE) { download(file.mediaLink.id) }
        }
    }
}

@Composable
private fun <T : Any> RowCheckbox(
    label: String,
    id: T,
    selection: SelectionOf<T>,
) {
    CheckboxInput(checked = id in selection.ids) {
        classes("form-check-input")
        attr("aria-label", "Select $label")
        onChange { selection.toggle(id) }
    }
}

@Composable
private fun <T : Any> RemovalBar(
    selection: SelectionOf<T>,
    order: List<T>,
    isEnabled: Boolean,
    onRemove: () -> Unit,
) {
    if (!selection.isActive) return
    Div({
        classes("as-selection-bar", "as-storage-selection")
        attr("role", "toolbar")
        attr("aria-label", "Selected files")
    }) {
        IconButton("bi-x-lg", "End selection") { selection.clear() }
        Span({
            classes("as-selection-count")
            attr("role", "status")
        }) { Text("${selection.ids.size} selected") }
        if (!selection.ids.containsAll(order)) {
            Button({
                classes("as-btn-ghost")
                type(ButtonType.Button)
                onClick { selection.selectAll(order) }
            }) { Text("Select this page") }
        }
        Div({ classes("as-selection-actions") }) {
            IconButton("bi-trash", "Remove from library", isEnabled = isEnabled) { onRemove() }
        }
    }
}

/** @param emptied titles that have no file left. */
@Composable
private fun RemovalDialog(
    files: List<StorageFile>,
    emptied: List<MetadataId>,
    onRemove: (deleteFiles: Boolean, unmonitored: List<MetadataId>) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    var deleteFiles by remember { mutableStateOf(false) }
    var stopsMonitoring by remember { mutableStateOf(true) }
    val canDownload = Permission.check(Permission.ManageTorrents, permissions.orEmpty())
    val monitored = rememberLoaded { if (canDownload) client.findMonitored(emptied) else null }.value
    val isChecking = deleteFiles && canDownload && monitored == null
    Dialog("Remove ${count(files.size, "video")}?", onClose) {
        P { Text("${files.sumOf { it.sizeBytes }.fileSize()}. Playback positions will be lost unless there's another version.") }
        Ul({
            classes("list-unstyled", "as-setting-hint", "as-storage-paths")
            attr("tabindex", "0")
            attr("aria-label", "Files")
        }) { files.forEach { file -> Li { Text(file.path) } } }
        if (Permission.check(Permission.ConfigureSystem, permissions.orEmpty())) {
            Label(null, { classes("d-flex", "gap-2") }) {
                CheckboxInput(checked = deleteFiles) {
                    classes("form-check-input")
                    onChange { deleteFiles = it.value }
                }
                Text("Also delete the files from disk")
            }
        }
        P({ classes("as-setting-hint", "mt-2") }) {
            Text(
                if (deleteFiles) {
                    "The videos and their subtitle files will be permanently deleted. This can't be undone."
                } else {
                    "The files stay on disk and will be added again by the next scan."
                },
            )
        }
        // Files that stay come back with the next scan.
        if (isChecking) {
            P({
                classes("as-setting-hint", "mt-2")
                attr("role", "status")
            }) { Text("Checking what is monitored\u2026") }
        }
        if (deleteFiles && monitored != null) {
            if (monitored.ids.isNotEmpty()) {
                Label(null, { classes("d-flex", "gap-2") }) {
                    CheckboxInput(checked = stopsMonitoring) {
                        classes("form-check-input")
                        onChange { stopsMonitoring = it.value }
                    }
                    Text("Stop monitoring" + if (monitored.ids.size > 1 && !monitored.hasFailed) " ${monitored.ids.size} titles" else "")
                }
                if (monitored.hasFailed) {
                    P({ classes("as-setting-hint", "mt-2") }) { Text("Couldn't check whether all of them are monitored.") }
                }
            }
            monitored.managedBy?.let { P({ classes("as-setting-hint", "mt-2") }) { Text("$it may download it again.") } }
        }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                if (deleteFiles) classes("as-btn-secondary", "text-danger") else classes("as-btn-primary")
                type(ButtonType.Button)
                if (isChecking) disabled()
                onClick {
                    onRemove(
                        deleteFiles,
                        monitored
                            ?.ids
                            .orEmpty()
                            .takeIf { deleteFiles && stopsMonitoring }
                            .orEmpty(),
                    )
                }
            }) { Text(if (deleteFiles) "Delete files" else "Remove") }
        }
    }
}

/** Like "The Pitt · S1 E2 · Pilot". */
private val StorageVersions.label: String
    get() {
        val number = listOfNotNull(season?.let { "S$it" }, episode?.let { "E$it" }).joinToString(" ").ifEmpty { null }
        return if (showTitle == null) title else listOfNotNull(showTitle, number, title).joinToString(" · ")
    }

/** Copies have the same size to the byte, which other versions hardly ever have. */
internal fun StorageVersions.isDuplicate(file: StorageVersion): Boolean {
    val size = file.mediaLink.sizeBytes?.takeIf { it > 0 } ?: return false
    return files.any { it.mediaLink.id != file.mediaLink.id && it.mediaLink.sizeBytes == size }
}
