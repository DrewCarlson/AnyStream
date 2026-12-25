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
import anystream.client.api.TorrentException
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
import anystream.models.Permission
import anystream.models.api.TorrentProblem
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.sections.Loaded
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.formatBytes
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput
import org.jetbrains.compose.web.dom.Ul
import qbittorrent.models.Torrent
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

private val REFRESH_INTERVAL = 3.seconds

private const val CHECK_CONNECTION = "Check your connection and try again."

/** Either the [torrents] or why qBittorrent doesn't tell them. */
private class Downloads(
    val torrents: List<Torrent> = emptyList(),
    val problem: TorrentProblem? = null,
)

/** What the torrent client of the server downloads. */
@Composable
fun DownloadsScreen() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val downloads = remember(client) {
        Loaded {
            try {
                Downloads(client.torrents.getTorrents())
            } catch (e: TorrentException) {
                Downloads(problem = e.problem)
            }
        }
    }
    LaunchedEffect(downloads) {
        while (true) {
            if (downloads.value?.problem?.needsChange != true) downloads.load()
            delay(REFRESH_INTERVAL)
        }
    }
    var isAdding by remember { mutableStateOf(false) }
    var withFiles by remember { mutableStateOf<Torrent?>(null) }
    var toRemove by remember { mutableStateOf<Torrent?>(null) }

    fun change(
        failure: String,
        request: suspend () -> Unit,
    ) {
        scope.launch {
            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toaster.show(failure, ToastLevel.Error, e.explanation)
            }
            downloads.load()
        }
    }

    Div({ classes("as-downloads-page") }) {
        val loaded = downloads.value
        val problem = loaded?.problem
        val torrents = loaded?.torrents.orEmpty()
        PageHeader(
            "Downloads",
            actions = { if (torrents.isNotEmpty()) NewButton("Add download") { isAdding = true } },
        )
        Div({ classes("as-downloads") }) {
            val retry: () -> Unit = { scope.launch { downloads.load() } }
            when {
                loaded == null && downloads.hasFailed -> {
                    ErrorState("The downloads couldn't be loaded", onRetry = retry)
                }

                loaded == null -> {
                    LoadingText()
                }

                problem == TorrentProblem.NOT_CONFIGURED -> {
                    EmptyState("bi-download", "No torrent client is set up", problem.explanation)
                }

                problem != null -> {
                    ErrorState(problem.title, problem.explanation, retry)
                }

                torrents.isEmpty() -> {
                    if (downloads.hasFailed) ErrorBar("The downloads couldn't be updated.", retry)
                    EmptyState(
                        icon = "bi-download",
                        title = "No downloads",
                        body = "What qBittorrent downloads on your server appears here.",
                        action = EmptyAction("Add download", icon = "bi-plus-lg") { isAdding = true },
                    )
                }

                else -> {
                    if (downloads.hasFailed) ErrorBar("The downloads couldn't be updated.", retry)
                    DownloadSummary(torrents)
                    DownloadList(
                        torrents = torrents,
                        onPause = { change("The download couldn't be paused") { client.torrents.pauseTorrent(it.hash) } },
                        onResume = { change("The download couldn't be resumed") { client.torrents.resumeTorrent(it.hash) } },
                        onShowFiles = { withFiles = it },
                        onRemove = { toRemove = it },
                    )
                }
            }
        }
    }
    if (isAdding) {
        AddDownloadDialog(
            onAdded = {
                isAdding = false
                toaster.show("The download was added")
                scope.launch { downloads.load() }
            },
            onClose = { isAdding = false },
        )
    }
    // It also asks repeatedly, which must not go on after a refused login.
    withFiles?.takeIf { downloads.value?.problem == null }?.let { torrent -> DownloadFilesDialog(torrent) { withFiles = null } }
    toRemove?.let { torrent ->
        RemoveDownloadDialog(
            torrent = torrent,
            onRemove = { deleteFiles ->
                toRemove = null
                change("The download couldn't be removed") { client.torrents.deleteTorrent(torrent.hash, deleteFiles) }
            },
            onClose = { toRemove = null },
        )
    }
}

/** Whether it stays until somebody changes something. qBittorrent blocks the server when it repeats a wrong login. */
private val TorrentProblem.needsChange: Boolean
    get() = this == TorrentProblem.NOT_CONFIGURED || this == TorrentProblem.LOGIN_REFUSED

private val TorrentProblem.title: String
    get() = when (this) {
        TorrentProblem.NOT_CONFIGURED -> "No torrent client is set up"
        TorrentProblem.UNREACHABLE -> "qBittorrent can't be reached"
        TorrentProblem.LOGIN_REFUSED -> "qBittorrent refused the login"
        TorrentProblem.UNEXPECTED_ANSWER -> "qBittorrent didn't answer as expected"
        TorrentProblem.INVALID_MAGNET_LINK -> "This isn't a magnet link"
        TorrentProblem.ALREADY_ADDED -> "This download was already added"
        TorrentProblem.NOT_FOUND -> "This download doesn't exist anymore"
    }

