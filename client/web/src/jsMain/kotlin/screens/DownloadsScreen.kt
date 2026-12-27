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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.api.ServerDownloadsException
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.PageHeader
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.media.readBytes
import anystream.models.Permission
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadState
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.ClientStatus
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.presentation.server.AdviceReader
import anystream.presentation.server.DownloadControl
import anystream.presentation.server.ServerDownloadGroup
import anystream.presentation.server.advice
import anystream.presentation.server.control
import anystream.presentation.server.details
import anystream.presentation.server.downloadsExplanation
import anystream.presentation.server.group
import anystream.presentation.server.needsChange
import anystream.presentation.server.percentDone
import anystream.presentation.server.title
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.sections.Loaded
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.formatBytes
import anystream.screens.settings.sections.rememberLoaded
import app.softwork.routingcompose.Router
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLInputElement
import org.w3c.files.File
import kotlin.io.encoding.Base64
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

private val REFRESH_INTERVAL = 3.seconds

/** Clients can keep years of finished downloads. */
private const val FINISHED_AT_FIRST = 50

private const val SETTINGS_PAGE = "/settings/downloads"

/** Everything that the download clients of the server have. */
@Composable
fun DownloadsScreen() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val router = Router.current
    val scope = rememberCoroutineScope()
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    val reader = if (canConfigure) AdviceReader.ADMINISTRATOR else AdviceReader.USER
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
            if (downloads.value?.needsChange != true) downloads.load()
            delay(REFRESH_INTERVAL)
        }
    }
    var isAdding by remember { mutableStateOf(false) }
    var withFiles by remember { mutableStateOf<ClientDownloadInfo?>(null) }
    var toRemove by remember { mutableStateOf<ClientDownloadInfo?>(null) }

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

    Div({ classes("as-downloads-page") }) {
        val loaded = downloads.value
        PageHeader(
            "Downloads",
            actions = {
                if (loaded?.downloads?.isNotEmpty() == true) NewButton("Add download") { isAdding = true }
                if (canConfigure && loaded?.clients?.isNotEmpty() == true) {
                    IconButton("bi-gear", "Download settings", tooltipPlacement = "bottom") { router.navigate(SETTINGS_PAGE) }
                }
            },
        )
        Div({ classes("as-downloads") }) {
            val retry: () -> Unit = { scope.launch { downloads.load() } }
            val onlyClient = loaded?.clients?.singleOrNull()
            when {
                loaded == null && downloads.hasFailed -> {
                    ErrorState("Couldn't load your downloads", onRetry = retry)
                }

                loaded == null -> {
                    LoadingText()
                }

                loaded.clients.isEmpty() -> {
                    SetupSteps(canConfigure)
                }

                onlyClient?.isWorking == false -> {
                    ErrorState(onlyClient.problem.title(onlyClient.name), onlyClient.problem?.advice(onlyClient.type, reader), retry)
                }

                else -> {
                    if (downloads.hasFailed) ErrorBar("Couldn't update your downloads.", retry)
                    loaded.clients.filterNot { it.isWorking }.forEach { status ->
                        key(status.id.value) { ErrorBar(status.failureFor(reader), retry) }
                    }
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
                                onRemove = { toRemove = it },
                            )
                        }

                        loaded.clients.any { it.isWorking } -> {
                            val names = loaded.clients.filter { it.isWorking }.joinToString(" and ") { it.name }
                            EmptyState(
                                icon = "bi-download",
                                title = "No downloads yet",
                                body = "Downloads from $names appear here.",
                                action = EmptyAction("Add download", icon = "bi-plus-lg") { isAdding = true },
                            )
                        }
                    }
                }
            }
        }
    }
    if (isAdding) {
        AddDownloadDialog(
            onAdded = {
                isAdding = false
                toaster.show("Download added")
                scope.launch { downloads.load() }
            },
            onClose = { isAdding = false },
        )
    }
    // It also asks repeatedly, which must not go on after a refused login.
    withFiles
        ?.takeIf { download -> downloads.value?.clients?.any { it.id == download.clientId && it.isWorking } == true }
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
}

/** Whether nothing works until somebody changes something. Clients block the server when it repeats a wrong login. */
private val ClientDownloadsResponse.needsChange: Boolean
    get() = clients.isNotEmpty() && clients.all { it.problem?.needsChange == true }

private fun ClientDownloadsResponse.nameOf(download: ClientDownloadInfo): String? = clients.find { it.id == download.clientId }?.name

private fun ClientStatus.failureFor(reader: AdviceReader): String =
    listOfNotNull("${problem.title(name)}.", problem?.advice(type, reader)).joinToString(" ")

/** Takes the place of the downloads until there is a client. */
@Composable
private fun SetupSteps(canConfigure: Boolean) {
    if (!canConfigure) {
        EmptyState("bi-download", "Downloads aren't set up yet", "Ask a server administrator to connect a download client.")
        return
    }
    val client = LocalAnyStreamClient.current
    // The page only gets those that are on. Without an answer, nothing is known and nothing is marked.
    val clients = rememberLoaded { client.serverDownloads.getClients() }
    val hasClient = clients.value?.isNotEmpty() == true
    Div({ classes("as-empty-state") }) {
        BiIcon("bi-download")
        H2 { Text("Set up downloads") }
        Ol({ classes("as-download-steps") }) {
            SetupStep("Install a download client: qBittorrent for torrents, SABnzbd for Usenet, or both.", isDone = hasClient)
            SetupStep("Add it in the settings with its address and login.", isDone = hasClient)
            SetupStep(
                if (hasClient) {
                    "Turn it on, and test it to check that this server finds the downloaded files."
                } else {
                    "Test it there to check that this server finds the downloaded files."
                },
                isDone = false,
            )
        }
        CardLink(SETTINGS_PAGE, { classes("as-btn-primary") }) {
            Text(if (hasClient) "Open download settings" else "Add a download client")
        }
    }
}

