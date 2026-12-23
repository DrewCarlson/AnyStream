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
import anystream.components.media.count
import anystream.components.media.describeVersion
import anystream.components.media.fileSize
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
import anystream.screens.CancelButton
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.SelectRow
import anystream.screens.settings.sections.rememberLoaded
import anystream.state.Selection
import anystream.state.SelectionOf
import anystream.util.relativeTimeAgo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H4
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private const val PAGE_SIZE = 25
private const val FAILED_HINT =
    "Their disk may be read-only or disconnected, they changed in the meantime, or another file in the library leads to them."

private enum class StorageView(
    val label: String,
) {
    LARGEST("Largest"),
    VERSIONS("Several versions"),
    UNWATCHED("Not watched lately"),
}

private val UNWATCHED_DAYS = listOf(90 to "3 months", 180 to "6 months", 365 to "1 year", 730 to "2 years")

/** One page of a list, only one of both is filled. */
private class StoragePage(
    val titles: List<StorageTitle> = emptyList(),
    val versions: List<StorageVersions> = emptyList(),
    val total: Int,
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
    var asked by remember { mutableStateOf<List<StorageFile>?>(null) }
    var isRemoving by remember { mutableStateOf(false) }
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

    /** Asks about exact files, a title can have others than when the page was loaded. */
    fun ask() {
        if (isRemoving) return
        val versions = loaded.value
            ?.versions
            .orEmpty()
            .flatMap { it.files }
            .filter { it.mediaLink.id in files.ids }
            .map { StorageFile(it.mediaLink) }
        if (versions.isNotEmpty()) {
            asked = versions
            return
        }
        scope.launch {
            try {
                asked = client.storage.files(titles.ids.toList(), libraryId).ifEmpty { null }
                if (asked == null) loaded.load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("The files could not be loaded.", ToastLevel.Error)
            }
        }
    }

    fun remove(
        removed: List<StorageFile>,
        deleteFiles: Boolean,
    ) {
        val body = StorageRemovalBody(removed, deleteFiles)
        val verb = if (deleteFiles) "delete" else "remove"
        asked = null
        if (isRemoving) return
        isRemoving = true
        scope.launch {
            try {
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
        }
    }

    asked?.let { files -> RemovalDialog(files, onRemove = { remove(files, it) }, onClose = { asked = null }) }
    SettingsGroup("Movies and shows") {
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
                description = "By anybody, and nothing was added to them since then",
                options = UNWATCHED_DAYS,
                selected = unwatchedDays,
                isEnabled = !isRemoving,
            ) { show { unwatchedDays = it } }
        }
        LoadingState(loaded, "The titles could not be loaded.")
        val shown = loaded.value ?: return@SettingsGroup
        if (shown.total == 0) {
            P({ classes("as-setting-hint", "mt-3") }) {
                Text(if (view == StorageView.VERSIONS) "Every title has only one file" else "There is nothing here")
            }
        }
        Ul({
            classes("list-unstyled")
            attr("aria-label", view.label)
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
        H4({ classes("as-setting-label") }) { CardLink("/media/${title.id.value}", {}) { Text(title.label) } }
        Ul({
            classes("list-unstyled")
            attr("aria-label", "Files of ${title.label}")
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
    Li({ classes("as-setting-row", "as-storage-row") }) {
        RowCheckbox(path, file.mediaLink.id, selection)
        Div({ classes("as-setting-text") }) {
            Div { Text(file.mediaLink.describeVersion(file.streams)) }
            Div({ classes("as-setting-hint") }) { Text(path) }
        }
        if (isDuplicate) Span({ classes("as-list-tag") }) { Text("Duplicate") }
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

@Composable
private fun RemovalDialog(
    files: List<StorageFile>,
    onRemove: (deleteFiles: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    var deleteFiles by remember { mutableStateOf(false) }
    Dialog("Remove ${count(files.size, "video")}?", onClose) {
        P { Text("${files.sumOf { it.sizeBytes }.fileSize()}. Playback positions are lost, unless there is another version.") }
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
                Text("Delete the files from the disk")
            }
        }
        P({ classes("as-setting-hint", "mt-2") }) {
            Text(
                if (deleteFiles) {
                    "The videos and the subtitles named after them are deleted for good. This can't be undone."
                } else {
                    "The files stay on the disk and come back with the next scan."
                },
            )
        }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                if (deleteFiles) classes("as-btn-secondary", "text-danger") else classes("as-btn-primary")
                type(ButtonType.Button)
                onClick { onRemove(deleteFiles) }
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
