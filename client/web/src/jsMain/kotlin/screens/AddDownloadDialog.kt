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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.api.AcquisitionsException
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.IconButton
import anystream.components.activity.BiIcon
import anystream.components.activity.Disclosure
import anystream.components.media.readBytes
import anystream.components.settings.focusInPlace
import anystream.components.settings.hasLostFocus
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AddAcquisitionBody
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ImportDownloadBody
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.presentation.releases.DownloadTargetState
import anystream.presentation.releases.DownloadTitle
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.downloadsExplanation
import anystream.presentation.server.title
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLQueryComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.files.File
import kotlin.io.encoding.Base64

/**
 * Adds a link or a file, for a title that everything else then happens for by itself.
 *
 * @param title the one whose page it's opened from.
 * @param needsTitle whether the user can't see downloads without a title.
 */
@Composable
internal fun AddDownloadDialog(
    title: DownloadTitle? = null,
    needsTitle: Boolean = false,
    canConfigure: Boolean,
    onAdded: (AcquisitionInfo?) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val target = remember { DownloadTargetState(title) }
    var added by remember { mutableStateOf<AcquisitionInfo?>(null) }
    var password by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var file by remember { mutableStateOf<File?>(null) }
    var seeds by remember { mutableStateOf<Boolean?>(null) }
    // Not at the start, when the dialog chooses.
    var movesFocus by remember { mutableStateOf(false) }
    var fileError by remember { mutableStateOf<String?>(null) }
    val hasTitle = target.title != null
    val canSeed = hasTitle && if (file == null) link.isNotBlank() && !link.isNzbAddress else file?.isNzb == false
    DownloadDialog(
        heading = if (title == null) "Add download" else "Add download for ${title.name}",
        confirmLabel = "Add",
        target = target,
        canConfirm = (file != null || link.isNotBlank()) && (hasTitle || !needsTitle),
        onConfirm = {
            val chosen = file
            val content = chosen?.let { Base64.encode(it.readBytes()) }
            val address = link.trim().takeIf { chosen == null }
            val goal = target.toTarget(client)
            val secret = password.trim().takeIf { it.isNotEmpty() && chosen?.isNzb == true }
            when {
                goal != null -> {
                    val body = AddAcquisitionBody(
                        target = goal,
                        link = address,
                        file = content,
                        fileName = chosen?.name,
                        password = secret,
                        seeds = seeds.takeIf { canSeed },
                        replacedFiles = target.replacedFiles,
                    )
                    added = client.acquisitions.add(body)
                }

                chosen != null && content != null -> {
                    client.serverDownloads.addFile(chosen.name, content, secret)
                }

                else -> {
                    client.serverDownloads.addLink(address.orEmpty())
                }
            }
        },
        onDone = { onAdded(added) },
        onClose = onClose,
    ) { isEnabled, onChange ->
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
                    if (movesFocus) takeFocus()
                    onInput {
                        link = it.value
                        fileError = null
                        onChange()
                    }
                }
            }
            FileButton { chosenFile ->
                val isTooLarge = chosenFile.size.toDouble() > MAX_DOWNLOAD_FILE_BYTES
                movesFocus = !isTooLarge
                file = chosenFile.takeIf { !isTooLarge }
                fileError = if (isTooLarge) "${ClientDownloadsProblem.FILE_TOO_LARGE.title()}." else null
                onChange()
            }
        } else {
            Div({ classes("as-setting-row", "as-download") }) {
                BiIcon("bi-file-earmark")
                Div({ classes("as-setting-text") }) { Text(chosen.name) }
                IconButton("bi-x-lg", "Remove file", isEnabled = isEnabled, attrs = { if (movesFocus) takeFocus() }) {
                    file = null
                    password = ""
                    onChange()
                }
            }
            if (chosen.isNzb) {
                Label(null, { classes("as-dialog-field") }) {
                    Text("Password")
                    TextInput(password) {
                        classes("form-control")
                        placeholder("Only if the download has one")
                        attr("autocapitalize", "off")
                        attr("autocomplete", "off")
                        attr("spellcheck", "false")
                        if (!isEnabled) disabled()
                        onInput {
                            password = it.value
                            onChange()
                        }
                    }
                }
            }
        }
        fileError?.let { DialogError(it) }
        Div({ classes("as-dialog-part") }) {
            DownloadTargetFields(target, isFixed = title != null, isEnabled, canConfigure, chosen?.name ?: link.magnetName, onChange)
            if (!hasTitle) {
                P({ classes("as-setting-hint", "mt-2", "mb-0") }) {
                    Text(
                        if (needsTitle) {
                            "Choose what the download is for."
                        } else {
                            "Choose what the download is for, and it's added to your library when it's finished. " +
                                "Without a title, it only stays in the download client."
                        },
                    )
                }
            }
        }
        // Without a title, nothing is stopped or removed.
        if (canSeed) {
            Disclosure("More options") {
                DialogSelect("After the download", SEEDING_CHOICES, seeds, isEnabled) {
                    seeds = it
                    onChange()
                }
                if (seeds == false) {
                    P({ classes("as-setting-hint", "mt-2", "mb-0") }) {
                        Text(
                            "It's removed from the download client once everything is in your library. Torrents of private trackers " +
                                "still seed, unless the client's settings say otherwise.",
                        )
                    }
                }
            }
        }
    }
}

