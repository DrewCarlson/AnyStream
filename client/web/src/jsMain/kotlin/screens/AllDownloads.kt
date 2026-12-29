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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.api.ServerDownloadsException
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.activity.Disclosure
import anystream.models.AcquisitionId
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadState
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.presentation.downloads.formatBytes
import anystream.presentation.server.AdviceReader
import anystream.presentation.server.DownloadControl
import anystream.presentation.server.ServerDownloadGroup
import anystream.presentation.server.advice
import anystream.presentation.server.control
import anystream.presentation.server.details
import anystream.presentation.server.downloadsExplanation
import anystream.presentation.server.group
import anystream.presentation.server.percentDone
import anystream.presentation.server.title
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.sections.Loaded
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.math.roundToInt

/** Clients can keep years of finished downloads. */
private const val FINISHED_AT_FIRST = 50

/** Everything that the download clients have, also what wasn't added here. */
@Composable
internal fun AllDownloads(
    /** The downloads that are already for a title. */
    titled: Set<AcquisitionId>,
    canConfigure: Boolean,
    reader: AdviceReader,
    onImported: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val downloads = remember(client) {
        Loaded {
            try {
                client.serverDownloads.getDownloads()
            } catch (e: ServerDownloadsException) {
                if (e.problem == ClientDownloadsProblem.NOT_CONFIGURED) ClientDownloadsResponse() else throw e
            }
        }
    }
    LaunchedEffect(downloads) {
        while (true) {
            if (downloads.value?.clients?.needsChange != true) downloads.load()
            delay(DOWNLOADS_REFRESH_INTERVAL)
        }
    }
    var withFiles by remember { mutableStateOf<ClientDownloadInfo?>(null) }
    var toRemove by remember { mutableStateOf<ClientDownloadInfo?>(null) }
    var toImport by remember { mutableStateOf<ClientDownloadInfo?>(null) }

    fun change(
        failure: String,
        download: ClientDownloadInfo,
        request: suspend () -> Unit,
    ) {
        scope.launch {
            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val name = downloads.value?.nameOf(download)
                toaster.show(failure, ToastLevel.Error, if (name == null) e.downloadsExplanation() else e.downloadsExplanation(name))
            }
            downloads.load()
        }
    }

    val loaded = downloads.value
    val retry: () -> Unit = { scope.launch { downloads.load() } }
    val onlyClient = loaded?.clients?.singleOrNull()
    when {
        loaded == null && downloads.hasFailed -> {
            ErrorState("Couldn't load the downloads", onRetry = retry)
        }

        loaded == null -> {
            LoadingText()
        }

        onlyClient?.isWorking == false -> {
            ErrorState(onlyClient.problem.title(onlyClient.name), onlyClient.problem?.advice(onlyClient.type, reader), retry)
            if (canConfigure) DownloadSettingsLink()
        }

        else -> {
            if (downloads.hasFailed) ErrorBar("Couldn't update the downloads.", retry)
            ClientFailures(loaded.clients, reader, canConfigure, retry)
            when {
                loaded.downloads.isNotEmpty() -> {
                    DownloadSummary(loaded, canSeeStorage = canConfigure)
                    DownloadList(
                        response = loaded,
                        onPause = {
                            change("Couldn't pause the download", it) { client.serverDownloads.pause(it.clientId, it.id) }
                        },
                        onResume = {
                            change("Couldn't resume the download", it) { client.serverDownloads.resume(it.clientId, it.id) }
                        },
                        onShowFiles = { withFiles = it },
                        canImport = { it.acquisitionId !in titled },
                        onImport = { toImport = it },
                        onRemove = { toRemove = it },
                    )
                }

                loaded.clients.any { it.isWorking } -> {
                    val names = loaded.clients.filter { it.isWorking }.joinToString(" and ") { it.name }
                    EmptyState("bi-download", "No downloads", "Everything in $names appears here, also what was added there.")
                }
            }
        }
    }
    // It also asks repeatedly, which must not go on after a refused login.
    withFiles
        ?.takeIf { download -> loaded?.clients?.any { it.id == download.clientId && it.isWorking } == true }
        ?.let { download -> DownloadFilesDialog(download) { withFiles = null } }
    toRemove?.let { download ->
        RemoveDownloadDialog(
            download = download,
            onRemove = { withFilesToo ->
                toRemove = null
                change("Couldn't remove the download", download) {
                    client.serverDownloads.remove(download.clientId, download.id, withFilesToo)
                }
            },
            onClose = { toRemove = null },
        )
    }
    toImport?.let { download ->
        ImportDownloadDialog(
            download = download,
            canConfigure = canConfigure,
            onImported = {
                toImport = null
                onImported()
                scope.launch { downloads.load() }
            },
            onClose = { toImport = null },
        )
    }
}

