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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.activity.BiIcon
import anystream.models.MetadataId
import anystream.models.api.BookMatch
import anystream.models.api.BookMatchesResponse
import anystream.screens.CancelButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput

/** Lets the user choose which book it is, for books that weren't found or are something else. */
@Composable
internal fun BookMatchDialog(
    id: MetadataId,
    title: String,
    author: String,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    var titleText by remember { mutableStateOf(title) }
    var authorText by remember { mutableStateOf(author) }
    var found by remember { mutableStateOf<BookMatchesResponse?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun request(
        failure: String,
        block: suspend () -> Unit,
    ) {
        if (isBusy) return
        isBusy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = failure
            }
            isBusy = false
        }
    }

    fun search() {
        if (titleText.isBlank()) return
        request("Couldn't search for books. Try again later.") {
            found = client.books.findMatches(id, titleText.trim(), authorText.trim())
        }
    }

    fun choose(match: BookMatch?) =
        request("Couldn't change the match. Try again later.") {
            client.books.chooseMatch(id, match)
            onClose()
        }

    LaunchedEffect(Unit) { search() }

    Dialog("Fix match", onClose) {
        Div({ classes("as-match-search") }) {
            Form(attrs = {
                classes("as-match-query")
                addEventListener("submit") {
                    it.preventDefault()
                    search()
                }
            }) {
                SearchField("Title", titleText) { titleText = it }
                SearchField("Author", authorText) { authorText = it }
                Button({
                    type(ButtonType.Submit)
                    if (isBusy || titleText.isBlank()) disabled()
                }) { Text("Search") }
            }
            error?.let { DialogError(it) }
            Div({
                classes("as-match-results")
                attr("aria-busy", isBusy.toString())
                attr("aria-live", "polite")
            }) {
                val response = found
                if (response == null && isBusy) MediaLoading("Searching")
                if (response?.matches?.isEmpty() == true && !isBusy) {
                    P({ classes("as-match-empty") }) { Text("No matches found. Check the spelling or leave out the author.") }
                }
                response?.matches.orEmpty().forEach { match ->
                    MatchButton(match, isCurrent = match.workId == response?.currentWorkId, isEnabled = !isBusy) { choose(match) }
                }
            }
        }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                if (isBusy) disabled()
                onClick { choose(null) }
            }) { Text("Find automatically") }
            CancelButton(onClose)
        }
    }
}

@Composable
private fun SearchField(
    label: String,
    text: String,
    onChange: (String) -> Unit,
) {
    Div {
        Label(null) {
            Text(label)
            TextInput(text) { onInput { onChange(it.value) } }
        }
    }
}

@Composable
private fun MatchButton(
    match: BookMatch,
    isCurrent: Boolean,
    isEnabled: Boolean,
    onChoose: () -> Unit,
) {
    val details = listOfNotNull(
        match.authors.joinToString().ifEmpty { null },
        match.year?.toString(),
        "Current match".takeIf { isCurrent },
    ).joinToString(" · ")
    Button({
        classes("as-match-candidate")
        type(ButtonType.Button)
        attr("aria-label", listOf("Select ${match.title}", details).filter(String::isNotEmpty).joinToString(", "))
        if (isCurrent) attr("aria-current", "true")
        if (!isEnabled) disabled()
        onClick { onChoose() }
    }) {
        Span({ classes("as-match-poster") }) {
            val coverUrl = match.coverUrl
            if (coverUrl == null) {
                BiIcon("bi-book")
            } else {
                Img(coverUrl, "") {
                    attr("loading", "lazy")
                    // Nobody there has to know where the server is.
                    attr("referrerpolicy", "no-referrer")
                }
            }
        }
        Span({ classes("as-match-copy") }) {
            Span({ classes("as-match-title") }) { Text(match.title) }
            Span({ classes("as-match-meta") }) { Text(details) }
        }
        BiIcon(if (isCurrent) "bi-check-lg" else "bi-chevron-right")
    }
}