/** What to do about it, null when [title] says it all. */
private val TorrentProblem.explanation: String?
    get() = when (this) {
        TorrentProblem.NOT_CONFIGURED -> {
            "Add the address and login of qBittorrent to the configuration of the server to manage its downloads here."
        }

        TorrentProblem.UNREACHABLE -> {
            "Check that it is running, and its address in the configuration of the server."
        }

        TorrentProblem.LOGIN_REFUSED -> {
            "Check the user name and password in the configuration of the server. " +
                "After several failed logins qBittorrent blocks the server for a while."
        }

        TorrentProblem.UNEXPECTED_ANSWER -> {
            "Version 5.0 or newer is needed. Also check its address in the configuration of the server."
        }

        TorrentProblem.INVALID_MAGNET_LINK,
        TorrentProblem.ALREADY_ADDED,
        TorrentProblem.NOT_FOUND,
        -> {
            null
        }
    }

private val Throwable.explanation: String
    get() = (this as? TorrentException)?.problem?.title?.let { "$it." } ?: CHECK_CONNECTION

@Composable
private fun AddDownloadDialog(
    onAdded: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isWorking by remember { mutableStateOf(false) }

    fun add() {
        if (isWorking || url.isBlank()) return
        isWorking = true
        error = null
        scope.launch {
            try {
                client.torrents.addTorrent(url.trim())
                onAdded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.explanation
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
            Label(null, { classes("as-dialog-field") }) {
                Text("Magnet link")
                TextInput(url) {
                    classes("form-control")
                    placeholder("magnet:?xt=urn:btih:…")
                    attr("autocapitalize", "off")
                    attr("autocomplete", "off")
                    attr("spellcheck", "false")
                    onInput { url = it.value }
                }
            }
            error?.let { DialogError(it) }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(onClose)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (url.isBlank() || isWorking) disabled()
                }) { Text(if (isWorking) "Adding…" else "Add") }
            }
        }
    }
}