private fun ClientDownloadsResponse.nameOf(download: ClientDownloadInfo): String? = clients.find { it.id == download.clientId }?.name

@Composable
private fun DownloadFilesDialog(
    download: ClientDownloadInfo,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val files = rememberLoaded(DOWNLOADS_REFRESH_INTERVAL) { client.serverDownloads.getFiles(download.clientId, download.id) }
    Dialog("Files", onClose) {
        LoadingState(files, "Couldn't load the files.")
        val shown = files.value
        if (shown != null) {
            if (shown.isEmpty()) P { Text("The file list isn't available.") }
            Ul({
                classes("list-unstyled", "as-storage-paths")
                attr("tabindex", "0")
                attr("aria-label", "Files in ${download.name}")
            }) {
                shown.forEach { file ->
                    key(file.index) {
                        Li {
                            Text(file.path)
                            Div({ classes("as-setting-hint") }) {
                                val progress = when {
                                    !file.isWanted -> "Not downloaded"
                                    file.sizeBytes <= 0 -> null
                                    else -> "${((file.sizeBytes - file.leftBytes) * 100.0 / file.sizeBytes).roundToInt().coerceIn(0, 100)}%"
                                }
                                Text(listOfNotNull(formatBytes(file.sizeBytes), progress).joinToString(" · "))
                            }
                        }
                    }
                }
            }
        }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { onClose() }
            }) { Text("Close") }
        }
    }
}

@Composable
private fun RemoveDownloadDialog(
    download: ClientDownloadInfo,
    onRemove: (withFiles: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var withFiles by remember { mutableStateOf(false) }
    Dialog("Remove download?", onClose) {
        P({ classes("text-break") }) { Text(download.name) }
        Label(null, { classes("d-flex", "gap-2") }) {
            CheckboxInput(checked = withFiles) {
                classes("form-check-input")
                onChange { withFiles = it.value }
            }
            Text("Also delete the files from disk")
        }
        P({ classes("as-setting-hint", "mt-2") }) {
            Text(
                if (withFiles) {
                    "The downloaded files will be permanently deleted. This can't be undone."
                } else {
                    "Files that were already downloaded stay on the server."
                },
            )
        }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                if (withFiles) classes("as-btn-secondary", "text-danger") else classes("as-btn-primary")
                type(ButtonType.Button)
                onClick { onRemove(withFiles) }
            }) { Text(if (withFiles) "Delete files" else "Remove") }
        }
    }
}

