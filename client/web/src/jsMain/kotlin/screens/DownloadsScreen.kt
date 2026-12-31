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
import anystream.components.OverflowMenu
import anystream.components.PageHeader
import anystream.components.ToastLevel
import anystream.components.Toaster
import anystream.components.activity.BiIcon
import anystream.components.focusPage
import anystream.components.settings.focusInPlace
import anystream.components.settings.hasLostFocus
import anystream.models.AcquisitionState
import anystream.models.Permission
import anystream.models.RequestFilter
import anystream.models.WantedState
import anystream.models.api.AcquisitionInfo
import anystream.models.api.ClientStatus
import anystream.presentation.core.LastLoaded
import anystream.presentation.releases.AutomationPresenter
import anystream.presentation.releases.AutomationProps
import anystream.presentation.releases.DownloadSetupPresenter
import anystream.presentation.releases.DownloadSetupProps
import anystream.presentation.releases.ManualSearchSession
import anystream.presentation.releases.ReleaseListPresenter
import anystream.presentation.requests.RequestReleasesPresenter
import anystream.presentation.requests.RequestReviewPresenter
import anystream.presentation.requests.RequestsToReviewPresenter
import anystream.presentation.requests.RequestsToReviewProps
import anystream.presentation.server.AdviceReader
import anystream.presentation.server.advice
import anystream.presentation.server.needsChange
import anystream.presentation.server.text
import anystream.presentation.server.title
import anystream.screens.admin.ActivityTab
import anystream.screens.settings.navigateTo
import anystream.screens.settings.sections.Loaded
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.rememberLoaded
import anystream.screens.settings.settingsAddress
import anystream.state.LocalRequestCounts
import anystream.util.rememberPageVisible
import app.softwork.routingcompose.Router
import io.ktor.http.HttpStatusCode
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal val DOWNLOADS_REFRESH_INTERVAL = 3.seconds

/** Changes of the queue are told, only its progress has to be asked for. */
private val HIDDEN_QUEUE_INTERVAL = 1.minutes

private val FOCUS_WAIT = 50.milliseconds
private const val PAUSE_MENU = "Automatic downloads"
private const val PAUSE_CONTROLS = ".as-automation-notice button, [aria-label='$PAUSE_MENU']"

internal val DOWNLOAD_SETTINGS_PAGE = settingsAddress("downloads")
internal val FILE_NAMES_ADDRESS = settingsAddress("downloads", "downloads.names")

enum class DownloadsTab(
    val label: String,
    val path: String,
) {
    QUEUE("Queue", "/downloads"),
    REQUESTS("Requests", "/downloads/requests"),
    WANTED("Wanted", "/downloads/wanted"),
    SEARCH("Search", "/downloads/search"),
    HISTORY("History", "/downloads/history"),
    ALL("All downloads", "/downloads/all"),
    ;

    companion object {
        fun at(address: String): DownloadsTab = entries.find { it.path == address.substringBefore('?') } ?: QUEUE
    }
}

