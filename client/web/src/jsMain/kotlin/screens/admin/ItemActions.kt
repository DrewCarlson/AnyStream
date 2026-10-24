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
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.show
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.*
import org.jetbrains.compose.web.dom.*

@Composable
fun ItemActions(
    item: ItemSummaryView,
    onChanged: suspend () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var matching by remember(item.mediaLinkId) { mutableStateOf(false) }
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
                error = e.message ?: "Request failed. Try again."
            } finally {
                busy = false
            }
        }
    }

    if (item.verbState != ItemVerbState.HEALTHY) {
        P {
            Text(
                if (item.verbState == ItemVerbState.UNMATCHED) {
                    "Choose the correct title for this file."
                } else {
                    "Check that the file is accessible, then retry processing or choose a different match."
                },
            )
        }
    }
    Div({ classes("as-item-actions") }) {
        Button({
            if (busy) disabled()
            onClick {
                run {
                    toaster.show(client.activity.retryItem(item.mediaLinkId))
                    onChanged()
                }
            }
        }) { Text("Retry processing") }
        Button({
            if (busy) disabled()
            onClick { matching = !matching }
        }) { Text("Choose match") }
    }
    error?.let {
        P({
            classes("as-item-error")
            attr("role", "alert")
        }) { Text(it) }
    }
    if (matching) {
        Div({ classes("as-match-search") }) {
            Label(forId = "match-query") { Text("Movie or series title") }
            Input(InputType.Text) {
                id("match-query")
                value(query)
                onInput { query = it.value }
            }
            Button({
                if (busy || query.isBlank()) disabled()
                onClick { run { candidates = client.activity.matches(item.mediaLinkId, query) } }
            }) { Text(if (busy) "Searching…" else "Search") }
            P { Text("For episodes, use the filename's season and episode, or enter them below.") }
            Label(forId = "match-season") { Text("Season (optional)") }
            Input(InputType.Number) {
                id("match-season")
                min("0")
                value(season)
                onInput { season = it.value?.toString().orEmpty() }
            }
            Label(forId = "match-episode") { Text("Episode (optional)") }
            Input(InputType.Number) {
                id("match-episode")
                min("1")
                value(episode)
                onInput { episode = it.value?.toString().orEmpty() }
            }
            if (candidates?.isEmpty() == true) P { Text("No matches found. Try another title.") }
            candidates.orEmpty().forEach { candidate ->
                Button({
                    classes("as-match-candidate")
                    if (busy) disabled()
                    onClick {
                        run {
                            var remote = candidate.remoteId
                            if (remote.contains(":tv:") && (season.isNotBlank() || episode.isNotBlank())) {
                                val s = season.toIntOrNull()?.takeIf { it >= 0 } ?: error("Enter a valid season")
                                val e = episode.toIntOrNull()?.takeIf { it > 0 } ?: error("Enter a valid episode")
                                remote += "-$s-$e"
                            }
                            toaster.show(client.activity.matchItem(item.mediaLinkId, remote))
                            matching = false
                            onChanged()
                        }
                    }
                }) { Text(candidate.title + (candidate.year?.let { " ($it)" } ?: "")) }
            }
        }
    }
}