@Composable
private fun DownloadFilesDialog(
    torrent: Torrent,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val files = rememberLoaded(REFRESH_INTERVAL) { client.torrents.getTorrentFiles(torrent.hash) }
    Dialog("Files", onClose) {
        LoadingState(files, "The files couldn't be loaded.")
        val shown = files.value
        if (shown != null) {
            if (shown.isEmpty()) P { Text("The files aren't known yet.") }
            Ul({
                classes("list-unstyled", "as-storage-paths")
                attr("tabindex", "0")
                attr("aria-label", "Files of ${torrent.name}")
            }) {
                shown.forEach { file ->
                    key(file.index) {
                        Li {
                            Text(file.name)
                            Div({ classes("as-setting-hint") }) {
                                Text("${formatBytes(file.size)} · ${(file.progress * 100).roundToInt()}%")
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
    torrent: Torrent,
    onRemove: (deleteFiles: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var deleteFiles by remember { mutableStateOf(false) }
    Dialog("Remove download?", onClose) {
        P { Text(torrent.name) }
        Label(null, { classes("d-flex", "gap-2") }) {
            CheckboxInput(checked = deleteFiles) {
                classes("form-check-input")
                onChange { deleteFiles = it.value }
            }
            Text("Delete the files from the disk")
        }
        P({ classes("as-setting-hint", "mt-2") }) {
            Text(
                if (deleteFiles) {
                    "What was downloaded is deleted for good. This can't be undone."
                } else {
                    "What was downloaded so far stays on the server."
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

/** How fast it is, and the free space for those who may know it. */
@Composable
private fun DownloadSummary(torrents: List<Torrent>) {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canSeeStorage = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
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
    val speed = torrents.sumOf { it.dlspeed }
    val summary = listOfNotNull(
        if (speed > 0) "Downloading at ${formatBytes(speed)}/s" else "Nothing is downloading right now",
        freeBytes?.takeIf { it > 0 }?.let { "${formatBytes(it)} free on the server" },
    )
    P({ classes("as-setting-hint", "mb-4") }) { Text(summary.joinToString(" · ")) }
}

@Composable
private fun DownloadList(
    torrents: List<Torrent>,
    onPause: (Torrent) -> Unit,
    onResume: (Torrent) -> Unit,
    onShowFiles: (Torrent) -> Unit,
    onRemove: (Torrent) -> Unit,
) {
    val groups = torrents.groupBy { it.status.group }
    DownloadGroup.entries.forEach { group ->
        val shown = groups[group] ?: return@forEach
        key(group) {
            SettingsGroup(group.label) {
                Ul({ classes("list-unstyled") }) {
                    shown.forEach { torrent ->
                        key(torrent.hash) {
                            DownloadRow(
                                torrent = torrent,
                                onPause = { onPause(torrent) },
                                onResume = { onResume(torrent) },
                                onShowFiles = { onShowFiles(torrent) },
                                onRemove = { onRemove(torrent) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(
    torrent: Torrent,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onShowFiles: () -> Unit,
    onRemove: () -> Unit,
) {
    val status = torrent.status
    val percent = (torrent.progress.toDouble() * 100).coerceIn(0.0, 100.0)
    val isUnfinished = status.group == DownloadGroup.ACTIVE || status.group == DownloadGroup.WAITING
    val isPaused = torrent.state == Torrent.State.STOPPED_DL
    Li({ classes("as-setting-row", "as-download") }) {
        BiIcon(status.icon)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(torrent.name) }
            val details = listOfNotNull(
                status.label,
                "${percent.roundToInt()}%".takeIf { isUnfinished && percent > 0 },
                formatBytes(torrent.size),
                "${formatBytes(torrent.dlspeed)}/s".takeIf { torrent.dlspeed > 0 },
                formatTimeLeft(torrent.eta).takeIf { torrent.dlspeed > 0 },
                torrent.category.ifBlank { null },
            )
            Div({ classes(if (status.group == DownloadGroup.PROBLEM) "as-setting-problem" else "as-setting-hint") }) {
                Text(details.joinToString(" · "))
            }
            if (isUnfinished && percent > 0) {
                Div({
                    classes("as-download-progress")
                    attr("aria-hidden", "true")
                }) { Div({ style { width(percent.percent) } }) }
            }
        }
        if (isPaused || torrent.state == Torrent.State.QUEUED_DL) {
            IconButton("bi-play-fill", "Resume ${torrent.name}") { onResume() }
        } else if (isUnfinished && torrent.state != Torrent.State.MOVING) {
            IconButton("bi-pause-fill", "Pause ${torrent.name}") { onPause() }
        }
        val files = ContextMenuItem.action("Show files", icon = "bi-files", onClick = onShowFiles)
        val remove = ContextMenuItem.action("Remove", icon = "bi-trash", danger = true, onClick = onRemove)
        OverflowMenu(listOf(listOf(files), listOf(remove)), label = "More for ${torrent.name}")
    }
}

private enum class DownloadGroup(
    val label: String,
) {
    PROBLEM("Needs attention"),
    ACTIVE("Downloading"),
    WAITING("Waiting"),
    COMPLETE("Finished"),
}

private class DownloadStatus(
    val group: DownloadGroup,
    val label: String,
    val icon: String,
)

private val Torrent.status: DownloadStatus
    get() = when (state) {
        Torrent.State.DOWNLOADING,
        Torrent.State.FORCED_DL,
        -> DownloadStatus(DownloadGroup.ACTIVE, "Downloading", "bi-arrow-down-circle")

        Torrent.State.CHECKING_DL,
        Torrent.State.CHECKING_RESUME_DATA,
        -> DownloadStatus(DownloadGroup.ACTIVE, "Checking files", "bi-arrow-repeat")

        Torrent.State.META_DL,
        Torrent.State.FORCED_META_DL,
        Torrent.State.STALLED_DL,
        -> DownloadStatus(DownloadGroup.ACTIVE, "Looking for sources", "bi-search")

        Torrent.State.MOVING -> DownloadStatus(DownloadGroup.ACTIVE, "Moving files", "bi-folder-symlink")

        Torrent.State.QUEUED_DL -> DownloadStatus(DownloadGroup.WAITING, "Queued", "bi-clock")

        Torrent.State.STOPPED_DL -> DownloadStatus(DownloadGroup.WAITING, "Paused", "bi-pause-circle")

        Torrent.State.QUEUED_UP,
        Torrent.State.UPLOADING,
        Torrent.State.STOPPED_UP,
        Torrent.State.STALLED_UP,
        Torrent.State.FORCED_UP,
        Torrent.State.CHECKING_UP,
        -> DownloadStatus(DownloadGroup.COMPLETE, "Finished", "bi-check-circle")

        Torrent.State.ERROR -> DownloadStatus(DownloadGroup.PROBLEM, "Failed", "bi-exclamation-triangle")

        Torrent.State.MISSING_FILES -> DownloadStatus(DownloadGroup.PROBLEM, "Files are missing", "bi-exclamation-triangle")

        Torrent.State.UNKNOWN -> DownloadStatus(DownloadGroup.PROBLEM, "Unknown state", "bi-question-circle")
    }

/** Null when the torrent client can't tell. */
private fun formatTimeLeft(seconds: Long): String? {
    if (seconds !in 1..<8_640_000L) return null
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    return when {
        hours > 0 -> "$hours h $minutes min left"
        minutes > 0 -> "$minutes min left"
        else -> "$seconds s left"
    }
}
