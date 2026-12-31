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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.ToastLevel
import anystream.components.focusPage
import anystream.components.media.MediaDetails
import anystream.components.media.toDownloadTitle
import anystream.components.settings.hasLostFocus
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.MetadataId
import anystream.models.OtherReleaseState
import anystream.models.api.AcquisitionAction
import anystream.models.api.AcquisitionEvent
import anystream.models.api.AcquisitionFile
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.FileInTheWay
import anystream.models.api.TvShowResponse
import anystream.presentation.downloads.formatBytes
import anystream.presentation.releases.DownloadTitle
import anystream.presentation.releases.stopMonitoring
import anystream.presentation.server.AcquisitionGroup
import anystream.presentation.server.AdviceReader
import anystream.presentation.server.DownloadControl
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.actionLabel
import anystream.presentation.server.advice
import anystream.presentation.server.adviceFor
import anystream.presentation.server.control
import anystream.presentation.server.details
import anystream.presentation.server.displayTitle
import anystream.presentation.server.failureText
import anystream.presentation.server.group
import anystream.presentation.server.hasKeptFiles
import anystream.presentation.server.isAcceptable
import anystream.presentation.server.keptFilesText
import anystream.presentation.server.keptSizeText
import anystream.presentation.server.label
import anystream.presentation.server.openFailures
import anystream.presentation.server.outcomeText
import anystream.presentation.server.percentDone
import anystream.presentation.server.problemText
import anystream.presentation.server.removalText
import anystream.presentation.server.stateLabel
import anystream.presentation.server.stopMonitoringText
import anystream.presentation.server.targetText
import anystream.presentation.server.text
import anystream.presentation.server.title
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** Later, it has nothing to do with what was pressed. */
private val FOCUS_WAIT = 10.seconds

