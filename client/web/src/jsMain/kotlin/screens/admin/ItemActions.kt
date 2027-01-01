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
package anystream.screens.admin

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.client.util.CommandAction
import anystream.client.util.ProblemFix
import anystream.client.util.text
import anystream.components.LocalToaster
import anystream.components.ToastAction
import anystream.components.activity.BiIcon
import anystream.components.media.DOWNLOAD_FILE
import anystream.components.media.rememberFileDownload
import anystream.components.settings.RenameDialog
import anystream.components.submit
import anystream.models.MediaKind
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import anystream.models.api.RenameScope
import anystream.models.api.fileName
import anystream.models.api.isDisc
import anystream.presentation.rename.rememberRenameBrowser
import anystream.screens.settings.fileAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.*
import org.jetbrains.compose.web.dom.*

@Composable
fun ItemActions(
    item: ItemSummaryView,
    /** Files of shows get episodes and all others a title. */
    isEpisode: Boolean,
    canRename: Boolean,
    matching: Boolean,
    onMatchingChange: (Boolean) -> Unit,
    onChanged: suspend () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var query by remember(item.mediaLinkId) { mutableStateOf(item.metadataTitle ?: item.fileName.toSearchText()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var candidates by remember { mutableStateOf<List<ItemMatchCandidate>?>(null) }

    fun run(action: suspend () -> Unit) {
        scope.launch {
            busy = true
            error = null
            try {
                action()
            } catch (
                e: CancellationException,
            ) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't complete the request. Try again."
            } finally {
                busy = false
            }
        }
    }

    val onDownload = rememberFileDownload().takeUnless { item.isDisc }
    val processing = item.verbState == ItemVerbState.IN_FLIGHT
    val fixes = item.problems.map { it.code.text().fix }
    if (item.problems.isEmpty()) {
        P({ classes("as-item-guidance") }) {
            Text(
                when (item.verbState) {
                    ItemVerbState.UNMATCHED -> "No matching title found. Choose the correct one."
                    ItemVerbState.BROKEN -> "Processing couldn't finish. Check the file or service, then retry."
                    ItemVerbState.IN_FLIGHT -> "This file is being processed. Its status will update automatically."
                    else -> "This file is ready to watch. You can change its match if the title is incorrect."
                },
            )
        }
    }
    var renaming by remember(item.mediaLinkId) { mutableStateOf(false) }
    val library = item.libraryId
    if (renaming && library != null) {
        val browser = rememberRenameBrowser(
            client,
            RenameScope(library, fileId = item.mediaLinkId),
            unmatched = item.metadataId == null,
        ) {
            renaming = false
            run { onChanged() }
        }
        RenameDialog(browser)
    }
    Div({ classes("as-item-actions") }) {
        if (canRename && library != null && !item.isDisc) {
            Button({
                if (busy || processing) disabled()
                onClick { renaming = true }
            }) { Text(if (item.metadataId == null) "Improve match" else "Rename file") }
        }
        if (ProblemFix.Match !in fixes || (matching && !isEpisode)) {
            Button({
                classes("as-item-primary-action")
                if (busy || processing) disabled()
                attr("aria-expanded", matching.toString())
                onClick { onMatchingChange(!matching) }
            }) {
                BiIcon("bi-search")
                Text(
                    if (isEpisode) {
                        "Choose episode"
                    } else if (matching) {
                        "Close matching"
                    } else {
                        "Choose match"
                    },
                )
            }
        }
        if (item.verbState != ItemVerbState.HEALTHY && ProblemFix.Retry !in fixes) {
            Button({
                if (busy || processing) disabled()
                onClick {
                    run {
                        toaster.submit(
                            CommandAction.RetryProcessing,
                            item.metadataTitle ?: item.fileName,
                            ToastAction("View file status", fileAddress(item.mediaLinkId.value)),
                        ) { client.activity.retryItem(item.mediaLinkId) }
                        onChanged()
                    }
                }
            }) {
                BiIcon("bi-arrow-clockwise")
                Text("Retry processing")
            }
        }
        onDownload?.let { download ->
            Button({ onClick { download(item.mediaLinkId) } }) {
                BiIcon("bi-download")
                Text(DOWNLOAD_FILE)
            }
        }
    }
    error?.let {
        P({
            classes("as-item-error")
            attr("role", "alert")
        }) { Text(it) }
    }
    if (matching && isEpisode) {
        EpisodePickerDialog(item.mediaLinkId, item.fileName, onDone = { onChanged() }, onClose = { onMatchingChange(false) })
    } else if (matching) {
        Div({ classes("as-match-search") }) {
            H3 { Text("Find the correct title") }
            P { Text("Search by title, then select the result that belongs to this file.") }
            Form(attrs = {
                classes("as-match-query")
                onSubmit {
                    it.preventDefault()
                    if (!busy && query.isNotBlank()) run { candidates = client.activity.matches(item.mediaLinkId, query) }
                }
            }) {
                Div {
                    Label(forId = "match-query") { Text("Title") }
                    Input(InputType.Text) {
                        id("match-query")
                        value(query)
                        placeholder("Search titles…")
                        onInput { query = it.value }
                    }
                }
                Button({
                    type(ButtonType.Submit)
                    if (busy || query.isBlank()) disabled()
                }) { Text("Search") }
            }
            Div({
                classes("as-match-results")
                attr("aria-busy", busy.toString())
                attr("aria-live", "polite")
            }) {
                if (busy) {
                    Div({ classes("as-match-loading") }) {
                        Div({ classes("spinner-border", "spinner-border-sm") })
                        Text("Working…")
                    }
                }
                if (!busy && candidates?.isEmpty() == true) {
                    P({ classes("as-match-empty") }) { Text("No matches found. Check the spelling or try another title.") }
                }
                candidates.orEmpty().forEach { candidate ->
                    MatchCandidate(candidate, isEnabled = !busy) {
                        run {
                            if (toaster.submit(
                                    CommandAction.Match,
                                    candidate.title,
                                    ToastAction("View file status", fileAddress(item.mediaLinkId.value)),
                                ) { client.activity.matchItem(item.mediaLinkId, candidate.remoteId) }
                            ) {
                                onMatchingChange(false)
                            }
                            onChanged()
                        }
                    }
                }
            }
        }
    }
}

private val YEAR_AND_TAGS = Regex("""\s*[(\[{].*$""")

/** Like "Dune" for "Dune (2021).mkv". */
private fun String.toSearchText(): String = substringBeforeLast('.').let { it.replace(YEAR_AND_TAGS, "").ifBlank { it } }

@Composable
internal fun MatchPoster(posterUrl: String?) {
    var failed by remember(posterUrl) { mutableStateOf(false) }
    Span({ classes("as-match-poster") }) {
        if (posterUrl != null && !failed) {
            Img(src = posterUrl, alt = "") {
                attr("loading", "lazy")
                ref { element ->
                    element.onerror = { _, _, _, _, _ ->
                        failed = true
                        null
                    }
                    onDispose { element.onerror = null }
                }
            }
        } else {
            BiIcon("bi-film")
        }
    }
}