/** How fast it is, and the free space for those who may know it. */
@Composable
private fun DownloadSummary(
    response: ClientDownloadsResponse,
    canSeeStorage: Boolean,
) {
    val client = LocalAnyStreamClient.current
    val freeBytes by produceState<Long?>(null, canSeeStorage) {
        if (!canSeeStorage) return@produceState
        value = try {
            client.admin
                .getServerStats()
                .storage.availableBytes
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }
    val downloads = response.downloads.filter { it.isOfServer }
    val speed = downloads.sumOf { it.bytesPerSecond }
    val uploadSpeed = downloads.sumOf { it.uploadBytesPerSecond }
    val summary = listOfNotNull(
        when {
            speed > 0 -> "Downloading at ${formatBytes(speed)}/s"
            downloads.none { it.group == ServerDownloadGroup.ACTIVE } -> "Nothing is downloading"
            else -> null
        },
        if (uploadSpeed > 0) "Uploading at ${formatBytes(uploadSpeed)}/s" else null,
        freeBytes?.takeIf { it > 0 }?.let { "${formatBytes(it)} free on the server" },
    )
    if (summary.isNotEmpty()) P({ classes("as-setting-hint", "mb-4") }) { Text(summary.joinToString(" · ")) }
}

@Composable
private fun DownloadList(
    response: ClientDownloadsResponse,
    onPause: (ClientDownloadInfo) -> Unit,
    onResume: (ClientDownloadInfo) -> Unit,
    onShowFiles: (ClientDownloadInfo) -> Unit,
    canImport: (ClientDownloadInfo) -> Boolean,
    onImport: (ClientDownloadInfo) -> Unit,
    onRemove: (ClientDownloadInfo) -> Unit,
) {
    val clients = response.clients.associateBy { it.id }
    val (own, others) = response.downloads.partition { it.isOfServer }
    val groups = own.groupBy { it.group }

    @Composable
    fun Rows(
        downloads: List<ClientDownloadInfo>,
        isCutOff: Boolean,
    ) {
        var showsAll by remember { mutableStateOf(false) }
        val shown = if (isCutOff && !showsAll) downloads.take(FINISHED_AT_FIRST) else downloads
        Ul({ classes("list-unstyled") }) {
            shown.forEach { download ->
                key(download.clientId.value, download.id) {
                    val status = clients[download.clientId]
                    DownloadRow(
                        download = download,
                        clientName = status?.name.takeIf { clients.size > 1 },
                        control = download.control.takeIf { status?.canPause != false },
                        onPause = { onPause(download) },
                        onResume = { onResume(download) },
                        onShowFiles = { onShowFiles(download) },
                        onImport = { onImport(download) }.takeIf { canImport(download) },
                        onRemove = { onRemove(download) },
                    )
                }
            }
        }
        if (shown.size < downloads.size) {
            Button({
                classes("as-btn-ghost")
                type(ButtonType.Button)
                onClick { showsAll = true }
            }) { Text("Show all ${downloads.size}") }
        }
    }

    ServerDownloadGroup.entries.forEach { group ->
        val downloads = groups[group] ?: return@forEach
        val isComplete = group == ServerDownloadGroup.COMPLETE
        key(group) {
            SettingsGroup(group.label) {
                Rows(if (isComplete) downloads.sortedByDescending { it.addedAt } else downloads, isCutOff = isComplete)
            }
        }
    }
    if (others.isNotEmpty()) {
        key("others") {
            Disclosure("Other downloads (${others.size})") {
                val newestFirst = compareBy<ClientDownloadInfo> { it.group }.thenByDescending { it.addedAt }
                Rows(others.sortedWith(newestFirst), isCutOff = true)
            }
        }
    }
}

@Composable
private fun DownloadRow(
    download: ClientDownloadInfo,
    clientName: String?,
    control: DownloadControl?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onShowFiles: () -> Unit,
    onImport: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    val hasProblem = download.group == ServerDownloadGroup.PROBLEM
    val progress = download.percentDone?.takeIf { it > 0 && !hasProblem }
    Li({ classes("as-setting-row", "as-download") }) {
        BiIcon(download.icon)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(download.name) }
            Div({ classes(if (hasProblem) "as-setting-problem" else "as-setting-hint") }) {
                Text(download.details(clientName, ::formatBytes).joinToString(" · "))
            }
            download.message?.takeIf { it.isNotBlank() }?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
            if (progress != null) {
                Div({
                    classes("as-download-progress")
                    attr("aria-hidden", "true")
                }) { Div({ style { width(progress.percent) } }) }
            }
        }
        val files = ContextMenuItem.action("Show files", icon = "bi-files", onClick = onShowFiles)
        val importing = onImport?.let { ContextMenuItem.action("Import into your library", icon = "bi-collection-play", onClick = it) }
        val remove = ContextMenuItem.action("Remove", icon = "bi-trash", danger = true, onClick = onRemove)
        Div({ classes("as-setting-actions") }) {
            when (control) {
                DownloadControl.PAUSE -> IconButton("bi-pause-fill", "Pause ${download.name}", tooltip = "Pause") { onPause() }
                DownloadControl.RESUME -> IconButton("bi-play-fill", "Resume ${download.name}", tooltip = "Resume") { onResume() }
                null -> Unit
            }
            OverflowMenu(
                groups = listOf(listOfNotNull(importing, files), listOf(remove)),
                label = "More options for ${download.name}",
                tooltip = "More options",
            )
        }
    }
}

private val ClientDownloadInfo.icon: String
    get() = when (state) {
        ClientDownloadState.DOWNLOADING -> "bi-arrow-down-circle"
        ClientDownloadState.LOADING_METADATA, ClientDownloadState.STALLED -> "bi-search"
        ClientDownloadState.CHECKING, ClientDownloadState.VERIFYING -> "bi-arrow-repeat"
        ClientDownloadState.EXTRACTING -> "bi-file-earmark-zip"
        ClientDownloadState.MOVING -> "bi-folder-symlink"
        ClientDownloadState.QUEUED, ClientDownloadState.WAITING_FOR_START -> "bi-clock"
        ClientDownloadState.PAUSED -> "bi-pause-circle"
        ClientDownloadState.SEEDING -> "bi-arrow-up-circle"
        ClientDownloadState.FINISHED -> "bi-check-circle"
        ClientDownloadState.FAILED, ClientDownloadState.FILES_MISSING -> "bi-exclamation-triangle"
        ClientDownloadState.UNKNOWN, null -> "bi-question-circle"
    }
