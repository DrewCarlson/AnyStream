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
import androidx.compose.runtime.rememberCoroutineScope
import anystream.LocalAnyStreamClient
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.media.count
import anystream.components.media.fileSize
import anystream.models.PreparedVersionState
import anystream.models.api.StorageDisk
import anystream.models.api.StorageFiles
import anystream.models.api.StorageLibrary
import anystream.models.api.StorageOverview
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.settings.sections.SettingsRow
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** What takes space on the server, for those who manage the libraries. */
@Composable
internal fun StorageScreen() {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val loaded = rememberLoaded { client.storage.overview() }
    LoadingState(loaded, "The storage could not be loaded.")
    loaded.value?.let { overview ->
        SettingsGroup("Disks") { DiskList(overview) }
        SettingsGroup("Libraries", hint = "Sizes are those of the last scan") { LibrarySizes(overview.libraries) }
    }
    StorageTitleList(onRemoved = { scope.launch { loaded.load() } })
    loaded.value?.let { overview ->
        SettingsGroup("Made by the server", hint = "Your own files stay when you delete these") {
            ServerFiles(overview) { loaded.load() }
        }
    }
}

@Composable
private fun DiskList(overview: StorageOverview) {
    Ul({ classes("list-unstyled") }) {
        overview.disks.forEach { disk -> DiskRow(disk, overview.libraries) }
    }
}

@Composable
private fun DiskRow(
    disk: StorageDisk,
    libraries: List<StorageLibrary>,
) {
    val total = disk.totalBytes
    val free = disk.freeBytes
    val names = libraries.filter { library -> disk.folders.any { it.libraryId == library.id } }.map { it.name }
    val title = (names + listOfNotNull("Files of the server".takeIf { disk.hasServerFiles })).joinToString()
    Li({ classes("as-setting-row") }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(title) }
            if (total == null || free == null) {
                Div({ classes("as-setting-problem") }) { Text("Can't be read, check whether the disk is connected") }
            } else {
                Div({ classes("as-setting-hint") }) { Text("${free.fileSize()} free of ${total.fileSize()}") }
                SizeBar(total - free, total)
            }
            disk.folders.forEach { folder ->
                Div({ classes("as-setting-hint") }) { Text("${folder.path} · ${folder.sizeBytes.fileSize()}") }
            }
        }
    }
}

@Composable
private fun LibrarySizes(libraries: List<StorageLibrary>) {
    val largest = libraries.maxOfOrNull { it.sizeBytes } ?: 0
    libraries.forEach { library ->
        Div({ classes("as-stats-row") }) {
            Div({ classes("as-stats-label") }) {
                Text(library.name)
                Div({ classes("as-setting-hint") }) { Text(count(library.files, "file")) }
            }
            SizeBar(library.sizeBytes, largest)
            Div({ classes("as-stats-value") }) { Text(library.sizeBytes.fileSize()) }
        }
    }
}

/** The numbers are next to it as text. */
@Composable
private fun SizeBar(
    part: Long,
    whole: Long,
) {
    val share = if (whole > 0) (part * 100.0 / whole).coerceIn(0.0, 100.0) else 0.0
    Div({
        classes("as-stats-bar", "as-storage-bar")
        attr("aria-hidden", "true")
    }) { Div({ style { width(share.percent) } }) }
}

@Composable
private fun ServerFiles(
    overview: StorageOverview,
    reload: suspend () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    fun delete(
        question: String,
        request: suspend () -> Unit,
    ) {
        if (!window.confirm(question)) return
        scope.launch {
            try {
                request()
                toaster.show("The files are being deleted", ToastLevel.Success)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("The files could not be deleted", ToastLevel.Error)
            }
            reload()
        }
    }
    Ul({ classes("list-unstyled") }) {
        ServerFilesRow("Prepared versions", "Converted before somebody watches them", overview.preparedVersions) {
            delete("Delete all prepared versions? The originals stay.") {
                client.preparedVersions.deleteAll(PreparedVersionState.READY)
            }
        }
        ServerFilesRow("Downloads", "Converted for devices, until they have them or for 7 days", overview.downloads) {
            delete("Delete all converted downloads? Devices that still wait for one get it later.") { client.storage.deleteDownloads() }
        }
        ServerFilesRow(
            title = "Pictures for seeking",
            description = if (overview.arePreviewsEnabled) {
                "Made for every video. To delete them, turn them off in all server settings first."
            } else {
                "Turned off, no new ones are made"
            },
            files = overview.previews,
            canDelete = !overview.arePreviewsEnabled,
        ) {
            delete("Delete the pictures for seeking of all videos?") { client.storage.deletePreviews() }
        }
    }
}

@Composable
private fun ServerFilesRow(
    title: String,
    description: String,
    files: StorageFiles,
    canDelete: Boolean = true,
    onDelete: () -> Unit,
) {
    val size = if (files.files == 0) "None" else "${files.sizeBytes.fileSize()} · ${count(files.files, "file")}"
    SettingsRow(title, listOf(size, description)) {
        if (canDelete && files.files > 0) SettingsButton("Delete", "Delete all: $title", isDangerous = true, onClick = onDelete)
    }
}
