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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.media.count
import anystream.components.media.fileSize
import anystream.components.settings.QuestionFrame
import anystream.models.PreparedVersionState
import anystream.models.api.StorageDisk
import anystream.models.api.StorageFiles
import anystream.models.api.StorageLibrary
import anystream.models.api.StorageOverview
import anystream.presentation.server.ServerFilesKind
import anystream.screens.settings.LocalSettings
import anystream.screens.settings.navigateTo
import anystream.screens.settings.overview.PageGroup
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.settings.sections.SettingsRow
import anystream.screens.settings.sections.rememberLoaded
import anystream.screens.settings.settingsAddress
import app.softwork.routingcompose.Router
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
    LoadingState(loaded, "Couldn't load the storage details.")
    loaded.value?.let { overview ->
        PageGroup("Disks") { DiskList(overview) }
        PageGroup("Libraries", hint = "Sizes are from the last scan") { LibrarySizes(overview.libraries) }
    }
    StorageTitleList(onRemoved = { scope.launch { loaded.load() } })
    loaded.value?.let { overview ->
        PageGroup("Generated files", hint = "Deleting these doesn't affect your media files") {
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
    val title = (names + listOfNotNull("Server files".takeIf { disk.hasServerFiles })).joinToString()
    Li({ classes("as-setting-row") }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(title) }
            if (total == null || free == null) {
                Div({ classes("as-setting-problem") }) { Text("Can't read this disk. Check that it's connected.") }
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
    var asked by remember { mutableStateOf<ServerFilesKind?>(null) }

    fun delete(kind: ServerFilesKind) {
        asked = null
        scope.launch {
            try {
                when (kind) {
                    ServerFilesKind.PREPARED_VERSIONS -> client.preparedVersions.deleteAll(PreparedVersionState.READY)
                    ServerFilesKind.DOWNLOADS -> client.storage.deleteDownloads()
                    ServerFilesKind.PREVIEWS -> client.storage.deletePreviews()
                }
                toaster.show("Deleting the files…", ToastLevel.Success)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't delete the files", ToastLevel.Error)
            }
            reload()
        }
    }
    asked?.let { kind ->
        QuestionFrame(
            title = "Delete all ${kind.title.lowercase()}?",
            text = kind.consequence,
            confirm = "Delete",
            onConfirm = { delete(kind) },
            onDismiss = { asked = null },
        )
    }
    Ul({ classes("list-unstyled") }) {
        ServerFilesRow(
            kind = ServerFilesKind.PREPARED_VERSIONS,
            description = "Transcoded ahead of time for faster playback",
            files = overview.preparedVersions,
            setting = "prepared.max_gb",
        ) { asked = it }
        ServerFilesRow(
            kind = ServerFilesKind.DOWNLOADS,
            description = "Kept until they are saved, for up to 7 days",
            files = overview.downloads,
            setting = "downloads.max_gb",
        ) { asked = it }
        ServerFilesRow(
            kind = ServerFilesKind.PREVIEWS,
            description = if (overview.arePreviewsEnabled) {
                "Shown while seeking. To delete them, turn them off first."
            } else {
                "Turned off, so no new ones are created"
            },
            files = overview.previews,
            setting = "previews.enabled",
            canDelete = !overview.arePreviewsEnabled,
        ) { asked = it }
    }
}

/** @param setting decides about them, for those who can change it. */
@Composable
private fun ServerFilesRow(
    kind: ServerFilesKind,
    description: String,
    files: StorageFiles,
    setting: String,
    canDelete: Boolean = true,
    onDelete: (ServerFilesKind) -> Unit,
) {
    val router = Router.current
    val size = if (files.files == 0) "None" else "${files.sizeBytes.fileSize()} · ${count(files.files, "file")}"
    val place = LocalSettings.current?.findPlace(setting)
    SettingsRow(kind.title, listOf(size, description)) {
        if (canDelete && files.files > 0) SettingsButton("Delete", "Delete all: ${kind.title}", isDangerous = true) { onDelete(kind) }
        if (place != null) {
            IconButton("bi-sliders", "Change the setting: ${kind.title}") {
                router.navigateTo(settingsAddress(place.pageId, setting))
            }
        }
    }
}