/** What isn't finished yet, and what has failed. Problems come first. */
@Composable
internal fun DownloadQueue(
    response: AcquisitionsResponse,
    events: List<AcquisitionEvent>,
    /** Whether releases can be searched. */
    hasSites: Boolean,
    /** False while the page shows what is missing. */
    isSetUp: Boolean,
    hasFailed: Boolean,
    canConfigure: Boolean,
    reader: AdviceReader,
    onChanged: suspend () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val retry: () -> Unit = { scope.launch { onChanged() } }

    // Until the queue shows what came out of it.
    val changing = remember { mutableStateListOf<AcquisitionId>() }
    var toAdd by remember { mutableStateOf<DownloadTitle?>(null) }
    var toSearch by remember { mutableStateOf<Pair<DownloadTitle, ReleasesStart>?>(null) }
    var toReplace by remember { mutableStateOf<AcquisitionInfo?>(null) }
    var inTheWay by remember { mutableStateOf<AcquisitionInfo?>(null) }
    var isOpening by remember { mutableStateOf(false) }
    var withFiles by remember { mutableStateOf<AcquisitionInfo?>(null) }
    var withDetails by remember { mutableStateOf<AcquisitionInfo?>(null) }
    var toRemove by remember { mutableStateOf<AcquisitionInfo?>(null) }

    // The button that was pressed can be gone with its row.
    var movesFocus by remember { mutableStateOf(false) }
    LaunchedEffect(movesFocus, response, events) {
        if (!movesFocus || !hasLostFocus) return@LaunchedEffect
        movesFocus = false
        focusPage()
    }
    LaunchedEffect(movesFocus) {
        delay(FOCUS_WAIT)
        movesFocus = false
    }

    fun change(
        failure: String,
        acquisition: AcquisitionInfo,
        onDone: () -> Unit = {},
        request: suspend () -> Unit,
    ) {
        if (acquisition.id in changing) return
        changing += acquisition.id
        scope.launch {
            try {
                request()
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val name = acquisition.clientName
                val detail = if (name == null) e.acquisitionExplanation() else e.acquisitionExplanation(name)
                toaster.show(failure, ToastLevel.Error, detail)
            }
            try {
                onChanged()
            } finally {
                changing -= acquisition.id
            }
        }
    }

    fun open(
        id: MetadataId,
        show: (MediaDetails) -> Unit,
    ) {
        if (isOpening) return
        isOpening = true
        scope.launch {
            try {
                show(MediaDetails(client.library.lookupMedia(id)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toaster.show("Couldn't load the title", ToastLevel.Error, e.acquisitionExplanation())
            } finally {
                isOpening = false
            }
        }
    }

    fun solve(acquisition: AcquisitionInfo) {
        when (acquisition.action) {
            AcquisitionAction.ASSIGN_FILES -> {
                withFiles = acquisition
            }

            AcquisitionAction.TRY_AGAIN -> {
                change(if (acquisition.isAcceptable) "Couldn't import the download" else "Couldn't try again", acquisition) {
                    client.acquisitions.retry(acquisition.id)
                }
            }

            AcquisitionAction.REPLACE_FILE -> {
                inTheWay = acquisition
            }

            AcquisitionAction.REMOVE -> {
                toRemove = acquisition
            }

            // A link, see the row.
            AcquisitionAction.SET_UP_IMPORT, null -> {}
        }
    }

    // Before the list, which can be left early while one of them is open.
    toAdd?.let { title ->
        AddDownloadDialog(
            title = title,
            canConfigure = canConfigure,
            onAdded = { added ->
                toAdd = null
                movesFocus = true
                toaster.showAdded(added)
                retry()
            },
            onClose = { toAdd = null },
        )
    }
    toSearch?.let { (title, start) ->
        ReleasesDialog(
            title = title,
            start = start,
            canConfigure = canConfigure,
            onAdded = { added ->
                toSearch = null
                movesFocus = true
                toaster.showAdded(added)
                retry()
            },
            onClose = { toSearch = null },
        )
    }
    toReplace?.let { acquisition ->
        TryAnotherDialog(
            acquisition = acquisition,
            onConfirm = {
                toReplace = null
                change(
                    failure = "Couldn't remove the download",
                    acquisition = acquisition,
                    onDone = {
                        acquisition.metadataId?.let { id ->
                            open(id) {
                                toSearch =
                                    it.toDownloadTitle() to it.toStart(acquisition.part)
                            }
                        }
                    },
                ) { client.acquisitions.remove(acquisition.id, withFiles = true, block = true) }
            },
            onClose = { toReplace = null },
        )
    }
    inTheWay?.let { acquisition ->
        ReplaceFilesDialog(
            acquisition = acquisition,
            onDone = {
                inTheWay = null
                movesFocus = true
                retry()
            },
            onClose = { inTheWay = null },
        )
    }
    withFiles?.let { acquisition ->
        AssignFilesDialog(
            acquisition = acquisition,
            onAssigned = {
                withFiles = null
                toaster.show("Files assigned")
                retry()
            },
            onClose = { withFiles = null },
        )
    }
    withDetails?.let { acquisition ->
        AcquisitionDetailsDialog(
            acquisition = acquisition,
            onAssignFiles = {
                withDetails = null
                withFiles = acquisition
            },
            onClose = { withDetails = null },
        )
    }
    toRemove?.let { chosen ->
        // The search for another release can end meanwhile.
        val acquisition = response.acquisitions.find { it.id == chosen.id } ?: chosen
        RemoveAcquisitionDialog(
            acquisition = acquisition,
            onRemove = { withFilesToo, isBlocked, stopsMonitoring ->
                toRemove = null
                movesFocus = true
                change("Couldn't remove the download", acquisition) {
                    client.acquisitions.remove(acquisition.id, withFilesToo, isBlocked)
                    if (stopsMonitoring) {
                        // The download is gone already, so this is another failure.
                        try {
                            client.stopMonitoring(acquisition)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            toaster.show(
                                "The download was removed, but AnyStream still looks for ${acquisition.targetText}",
                                ToastLevel.Error,
                                e.acquisitionExplanation(),
                            )
                        }
                    }
                }
            },
            onClose = { toRemove = null },
        )
    }
    val clients = response.clients
    val acquisitions = response.acquisitions
    val failures = remember(events, acquisitions) { events.openFailures(Clock.System.now(), acquisitions.map { it.id }.toSet()) }
    val onlyClient = clients.singleOrNull()
    if (acquisitions.isEmpty() && failures.isEmpty() && onlyClient?.isWorking == false) {
        ErrorState(onlyClient.problem.title(onlyClient.name), onlyClient.problem?.advice(onlyClient.type, reader), retry)
        if (canConfigure) DownloadSettingsLink()
        return
    }
    if (hasFailed) ErrorBar("Couldn't update your downloads.", retry)
    ClientFailures(clients, reader, canConfigure, retry)
    // Others see it in what is still to set up.
    if (!canConfigure && acquisitions.none { it.action == AcquisitionAction.SET_UP_IMPORT }) FileNamesHint()
    if (acquisitions.isEmpty() && failures.isEmpty()) {
        // Without an answer, nobody knows.
        if (isSetUp && (clients.isEmpty() || clients.any { it.isWorking })) {
            EmptyState(
                icon = "bi-download",
                title = "Nothing is downloading",
                body = "Downloads for a movie or show are added to your library automatically.",
            )
        }
        return
    }
    val groups = acquisitions.groupBy { it.group }
    val chooseLabel = if (hasSites) "Show releases" else "Add download"

    fun choose(
        id: MetadataId,
        part: ShowPart?,
    ) = open(id) {
        val title = it.toDownloadTitle()
        if (hasSites) toSearch = title to it.toStart(part) else toAdd = title
    }
    AcquisitionGroup.entries.forEach { group ->
        val shown = groups[group].orEmpty()
        val failed = if (group == AcquisitionGroup.FAILED) failures else emptyList()
        if (shown.isEmpty() && failed.isEmpty()) return@forEach
        key(group) {
            val hint = "When a release fails, the next suitable one of the same search is downloaded instead."
            SettingsGroup(group.label, hint.takeIf { group == AcquisitionGroup.FAILED && hasSites }) {
                Ul({ classes("list-unstyled") }) {
                    shown.forEach { acquisition ->
                        key(acquisition.id.value) {
                            val isReplaced = acquisitions.haveReplaced(acquisition.id)
                            AcquisitionRow(
                                acquisition = acquisition,
                                clientName = acquisition.clientName.takeIf { clients.size > 1 },
                                canConfigure = canConfigure,
                                reader = reader,
                                isChanging = acquisition.id in changing,
                                onSolve = { solve(acquisition) },
                                onPause = {
                                    change("Couldn't pause the download", acquisition) { client.acquisitions.pause(acquisition.id) }
                                },
                                onResume = {
                                    change("Couldn't resume the download", acquisition) { client.acquisitions.resume(acquisition.id) }
                                },
                                onShowDetails = { withDetails = acquisition },
                                onRemove = { toRemove = acquisition },
                                onTryAnother = { toReplace = acquisition }.takeIf { hasSites && acquisition.canBeReplaced },
                                hasSites = hasSites,
                                chooseLabel = chooseLabel,
                                onChoose = acquisition.metadataId
                                    ?.takeIf { clients.isNotEmpty() && group == AcquisitionGroup.FAILED && !isReplaced }
                                    ?.let { id -> { choose(id, acquisition.part) } },
                                isReplaced = isReplaced,
                                failure = failureBefore(acquisition, acquisitions, events).takeIf { group != AcquisitionGroup.FAILED },
                            )
                        }
                    }
                    failed.forEach { event ->
                        key(event.id) {
                            AcquisitionEventRow(event) {
                                val id = event.metadataId
                                val name = event.title ?: event.releaseTitle.orEmpty()
                                if (id != null && clients.isNotEmpty()) {
                                    Div({ classes("as-download-action") }) {
                                        SettingsButton(chooseLabel, "$chooseLabel for $name", isEnabled = !isOpening) {
                                            choose(id, event.season?.let { ShowPart(it) })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Another release can only be searched for a title, and what somebody else added stays. */
private val AcquisitionInfo.canBeReplaced: Boolean
    get() = metadataId != null && !isBorrowed && (group == AcquisitionGroup.PROBLEM || group == AcquisitionGroup.ACTIVE) &&
        state != AcquisitionState.IMPORTING

/** Whether one that works has taken its place, also after others that didn't. */
private fun List<AcquisitionInfo>.haveReplaced(id: AcquisitionId): Boolean =
    any { it.previousId == id && (it.group != AcquisitionGroup.FAILED || haveReplaced(it.id)) }

/** A season, or one of its episodes. */
private class ShowPart(
    val season: Int,
    val episodeId: MetadataId? = null,
)

/** Null for a movie, and for episodes of several seasons. */
private val AcquisitionInfo.part: ShowPart?
    get() {
        val season = episodes.map { it.season }.distinct().singleOrNull() ?: return null
        return ShowPart(season, episodes.singleOrNull()?.metadataId)
    }

private fun MediaDetails.toStart(part: ShowPart?): ReleasesStart {
    val season = (response as? TvShowResponse)?.seasons?.find { it.seasonNumber == part?.season }
    return ReleasesStart(season?.id, part?.episodeId)
}

/** Why it's there, when it was chosen by the server after another one. */
private fun failureBefore(
    acquisition: AcquisitionInfo,
    acquisitions: List<AcquisitionInfo>,
    events: List<AcquisitionEvent>,
): String? {
    val id = acquisition.previousId ?: return null
    val previous = acquisitions.find { it.id == id }
    if (previous?.isSuperseded == true) return "Instead of a release without sources"
    val reason = previous?.reason ?: events.find { it.acquisitionId == id && it.reason != null }?.reason
    return listOfNotNull("Instead of a release that failed", reason?.text()).joinToString(": ")
}

/** Until then all downloads stop before the last step, so it's told before the first one. */
@Composable
private fun FileNamesHint() {
    val client = LocalAnyStreamClient.current
    val libraries = rememberLoaded { client.acquisitions.getLibraries() }.value.orEmpty()
    if (libraries.isEmpty() || libraries.any { it.isSetUp }) return
    Div({
        classes("as-setting-row", "mb-3")
        attr("role", "note")
    }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text("File names aren't set up yet") }
            Div({ classes("as-setting-hint") }) {
                Text("Downloads are only added to a library when its file names are set up. Ask a server administrator to do that.")
            }
        }
    }
}

@Composable
private fun AcquisitionRow(
    acquisition: AcquisitionInfo,
    clientName: String?,
    canConfigure: Boolean,
    reader: AdviceReader,
    isChanging: Boolean,
    onSolve: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onShowDetails: () -> Unit,
    onRemove: () -> Unit,
    onTryAnother: (() -> Unit)?,
    hasSites: Boolean,
    chooseLabel: String,
    /** Null unless it has failed and nothing is there instead. */
    onChoose: (() -> Unit)?,
    /** Whether another release is already in the queue instead of it. */
    isReplaced: Boolean,
    /** What happened to the release before this one. */
    failure: String?,
) {
    val name = acquisition.displayTitle
    val hasTitle = acquisition.title != null
    val progress = acquisition.percentDone
    val hasFailed = acquisition.group == AcquisitionGroup.FAILED
    Li({ classes("as-setting-row", "as-download", "is-title") }) {
        DownloadPoster(acquisition.metadataId, name)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { AcquisitionTitle(acquisition) }
            acquisition.episodes.label()?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
            if (acquisition.group == AcquisitionGroup.PROBLEM) {
                val problem = listOfNotNull(acquisition.problemText, acquisition.reasonDetail).joinToString(" · ")
                Div({ classes("as-setting-problem") }) { Text(problem) }
                acquisition.adviceFor(reader)?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
            }
            if (hasFailed) Div({ classes("as-setting-hint", "is-main") }) { Text(acquisition.outcomeText) }
            val details = acquisition.details(clientName, ::formatBytes)
            if (details.isNotEmpty()) Div({ classes("as-setting-hint") }) { Text(details.joinToString(" · ")) }
            if (hasFailed) acquisition.keptFilesText(::formatBytes)?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
            if (hasTitle) Div({ classes("as-download-release") }) { Text(acquisition.releaseTitle) }
            if (hasFailed && isReplaced) Div({ classes("as-setting-hint") }) { Text("Another release is used instead") }
            failure?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
            if (progress != null) {
                Div({
                    classes("as-download-progress")
                    attr("aria-hidden", "true")
                }) { Div({ style { width(progress.percent) } }) }
            }
        }
        val isStuck = acquisition.otherRelease == OtherReleaseState.NOT_FOUND
        when {
            !hasFailed -> {
                ActionButton(acquisition, canConfigure, isEnabled = !isChanging, onSolve)
            }

            isStuck && onChoose != null -> {
                Div(
                    { classes("as-download-action") },
                ) { SettingsButton(chooseLabel, "$chooseLabel for $name", !isChanging, onClick = onChoose) }
            }

            acquisition.otherRelease == null && acquisition.keptReason != null && !acquisition.isSuperseded -> {
                Div({ classes("as-download-action") }) { SettingsButton("Remove", "Remove $name", !isChanging, onClick = onRemove) }
            }
        }
        val details = ContextMenuItem.action("Details", icon = "bi-info-circle", onClick = onShowDetails)
        val remove = ContextMenuItem.action("Remove", icon = "bi-trash", danger = true, onClick = onRemove)
        Div({ classes("as-setting-actions") }) {
            when (acquisition.control) {
                DownloadControl.PAUSE -> IconButton(
                    "bi-pause-fill",
                    "Pause $name",
                    tooltip = "Pause",
                    isEnabled = !isChanging,
                ) { onPause() }

                DownloadControl.RESUME -> IconButton(
                    "bi-play-fill",
                    "Resume $name",
                    tooltip = "Resume",
                    isEnabled = !isChanging,
                ) { onResume() }

                null -> Unit
            }
            val tryAnother = onTryAnother?.let { ContextMenuItem.action("Try another release", icon = "bi-arrow-repeat", onClick = it) }
            val choose = onChoose?.takeUnless { isStuck }?.let {
                ContextMenuItem.action(chooseLabel, icon = if (hasSites) "bi-search" else "bi-download", onClick = it)
            }
            OverflowMenu(
                listOf(listOfNotNull(details, tryAnother, choose), listOf(remove)),
                label = "More options for $name",
                tooltip = "More options",
            )
        }
    }
}

/** The one thing that solves a problem. */
@Composable
private fun ActionButton(
    acquisition: AcquisitionInfo,
    canConfigure: Boolean,
    isEnabled: Boolean,
    onSolve: () -> Unit,
) {
    val action = acquisition.action ?: return
    val text = acquisition.actionLabel ?: return
    if (acquisition.group != AcquisitionGroup.PROBLEM) return
    val label = "$text: ${acquisition.displayTitle}"
    if (action != AcquisitionAction.SET_UP_IMPORT) {
        Div({ classes("as-download-action") }) { SettingsButton(text, label, isEnabled, onClick = onSolve) }
    } else if (canConfigure) {
        Div({ classes("as-download-action") }) {
            CardLink(FILE_NAMES_ADDRESS, {
                classes("as-btn-secondary")
                attr("aria-label", label)
            }) { Text(text) }
        }
    }
}

@Composable
private fun AcquisitionTitle(acquisition: AcquisitionInfo) {
    val id = acquisition.metadataId
    val name = acquisition.displayTitle
    if (id == null) Text(name) else CardLink("/media/$id", { classes("as-download-title") }) { Text(name) }
}

@Composable
private fun RemoveAcquisitionDialog(
    acquisition: AcquisitionInfo,
    onRemove: (withFiles: Boolean, isBlocked: Boolean, stopsMonitoring: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val hasFailed = acquisition.group == AcquisitionGroup.FAILED
    // The files of a bad release are of no use. Others can have something that the library doesn't have.
    var withFiles by remember {
        mutableStateOf(acquisition.state == AcquisitionState.FAILED && acquisition.keptReason == AcquisitionKeptReason.PRIVATE_TRACKER)
    }
    var isBlocked by remember { mutableStateOf(false) }
    var stopsMonitoring by remember { mutableStateOf(false) }
    val client = acquisition.clientName ?: "the download client"
    Dialog("Remove download?", onClose) {
        P({ classes("text-break") }) { Text(acquisition.displayTitle) }
        if (acquisition.otherRelease == OtherReleaseState.SEARCHING) {
            P({ classes("as-setting-hint") }) { Text("The server also stops looking for another release.") }
        }
        if (acquisition.isBorrowed) {
            P({ classes("as-setting-hint") }) {
                Text("It was in $client before, so it stays there and is only removed from this list.")
            }
        } else if (hasFailed && !acquisition.hasKeptFiles) {
            P({ classes("as-setting-hint") }) { Text("None of its files stay in $client.") }
        } else {
            Label(null, { classes("as-dialog-check") }) {
                CheckboxInput(checked = withFiles) {
                    classes("form-check-input")
                    onChange { withFiles = it.value }
                }
                val size = if (hasFailed) acquisition.keptSizeText(::formatBytes)?.let { " ($it)" }.orEmpty() else ""
                Text("Also delete the downloaded files$size")
            }
            P({ classes("as-setting-hint", "mt-2") }) {
                Text(
                    if (withFiles) {
                        "They will be permanently deleted from the download folder. Files in your library stay."
                    } else if (hasFailed) {
                        "The download is only removed from $client. Its files stay in the download folder and take up space."
                    } else {
                        "Files that were already downloaded stay on the server."
                    },
                )
            }
            if (hasFailed && acquisition.isPrivate == true) {
                P({ classes("as-setting-hint") }) { Text("Seeding ends either way, which a private tracker may count against you.") }
            }
        }
        // A bad release is already blocked.
        if (acquisition.metadataId != null && acquisition.state != AcquisitionState.FAILED) {
            Label(null, { classes("as-dialog-check") }) {
                CheckboxInput(checked = isBlocked) {
                    classes("form-check-input")
                    onChange { isBlocked = it.value }
                }
                Text("Don't use this release again")
            }
        }
        acquisition.removalText?.let { text ->
            P({ classes("as-setting-hint", "mt-3", "mb-0") }) {
                Text(if (stopsMonitoring) acquisition.stopMonitoringText else text)
            }
            Label(null, { classes("as-dialog-check") }) {
                CheckboxInput(checked = stopsMonitoring) {
                    classes("form-check-input")
                    onChange { stopsMonitoring = it.value }
                }
                Text("Stop monitoring")
            }
        }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                if (withFiles) classes("as-btn-secondary", "text-danger") else classes("as-btn-primary")
                type(ButtonType.Button)
                // The client can still be about to delete them, which goes on then.
                onClick { onRemove(withFiles || (hasFailed && !acquisition.hasKeptFiles), isBlocked, stopsMonitoring) }
            }) { Text(if (withFiles) "Delete files" else "Remove") }
        }
    }
}

@Composable
private fun TryAnotherDialog(
    acquisition: AcquisitionInfo,
    onConfirm: () -> Unit,
    onClose: () -> Unit,
) {
    Dialog("Try another release?", onClose) {
        P({ classes("text-break") }) { Text(acquisition.displayTitle) }
        P({ classes("as-setting-hint") }) {
            Text("The download is removed with its files, and this release isn't used again. Then you can choose another one.")
        }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                onClick { onConfirm() }
            }) { Text("Remove and choose") }
        }
    }
}

/** Shows the files that are there now, as only these may be replaced. */
@Composable
private fun ReplaceFilesDialog(
    acquisition: AcquisitionInfo,
    onDone: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val loaded = rememberLoaded { client.acquisitions.getFilesInTheWay(acquisition.id) }
    var error by remember { mutableStateOf<String?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    val files = loaded.value
    val hasSeveral = files != null && files.size > 1
    Dialog(if (hasSeveral) "Replace files?" else "Replace file?", onClose) {
        P({ classes("text-break") }) { Text(acquisition.displayTitle) }
        LoadingState(loaded, "Couldn't load the files.")
        when {
            files == null -> {}

            files.isEmpty() -> {
                P({ classes("as-setting-hint") }) { Text("The file is no longer in the way.") }
            }

            else -> {
                P({ classes("as-setting-hint") }) {
                    Text(
                        if (hasSeveral) {
                            "These files in your library make room for the download. They stay in the recycle bin for 7 days."
                        } else {
                            "This file in your library makes room for the download. It stays in the recycle bin for 7 days."
                        },
                    )
                }
                Ul({ classes("as-release-files") }) {
                    files.forEach { file ->
                        Li {
                            Text("${file.name} · ${formatBytes(file.sizeBytes)}")
                            file.otherVersion?.let { Div { Text("It belongs to your $it version") } }
                            file.lostEpisodesText?.let { Div { Text(it) } }
                        }
                    }
                }
            }
        }
        error?.let { DialogError(it) }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                if (files == null || isWorking) disabled()
                onClick {
                    if (files == null || isWorking) return@onClick
                    isWorking = true
                    error = null
                    scope.launch {
                        try {
                            if (files.isEmpty()) {
                                client.acquisitions.retry(acquisition.id)
                            } else {
                                client.acquisitions.replaceFiles(acquisition.id, files)
                            }
                            onDone()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            error = e.acquisitionExplanation()
                            loaded.load()
                        } finally {
                            isWorking = false
                        }
                    }
                }
            }) { Text(if (files?.isEmpty() == true) "Try again" else "Replace") }
        }
    }
}

private val FileInTheWay.lostEpisodesText: String?
    get() = lostEpisodes
        .takeIf { it.isNotEmpty() }
        ?.joinToString(prefix = "The download doesn't have ") { "S${it.season} E${it.number}" }

/** Its files with what becomes of them, and what happened so far. */
@Composable
private fun AcquisitionDetailsDialog(
    acquisition: AcquisitionInfo,
    onAssignFiles: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val loaded = rememberLoaded(DOWNLOADS_REFRESH_INTERVAL) { client.acquisitions.getDetails(acquisition.id) }
    Dialog(acquisition.displayTitle, onClose) {
        val current = loaded.value?.acquisition ?: acquisition
        P({ classes("as-setting-hint") }) {
            Text(listOfNotNull(current.stateLabel, current.libraryName, current.providerName).joinToString(" · "))
        }
        if (current.group == AcquisitionGroup.FAILED) {
            P({ classes("as-setting-hint") }) { Text(current.failureText) }
            current.keptFilesText(::formatBytes)?.let { P({ classes("as-setting-hint") }) { Text(it) } }
        }
        if (current.title != null) P({ classes("as-download-release") }) { Text(current.releaseTitle) }
        LoadingState(loaded, "Couldn't load the details.")
        val details = loaded.value
        if (details != null) {
            if (details.files.isNotEmpty()) {
                H3 { Text("Files") }
                if (details.files.any { it.problem == AcquisitionReason.FILES_UNCLEAR }) {
                    val isMovie = current.metadataId?.let { current.episodes.isEmpty() }
                    P({ classes("as-setting-problem") }) { Text(AcquisitionReason.FILES_UNCLEAR.text(isMovie = isMovie)) }
                }
                Ul({ classes("list-unstyled", "mb-2") }) {
                    details.files.forEach { file -> key(file.index) { AcquisitionFileRow(file, current) } }
                }
            }
            if (current.title != null && details.files.any { it.canAssign && it.kind == AcquisitionFileKind.VIDEO }) {
                SettingsButton("Assign files", onClick = onAssignFiles)
            }
            if (details.events.isNotEmpty()) {
                H3 { Text("History") }
                Ul({ classes("list-unstyled") }) {
                    details.events.forEach { event ->
                        key(event.id) { AcquisitionEventRow(event, isTitleShown = false, isReleaseShown = false) }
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
private fun AcquisitionFileRow(
    file: AcquisitionFile,
    acquisition: AcquisitionInfo,
) {
    Li({ classes("as-assigned-file") }) {
        Div({ classes("as-download-release", "is-main") }) { Text(file.path) }
        // Without a title, or before everything is there, nothing was decided about them.
        val isDecided = acquisition.metadataId != null && acquisition.completedAt != null
        Div({ classes("as-setting-hint") }) { Text(file.details(acquisition.episodes, isDecided, ::formatBytes).joinToString(" · ")) }
        file.problemText?.let { Div({ classes("as-setting-problem") }) { Text(it) } }
    }
}
