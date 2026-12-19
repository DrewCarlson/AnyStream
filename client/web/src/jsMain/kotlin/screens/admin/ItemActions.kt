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
import anystream.components.submit
import anystream.models.MediaKind
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import anystream.models.api.fileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.*
import org.jetbrains.compose.web.dom.*

@Composable
fun ItemActions(
    item: ItemSummaryView,
    matching: Boolean,
    onMatchingChange: (Boolean) -> Unit,
    onChanged: suspend () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var query by remember(item.mediaLinkId) { mutableStateOf(item.metadataTitle.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var candidates by remember { mutableStateOf<List<ItemMatchCandidate>?>(null) }
    var season by remember { mutableStateOf("") }
    var episode by remember { mutableStateOf("") }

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

    val processing = item.verbState == ItemVerbState.IN_FLIGHT
    val fixes = item.problems.map { it.code.text().fix }
    if (item.problems.isEmpty()) {
        P({ classes("as-item-guidance") }) {
            Text(
                when (item.verbState) {
                    ItemVerbState.UNMATCHED -> "No matching title found. Search for the movie or show and choose the correct result."
                    ItemVerbState.BROKEN -> "Processing couldn't finish. Check the file or service, then retry."
                    ItemVerbState.IN_FLIGHT -> "This file is being processed. Its status will update automatically."
                    else -> "This file is ready to watch. You can change its match if the title is incorrect."
                },
            )
        }
    }
    Div({ classes("as-item-actions") }) {
        if (ProblemFix.Match !in fixes || matching) {
            Button({
                classes("as-item-primary-action")
                if (busy || processing) disabled()
                attr("aria-expanded", matching.toString())
                onClick { onMatchingChange(!matching) }
            }) {
                BiIcon("bi-search")
                Text(if (matching) "Close matching" else "Choose match")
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
                            ToastAction("View file status", "/settings/library/items/${item.mediaLinkId.value}"),
                        ) { client.activity.retryItem(item.mediaLinkId) }
                        onChanged()
                    }
                }
            }) {
                BiIcon("bi-arrow-clockwise")
                Text("Retry processing")
            }
        }
    }
    error?.let {
        P({
            classes("as-item-error")
            attr("role", "alert")
        }) { Text(it) }
    }
    if (matching) {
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
                    Label(forId = "match-query") { Text("Movie or show title") }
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
            if (candidates.orEmpty().any { it.mediaKind == MediaKind.TV }) {
                Div({ classes("as-match-episode") }) {
                    P { Text("Season and episode come from the file name. Enter them here if they are wrong.") }
                    Div {
                        Label(forId = "match-season") { Text("Season (optional)") }
                        Input(InputType.Number) {
                            id("match-season")
                            min("0")
                            value(season)
                            onInput { season = it.value?.toString().orEmpty() }
                        }
                    }
                    Div {
                        Label(forId = "match-episode") { Text("Episode (optional)") }
                        Input(InputType.Number) {
                            id("match-episode")
                            min("1")
                            value(episode)
                            onInput { episode = it.value?.toString().orEmpty() }
                        }
                    }
                }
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
                    P({ classes("as-match-empty") }) { Text("No matches found. Try another title or check the spelling.") }
                }
                candidates.orEmpty().forEach { candidate ->
                    Button({
                        classes("as-match-candidate")
                        attr("aria-label", "Select ${candidate.title}" + (candidate.year?.let { " ($it)" } ?: ""))
                        if (busy) disabled()
                        onClick {
                            var remote = candidate.remoteId
                            if (candidate.mediaKind == MediaKind.TV && (season.isNotBlank() || episode.isNotBlank())) {
                                val s = season.toIntOrNull()?.takeIf { it >= 0 }
                                val e = episode.toIntOrNull()?.takeIf { it > 0 }
                                if (s == null || e == null) {
                                    error = "Enter both the season and the episode, or neither."
                                    return@onClick
                                }
                                remote += "-$s-$e"
                            }
                            run {
                                if (toaster.submit(
                                        CommandAction.Match,
                                        candidate.title,
                                        ToastAction("View file status", "/settings/library/items/${item.mediaLinkId.value}"),
                                    ) { client.activity.matchItem(item.mediaLinkId, remote) }
                                ) {
                                    onMatchingChange(false)
                                }
                                onChanged()
                            }
                        }
                    }) {
                        MatchPoster(candidate)
                        Span({ classes("as-match-copy") }) {
                            Span({ classes("as-match-title") }) { Text(candidate.title) }
                            Span({ classes("as-match-meta") }) {
                                Text(
                                    listOfNotNull(
                                        if (candidate.mediaKind ==
                                            MediaKind.TV
                                        ) {
                                            "Show"
                                        } else {
                                            "Movie"
                                        },
                                        candidate.year,
                                    ).joinToString(" · "),
                                )
                            }
                            Span(
                                { classes("as-match-overview") },
                            ) { Text(candidate.overview?.takeIf { it.isNotBlank() } ?: "No summary available.") }
                        }
                        BiIcon("bi-chevron-right")
                    }
                }
            }
        }
    }
}

@Composable
private fun MatchPoster(candidate: ItemMatchCandidate) {
    var failed by remember(candidate.posterUrl) { mutableStateOf(false) }
    val posterUrl = candidate.posterUrl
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