private val SEEDING_CHOICES = listOf(null to "As set for the download client", true to "Seed", false to "Don't seed")

private val File.isNzb: Boolean get() = name.endsWith(".nzb", ignoreCase = true)

/** Others are only recognized by the server. */
private val String.isNzbAddress: Boolean get() = trim().substringBefore('?').endsWith(".nzb", ignoreCase = true)

/** Of a magnet link, which doesn't have to say it. */
private val String.magnetName: String?
    get() {
        val name = substringAfter('?', "").split('&').find { it.startsWith("dn=") } ?: return null
        return try {
            name.removePrefix("dn=").decodeURLQueryComponent(plusIsSpace = true)
        } catch (_: URLDecodeException) {
            null
        }
    }

/** Puts a download that is already in the client into a library. */
@Composable
internal fun ImportDownloadDialog(
    download: ClientDownloadInfo,
    canConfigure: Boolean,
    onImported: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val target = remember { DownloadTargetState(null) }
    DownloadDialog(
        heading = "Import into your library",
        confirmLabel = "Import",
        target = target,
        canConfirm = target.title != null,
        onConfirm = {
            target.toTarget(client)?.let {
                client.acquisitions.assignDownload(download.clientId, download.id, ImportDownloadBody(it, target.replacedFiles))
            }
        },
        onDone = onImported,
        onClose = onClose,
    ) { isEnabled, onChange ->
        P({ classes("as-download-release") }) { Text(download.name) }
        DownloadTargetFields(target, isFixed = false, isEnabled, canConfigure, download.name, onChange)
        P({ classes("as-setting-hint", "mt-3", "mb-0") }) {
            Text(
                if (download.isOwn && download.acquisitionId != null) {
                    "It's added to your library when it's finished. Like other downloads that were added here, it's later removed " +
                        "from the download client, unless the client's settings say otherwise."
                } else {
                    "It's added to your library when it's finished. The server doesn't remove it from the download client."
                },
            )
        }
    }
}

/**
 * @param explain why it didn't work.
 * @param content gets whether it can be changed at the moment, and what to call when it was.
 */
@Composable
internal fun DownloadDialog(
    heading: String,
    confirmLabel: String,
    target: DownloadTargetState,
    canConfirm: Boolean,
    onConfirm: suspend () -> Unit,
    onDone: () -> Unit,
    onClose: () -> Unit,
    explain: (Throwable) -> String = { if (it is AcquisitionsException) it.acquisitionExplanation() else it.downloadsExplanation() },
    content: @Composable (isEnabled: Boolean, onChange: () -> Unit) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    val isPossible = canConfirm && !isWorking && !target.hasNoLibrary && !target.isLoadingFiles

    fun confirm() {
        if (!isPossible) return
        isWorking = true
        error = null
        scope.launch {
            try {
                onConfirm()
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                target.onFailure(e)
                if ((e as? AcquisitionsException)?.problem == AcquisitionProblem.FILES_CHANGED) target.reloadFiles(client)
                error = when {
                    e !is AcquisitionsException -> explain(e)

                    // The field for it is there now, with a usual choice.
                    e.problem == AcquisitionProblem.LIBRARY_REQUIRED && target.choosesLibrary -> "Choose the library for this title."

                    // Told with the title.
                    target.isMissingLibraries || target.hasNoLibrary -> null

                    else -> explain(e)
                }
            } finally {
                isWorking = false
            }
        }
    }

    var button by remember { mutableStateOf<HTMLElement?>(null) }
    var wasWorking by remember { mutableStateOf(false) }
    LaunchedEffect(isWorking) {
        // It was off meanwhile, so it couldn't keep the focus. Without an error, no file was chosen.
        if (wasWorking && !isWorking && hasLostFocus) button?.focusInPlace()
        wasWorking = isWorking
    }
    Dialog(heading, onClose) {
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                confirm()
            }
        }) {
            content(!isWorking) { error = null }
            error?.let { DialogError(it) }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(onClose)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (!isPossible) disabled()
                    ref {
                        button = it
                        onDispose { button = null }
                    }
                }) { Text(if (isWorking) "Working…" else confirmLabel) }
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
