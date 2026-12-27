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
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.ToastLevel
import anystream.components.media.MediaDetails
import anystream.components.media.toDownloadTitle
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.MetadataId
import anystream.models.api.AcquisitionAction
import anystream.models.api.AcquisitionEvent
import anystream.models.api.AcquisitionFile
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionsResponse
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
import anystream.presentation.server.group
import anystream.presentation.server.isAcceptable
import anystream.presentation.server.label
import anystream.presentation.server.openFailures
import anystream.presentation.server.percentDone
import anystream.presentation.server.problemText
import anystream.presentation.server.stateLabel
import anystream.presentation.server.text
import anystream.presentation.server.title
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.settings.sections.formatBytes
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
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

/** What isn't finished yet, with problems first. */
@Composable
internal fun DownloadQueue(
    response: AcquisitionsResponse,
    events: List<AcquisitionEvent>,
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
    var isOpening by remember { mutableStateOf(false) }
    var withFiles by remember { mutableStateOf<AcquisitionInfo?>(null) }
    var withDetails by remember { mutableStateOf<AcquisitionInfo?>(null) }
    var toRemove by remember { mutableStateOf<AcquisitionInfo?>(null) }

    fun change(
        failure: String,
        acquisition: AcquisitionInfo,
        request: suspend () -> Unit,
    ) {
        if (acquisition.id in changing) return
        changing += acquisition.id
        scope.launch {
            try {
                request()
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

    fun addAgain(id: MetadataId) {
        if (isOpening) return
        isOpening = true
        scope.launch {
            try {
                toAdd = MediaDetails(client.library.lookupMedia(id)).toDownloadTitle()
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
                change("Couldn't replace the file", acquisition) { client.acquisitions.retry(acquisition.id, replacesFile = true) }
            }

            AcquisitionAction.REMOVE -> {
                toRemove = acquisition
            }

            // A link, see the row.
            AcquisitionAction.SET_UP_IMPORT, null -> {}
        }
    }

    val clients = response.clients
    val acquisitions = response.acquisitions
    val failures = remember(events) { events.openFailures(Clock.System.now()) }
    val onlyClient = clients.singleOrNull()
    if (acquisitions.isEmpty() && failures.isEmpty() && onlyClient?.isWorking == false) {
        ErrorState(onlyClient.problem.title(onlyClient.name), onlyClient.problem?.advice(onlyClient.type, reader), retry)
        if (canConfigure) DownloadSettingsLink()
        return
    }
    if (hasFailed) ErrorBar("Couldn't update your downloads.", retry)
    ClientFailures(clients, reader, canConfigure, retry)
    if (acquisitions.none { it.action == AcquisitionAction.SET_UP_IMPORT }) FileNamesHint(canConfigure)
    if (acquisitions.isEmpty() && failures.isEmpty()) {
        // Without an answer, nobody knows.
        if (clients.isEmpty() || clients.any { it.isWorking }) {
            EmptyState(
                icon = "bi-download",
                title = "Nothing is downloading",
                body = "Downloads for a movie or show are added to your library automatically.",
            )
        }
        return
    }
    val groups = acquisitions.groupBy { it.group }
    AcquisitionGroup.entries.forEach { group ->
        val shown = groups[group] ?: return@forEach
        key(group) {
            SettingsGroup(group.label) {
                Ul({ classes("list-unstyled") }) {
                    shown.forEach { acquisition ->
                        key(acquisition.id.value) {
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
                            )
                        }
                    }
                }
            }
        }
    }
    if (failures.isNotEmpty()) {
        SettingsGroup("Failed in the last day") {
            Ul({ classes("list-unstyled") }) {
                failures.forEach { event ->
                    key(event.id) {
                        AcquisitionEventRow(event) {
                            val id = event.metadataId
                            val name = event.title ?: event.releaseTitle.orEmpty()
                            if (id != null && clients.isNotEmpty()) {
                                Div({ classes("as-download-action") }) {
                                    SettingsButton("Add download", "Add download for $name", isEnabled = !isOpening) { addAgain(id) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    toAdd?.let { title ->
        AddDownloadDialog(
            title = title,
            canConfigure = canConfigure,
            onAdded = { added ->
                toAdd = null
                toaster.showAdded(added)
                retry()
            },
            onClose = { toAdd = null },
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
    toRemove?.let { acquisition ->
        RemoveAcquisitionDialog(
            acquisition = acquisition,
            onRemove = { withFilesToo ->
                toRemove = null
                change("Couldn't remove the download", acquisition) { client.acquisitions.remove(acquisition.id, withFilesToo) }
            },
            onClose = { toRemove = null },
        )
    }
}

/** Until then all downloads stop before the last step, so it's told before the first one. */
@Composable
private fun FileNamesHint(canConfigure: Boolean) {
    val client = LocalAnyStreamClient.current
    val libraries = rememberLoaded { client.acquisitions.getLibraries() }.value.orEmpty()
    if (libraries.isEmpty() || libraries.any { it.isSetUp }) return
    Div({
        classes("as-setting-row", "mb-3")
        attr("role", "note")
    }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text("Choose how files are named") }
            Div({ classes("as-setting-hint") }) {
                Text(
                    if (canConfigure) {
                        "Downloads are only added to a library when its file names are set up."
                    } else {
                        "Downloads are only added to a library when its file names are set up. Ask a server administrator to do that."
                    },
                )
            }
        }
        if (canConfigure) CardLink(DOWNLOAD_SETTINGS_PAGE, { classes("as-btn-primary") }) { Text("Set up file names") }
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
) {
    val name = acquisition.displayTitle
    val hasTitle = acquisition.title != null
    val progress = acquisition.percentDone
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
            val details = acquisition.details(clientName, ::formatBytes)
            if (details.isNotEmpty()) Div({ classes("as-setting-hint") }) { Text(details.joinToString(" · ")) }
            if (hasTitle) Div({ classes("as-download-release") }) { Text(acquisition.releaseTitle) }
            if (progress != null) {
                Div({
                    classes("as-download-progress")
                    attr("aria-hidden", "true")
                }) { Div({ style { width(progress.percent) } }) }
            }
        }
        ActionButton(acquisition, canConfigure, isEnabled = !isChanging, onSolve)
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
            OverflowMenu(listOf(listOf(details), listOf(remove)), label = "More options for $name", tooltip = "More options")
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
            CardLink(DOWNLOAD_SETTINGS_PAGE, {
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
    onRemove: (withFiles: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var withFiles by remember { mutableStateOf(false) }
    Dialog("Remove download?", onClose) {
        P({ classes("text-break") }) { Text(acquisition.displayTitle) }
        if (acquisition.isBorrowed) {
            P({ classes("as-setting-hint") }) {
                val client = acquisition.clientName ?: "the download client"
                Text("It was in $client before, so it stays there and is only removed from this list.")
            }
        } else {
            Label(null, { classes("as-dialog-check") }) {
                CheckboxInput(checked = withFiles) {
                    classes("form-check-input")
                    onChange { withFiles = it.value }
                }
                Text("Also delete the downloaded files")
            }
            P({ classes("as-setting-hint", "mt-2") }) {
                Text(
                    if (withFiles) {
                        "They will be permanently deleted from the download folder. Files in your library stay."
                    } else {
                        "Files that were already downloaded stay on the server."
                    },
                )
            }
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