@Composable
private fun SetupStep(
    text: String,
    isDone: Boolean,
) {
    Li({ if (isDone) classes("is-done") }) {
        Text(text)
        if (isDone) {
            BiIcon("bi-check-circle-fill")
            Span({ classes("visually-hidden") }) { Text("Done") }
        }
    }
}

@Composable
private fun AddDownloadDialog(
    onAdded: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var file by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    val canAdd = !isWorking && (file != null || link.isNotBlank())

    fun add() {
        if (!canAdd) return
        isWorking = true
        error = null
        val chosen = file
        scope.launch {
            try {
                if (chosen == null) {
                    client.serverDownloads.addLink(link.trim())
                } else {
                    client.serverDownloads.addFile(chosen.name, Base64.encode(chosen.readBytes()))
                }
                onAdded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.downloadsExplanation()
            } finally {
                isWorking = false
            }
        }
    }

    Dialog("Add download", onClose) {
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                add()
            }
        }) {
            val chosen = file
            if (chosen == null) {
                Label(null, { classes("as-dialog-field") }) {
                    Text("Magnet link or address")
                    TextInput(link) {
                        classes("form-control")
                        placeholder("magnet:?xt=urn:btih:…")
                        attr("autocapitalize", "off")
                        attr("autocomplete", "off")
                        attr("spellcheck", "false")
                        onInput {
                            link = it.value
                            error = null
                        }
                    }
                }
                FileButton { chosenFile ->
                    val isTooLarge = chosenFile.size.toDouble() > MAX_DOWNLOAD_FILE_BYTES
                    file = chosenFile.takeIf { !isTooLarge }
                    error = if (isTooLarge) "${ClientDownloadsProblem.FILE_TOO_LARGE.title()}." else null
                }
            } else {
                Div({ classes("as-setting-row") }) {
                    BiIcon("bi-file-earmark")
                    Div({ classes("as-setting-text") }) { Text(chosen.name) }
                    IconButton("bi-x-lg", "Remove file", isEnabled = !isWorking) {
                        file = null
                        error = null
                    }
                }
            }
            error?.let { DialogError(it) }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(onClose)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (!canAdd) disabled()
                }) { Text(if (isWorking) "Adding…" else "Add") }
            }
        }
    }
}

@Composable
private fun FileButton(onChoose: (File) -> Unit) {
    var input by remember { mutableStateOf<HTMLInputElement?>(null) }
    Input(InputType.File) {
        classes("d-none")
        attr("accept", ".torrent,.nzb")
        attr("aria-label", "Torrent or NZB file")
        ref {
            input = it
            onDispose { input = null }
        }
        onChange { event ->
            event.target.files
                ?.item(0)
                ?.let(onChoose)
            // The same file can be chosen again.
            event.target.value = ""
        }
    }
    Button({
        classes("as-btn-secondary", "mt-3")
        type(ButtonType.Button)
        onClick { input?.click() }
    }) {
        BiIcon("bi-file-earmark-arrow-up")
        Text("Choose torrent or NZB file")
    }
}

@Composable
private fun DownloadFilesDialog(
    download: ClientDownloadInfo,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val files = rememberLoaded(REFRESH_INTERVAL) { client.serverDownloads.getFiles(download.clientId, download.id) }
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
    val speed = response.clients.sumOf { it.bytesPerSecond }
    val uploadSpeed = response.clients.sumOf { it.uploadBytesPerSecond }
    val summary = listOfNotNull(
        when {
            speed > 0 -> "Downloading at ${formatBytes(speed)}/s"
            response.downloads.none { it.group == ServerDownloadGroup.ACTIVE } -> "Nothing is downloading"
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
    onRemove: (ClientDownloadInfo) -> Unit,
) {
    val clients = response.clients.associateBy { it.id }
    val groups = response.downloads.groupBy { it.group }
    var showsAll by remember { mutableStateOf(false) }
    ServerDownloadGroup.entries.forEach { group ->
        val downloads = groups[group] ?: return@forEach
        val shown = when {
            group != ServerDownloadGroup.COMPLETE -> downloads
            showsAll -> downloads.sortedByDescending { it.addedAt }
            else -> downloads.sortedByDescending { it.addedAt }.take(FINISHED_AT_FIRST)
        }
        key(group) {
            SettingsGroup(group.label) {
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
        val remove = ContextMenuItem.action("Remove", icon = "bi-trash", danger = true, onClick = onRemove)
        Div({ classes("as-setting-actions") }) {
            when (control) {
                DownloadControl.PAUSE -> IconButton("bi-pause-fill", "Pause ${download.name}", tooltip = "Pause") { onPause() }
                DownloadControl.RESUME -> IconButton("bi-play-fill", "Resume ${download.name}", tooltip = "Resume") { onResume() }
                null -> Unit
            }
            OverflowMenu(listOf(listOf(files), listOf(remove)), label = "More options for ${download.name}", tooltip = "More options")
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
