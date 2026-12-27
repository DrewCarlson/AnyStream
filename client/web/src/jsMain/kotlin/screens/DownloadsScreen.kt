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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.components.CardLink
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.PageHeader
import anystream.components.ToastLevel
import anystream.components.Toaster
import anystream.components.activity.BiIcon
import anystream.models.AcquisitionState
import anystream.models.Permission
import anystream.models.api.AcquisitionInfo
import anystream.models.api.ClientStatus
import anystream.presentation.server.AdviceReader
import anystream.presentation.server.advice
import anystream.presentation.server.needsChange
import anystream.presentation.server.text
import anystream.presentation.server.title
import anystream.screens.admin.ActivityTab
import anystream.screens.settings.sections.Loaded
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.rememberLoaded
import anystream.screens.settings.settingsAddress
import app.softwork.routingcompose.Router
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal val DOWNLOADS_REFRESH_INTERVAL = 3.seconds

/** Changes of the queue are told, only its progress has to be asked for. */
private val HIDDEN_QUEUE_INTERVAL = 1.minutes

internal val DOWNLOAD_SETTINGS_PAGE = settingsAddress("downloads")

enum class DownloadsTab(
    val label: String,
    val path: String,
) {
    QUEUE("Queue", "/downloads"),
    HISTORY("History", "/downloads/history"),
    ALL("All downloads", "/downloads/all"),
    ;

    companion object {
        fun at(address: String): DownloadsTab = entries.find { it.path == address.substringBefore('?') } ?: QUEUE
    }
}

/** What is downloaded for the libraries, what happened to it, and everything else that the download clients have. */
@Composable
fun DownloadsScreen(tab: DownloadsTab = DownloadsTab.QUEUE) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val router = Router.current
    val scope = rememberCoroutineScope()
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    val reader = if (canConfigure) AdviceReader.ADMINISTRATOR else AdviceReader.USER
    val queue = remember(client) { Loaded { client.acquisitions.getQueue() } }
    val history = remember(client) { Loaded { client.acquisitions.getHistory().events } }
    LaunchedEffect(queue, tab) {
        while (true) {
            if (queue.value?.clients?.needsChange != true) queue.load()
            // Other tabs only need it to know whether there is a client.
            val isWatched = tab == DownloadsTab.QUEUE || queue.value?.clients.isNullOrEmpty()
            delay(if (isWatched) DOWNLOADS_REFRESH_INTERVAL else HIDDEN_QUEUE_INTERVAL)
        }
    }
    LaunchedEffect(queue, history) {
        history.load()
        // The first one only says that it listens.
        client.acquisitions.changes.drop(1).collect {
            queue.load()
            history.load()
        }
    }
    var isAdding by remember { mutableStateOf(false) }
    val reload: suspend () -> Unit = {
        queue.load()
        history.load()
    }
    val refresh: () -> Unit = { scope.launch { reload() } }

    val loaded = queue.value
    val clients = loaded?.clients.orEmpty()
    val hasWorkingClient = clients.any { it.isWorking }
    var seesAll by remember(client) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(client, hasWorkingClient) { if (hasWorkingClient) seesAll = client.seesAllDownloads() }
    val hasClients = clients.isNotEmpty()
    val tabs = DownloadsTab.entries.filter {
        when (it) {
            DownloadsTab.QUEUE -> true

            DownloadsTab.HISTORY -> tab == it || history.value?.isNotEmpty() == true || (history.value == null && history.hasFailed)

            // Clients that don't work aren't asked only for that.
            DownloadsTab.ALL -> hasClients && (seesAll == true || (seesAll == null && (tab == it || !hasWorkingClient)))
        }
    }
    Div({ classes("as-downloads-page") }) {
        PageHeader(
            "Downloads",
            actions = {
                if (hasClients) NewButton("Add download", isShortOnPhones = true) { isAdding = true }
                if (canConfigure && hasClients) {
                    IconButton("bi-gear", "Download settings", tooltipPlacement = "bottom") { router.navigate(DOWNLOAD_SETTINGS_PAGE) }
                }
            },
        )
        Div({ classes("as-downloads") }) {
            if (loaded == null) {
                if (queue.hasFailed) ErrorState("Couldn't load your downloads", onRetry = refresh) else LoadingText()
                return@Div
            }
            if (!hasClients && loaded.acquisitions.isEmpty() && tab != DownloadsTab.HISTORY) {
                SetupSteps(canConfigure)
                return@Div
            }
            if (tabs.size > 1) {
                Nav({
                    classes("as-activity-tabs")
                    attr("aria-label", "Downloads")
                }) {
                    tabs.forEach { shown ->
                        val count = loaded.acquisitions
                            .count { it.state == AcquisitionState.NEEDS_ATTENTION }
                            .takeIf { shown == DownloadsTab.QUEUE && it > 0 }
                        ActivityTab(shown.name, shown.label, count, tab.name, accent = count != null) { router.navigate(shown.path) }
                    }
                }
            }
            when (tab) {
                DownloadsTab.QUEUE -> {
                    DownloadQueue(
                        response = loaded,
                        events = history.value.orEmpty(),
                        hasFailed = queue.hasFailed,
                        canConfigure = canConfigure,
                        reader = reader,
                        onChanged = reload,
                    )
                }

                DownloadsTab.HISTORY -> {
                    DownloadHistory(history.value?.firstOrNull()?.id)
                }

                DownloadsTab.ALL -> {
                    if (seesAll == false) {
                        EmptyState(
                            icon = "bi-lock",
                            title = "You can't see all downloads",
                            body = "They can be for libraries that you don't have access to.",
                        )
                    } else {
                        val titled = loaded.acquisitions
                            .filter { it.metadataId != null }
                            .map { it.id }
                            .toSet()
                        AllDownloads(titled, canConfigure, reader) {
                            toaster.show("Import started")
                            refresh()
                        }
                    }
                }
            }
        }
    }
    if (isAdding) {
        AddDownloadDialog(
            needsTitle = seesAll == false,
            canConfigure = canConfigure,
            onAdded = { added ->
                isAdding = false
                toaster.showAdded(added)
                refresh()
            },
            onClose = { isAdding = false },
        )
    }
}