/** What is downloaded for the libraries, what the server looks for, what happened to it, and everything else that the download clients have. */
@Composable
fun DownloadsScreen(tab: DownloadsTab = DownloadsTab.QUEUE) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val router = Router.current
    val scope = rememberCoroutineScope()
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    if (permissions?.let { Permission.check(Permission.ManageTorrents, it) } == false) {
        PageHeader("Downloads")
        EmptyState("bi-lock", "You can't see downloads", "Ask a server administrator for access.")
        return
    }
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
    // What fails or is removed leaves the queue for the history, or is in neither. In this order it doesn't show up in between.
    val reload: suspend () -> Unit = {
        history.load()
        queue.load()
    }
    LaunchedEffect(queue, history) {
        history.load()
        // The first one only says that it listens.
        client.acquisitions.changes.drop(1).collect {
            reload()
        }
    }
    var isAdding by remember { mutableStateOf(false) }
    val refresh: () -> Unit = { scope.launch { reload() } }

    val loaded = queue.value
    val clients = loaded?.clients.orEmpty()
    val hasWorkingClient = clients.any { it.isWorking }
    var seesAll by remember(client) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(client, hasWorkingClient) { if (hasWorkingClient) seesAll = client.seesAllDownloads() }
    val hasClients = clients.isNotEmpty()
    val search = remember(client) { ManualSearchSession() }
    val setup = remember(client) { DownloadSetupPresenter(client) }.model(DownloadSetupProps(isEnabled = canConfigure))
    val hasSites = rememberLoaded { client.acquisitions.getSearchableProviders() }.value.isNullOrEmpty().not()
    val automation = remember(client) { AutomationPresenter(client) }.model(AutomationProps())
    LaunchedEffect(automation.error) { automation.error?.let { toaster.show(it, ToastLevel.Error) } }
    var wasSaving by remember { mutableStateOf(false) }
    LaunchedEffect(automation.isSaving) {
        if (wasSaving && !automation.isSaving) {
            // The menu gives the focus to its button first, which is gone when there is nothing to pause any more.
            delay(FOCUS_WAIT)
            if (hasLostFocus) (document.querySelector(PAUSE_CONTROLS) as? HTMLElement)?.focusInPlace() ?: focusPage()
        }
        wasSaving = automation.isSaving
    }
    var hasWanted by remember(client) { mutableStateOf(false) }
    LaunchedEffect(client, tab) { hasWanted = client.hasWantedTitles() ?: hasWanted }
    val waitingRequests = LocalRequestCounts.current.waiting
    var hasRequests by remember(client) { mutableStateOf(false) }
    LaunchedEffect(client, tab, waitingRequests) { hasRequests = waitingRequests > 0 || client.hasRequests() ?: hasRequests }
    val requestsPlace = remember(client) { LastLoaded() }
    val tabs = DownloadsTab.entries.filter {
        when (it) {
            DownloadsTab.QUEUE -> true

            DownloadsTab.REQUESTS -> tab == it || hasRequests

            DownloadsTab.WANTED -> tab == it || hasWanted

            DownloadsTab.SEARCH -> hasClients && if (tab == it) seesAll != false else seesAll == true && hasSites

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
                if (hasWanted) OverflowMenu(listOf(automation.menuItems()), label = PAUSE_MENU)
            },
        )
        Div({ classes("as-downloads") }) {
            if (loaded == null) {
                if (queue.hasFailed) ErrorState("Couldn't load your downloads", onRetry = refresh) else LoadingText()
                return@Div
            }
            val isEmpty = !hasClients && loaded.acquisitions.isEmpty() && !hasWanted && !hasRequests
            if (isEmpty && tab !in LISTS_OF_THEIR_OWN) {
                if (canConfigure) {
                    DownloadSetup(setup)
                } else {
                    EmptyState("bi-download", NOT_SET_UP, ASK_FOR_CLIENT)
                }
                return@Div
            }
            if (tabs.size > 1) {
                Nav({
                    classes("as-activity-tabs")
                    attr("aria-label", "Downloads")
                }) {
                    tabs.forEach { shown ->
                        val count = when (shown) {
                            DownloadsTab.QUEUE -> loaded.acquisitions.count { it.state == AcquisitionState.NEEDS_ATTENTION }
                            DownloadsTab.REQUESTS -> waitingRequests
                            else -> 0
                        }.takeIf { it > 0 }
                        ActivityTab(shown.name, shown.label, count, tab.name, accent = count != null) { router.navigate(shown.path) }
                    }
                }
            }
            if ((tab == DownloadsTab.QUEUE || (tab == DownloadsTab.REQUESTS && !hasClients)) && setup.isIncomplete) DownloadSetup(setup)
            when (tab) {
                DownloadsTab.REQUESTS -> {
                    if (!hasClients && !canConfigure) NotSetUp()
                    // Nothing can be downloaded without it, whatever is approved.
                    ClientFailures(clients, reader, canConfigure, refresh)
                    val presenter = remember(client) {
                        val releases = RequestReleasesPresenter(client, ReleaseListPresenter(client))
                        RequestsToReviewPresenter(client, RequestReviewPresenter(client), releases)
                    }
                    val props = RequestsToReviewProps(
                        lastLoaded = requestsPlace,
                        isVisible = rememberPageVisible(),
                        onShowDownload = { router.navigate(DownloadsTab.QUEUE.path) },
                        onSetUpFileNames = { router.navigateTo(FILE_NAMES_ADDRESS) },
                    )
                    RequestsTab(presenter.model(props), canConfigure)
                }

                DownloadsTab.WANTED -> {
                    AutomationNotices(automation)
                    // Nothing can be downloaded without it, whatever is suggested below.
                    ClientFailures(clients, reader, canConfigure, refresh)
                    WantedTab(canConfigure, onAdded = refresh)
                }

                DownloadsTab.QUEUE -> {
                    // What can be ended here, everything else is on the page for it.
                    if (hasWanted) AutomationNotices(automation, automation.notices.filter { it.resumeLabel != null })
                    DownloadQueue(
                        response = loaded,
                        hasSites = hasSites,
                        isSetUp = !setup.isIncomplete,
                        events = history.value.orEmpty(),
                        hasFailed = queue.hasFailed,
                        canConfigure = canConfigure,
                        reader = reader,
                        onChanged = reload,
                    )
                }

                DownloadsTab.SEARCH -> {
                    if (seesAll == false) {
                        EmptyState(
                            icon = "bi-lock",
                            title = "You can't use this search",
                            body = "Its results can be for titles that you don't have access to. " +
                                "To find releases for a movie or show, open its page.",
                        )
                    } else {
                        ManualSearch(search, canConfigure) { added ->
                            toaster.showAdded(added)
                            refresh()
                        }
                    }
                }

                DownloadsTab.HISTORY -> {
                    DownloadHistory(history.value?.firstOrNull()?.id)
                }

                DownloadsTab.ALL -> {
                    if (seesAll == false) {
                        AllDownloadsForbidden()
                    } else {
                        val titled = loaded.acquisitions
                            // Files of a failed one can still be imported by a person.
                            .filter { it.metadataId != null && it.state?.isFinal != true }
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

/** Shown although nothing can be downloaded yet. */
private val LISTS_OF_THEIR_OWN = setOf(DownloadsTab.REQUESTS, DownloadsTab.HISTORY, DownloadsTab.WANTED)

@Composable
private fun NotSetUp() {
    Div({ classes("as-automation-notice") }) {
        BiIcon("bi-info-circle")
        Span { Text("$NOT_SET_UP. $ASK_FOR_CLIENT") }
    }
}

private const val NOT_SET_UP = "Downloads aren't set up yet"
private const val ASK_FOR_CLIENT = "Ask a server administrator to connect a download client."

@Composable
private fun AllDownloadsForbidden() {
    EmptyState("bi-lock", "You can't see all downloads", "They can be for libraries that you don't have access to.")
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

/** Whether there is anything to show in the tab for it. Null when nobody knows, older servers have no such list. */
private suspend fun AnyStreamClient.hasWantedTitles(): Boolean? =
    try {
        // The counts are the same for each state, and this one mostly has few titles.
        acquisitions.getWantedList(WantedState.FILE_GONE).counts.any { it.count > 0 && it.state != WantedState.NOT_MONITORED }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

/** Whether anybody has requested something. Null when nobody knows, older servers have no requests. */
private suspend fun AnyStreamClient.hasRequests(): Boolean? =
    try {
        RequestFilter.entries.any { requests.getAll(it).requests.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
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