/** @param acquisition null for a download without a title. */
internal fun Toaster.showAdded(acquisition: AcquisitionInfo?) {
    val reason = acquisition?.blockedReason ?: return show("Download added")
    show("Download added", ToastLevel.Info, "This release was blocked before: ${reason.text()}.")
}

/** Users who may not see every title can only see downloads for titles. */
private suspend fun AnyStreamClient.seesAllDownloads(): Boolean =
    try {
        serverDownloads.getDownloads()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: AnyStreamClientException) {
        e.response?.status != HttpStatusCode.Forbidden
    } catch (_: Throwable) {
        true
    }

/** Whether nothing works until somebody changes something. Clients block the server when it repeats a wrong login. */
internal val List<ClientStatus>.needsChange: Boolean
    get() = isNotEmpty() && all { it.problem?.needsChange == true }

@Composable
internal fun ClientFailures(
    clients: List<ClientStatus>,
    reader: AdviceReader,
    canConfigure: Boolean,
    onRetry: () -> Unit,
) {
    val broken = clients.filterNot { it.isWorking }
    broken.forEach { status ->
        key(status.id.value) {
            val text = listOfNotNull("${status.problem.title(status.name)}.", status.problem?.advice(status.type, reader))
            ErrorBar(text.joinToString(" "), onRetry)
        }
    }
    if (canConfigure && broken.isNotEmpty()) DownloadSettingsLink()
}

@Composable
internal fun DownloadSettingsLink() {
    Div({ classes("as-download-settings-link") }) {
        CardLink(DOWNLOAD_SETTINGS_PAGE, { classes("as-btn-secondary") }) { Text("Download settings") }
    }
}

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
    val libraries = rememberLoaded { client.acquisitions.getLibraries() }
    val hasClient = clients.value?.isNotEmpty() == true
    val hasFileNames = libraries.value?.any { it.isSetUp } == true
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
            SetupStep("Choose how files are named, so downloads are added to your libraries.", isDone = hasFileNames)
        }
        CardLink(DOWNLOAD_SETTINGS_PAGE, { classes("as-btn-primary") }) {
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
