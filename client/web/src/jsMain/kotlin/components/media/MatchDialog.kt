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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.activity.BiIcon
import anystream.presentation.manage.MatchFinderModel
import anystream.presentation.manage.MatchKind
import anystream.presentation.manage.MatchOption
import anystream.screens.CancelButton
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

/** Lets the user choose what a title is, when it wasn't found or something else was. */
@Composable
internal fun MatchDialog(model: MatchFinderModel) {
    Dialog("Fix match", model.onDismiss) {
        Div({ classes("as-match-search") }) {
            Form(attrs = {
                classes("as-match-query")
                addEventListener("submit") {
                    it.preventDefault()
                    model.onSearch()
                }
            }) {
                SearchField(model.kind.titleLabel, model.title, model.onTitleChange)
                model.kind.creatorLabel?.let { SearchField(it, model.creator, model.onCreatorChange) }
                Button({
                    type(ButtonType.Submit)
                    if (!model.canSearch) disabled()
                }) { Text("Search") }
            }
            val options = model.options
            // That nothing was found is no failure.
            val isEmpty = options?.isEmpty() == true
            if (!isEmpty) model.message?.let { DialogError(it) }
            Div({
                classes("as-match-results")
                attr("aria-busy", model.isBusy.toString())
                attr("aria-live", "polite")
            }) {
                if (options == null && model.isBusy) MediaLoading("Searching")
                if (isEmpty) model.message?.let { P({ classes("as-match-empty") }) { Text(it) } }
                options.orEmpty().forEach { MatchButton(it, model.kind, isEnabled = !model.isChoosing) }
            }
        }
        Div({ classes("as-dialog-actions") }) {
            if (model.kind.canFindAutomatically) {
                Button({
                    classes("as-btn-secondary")
                    type(ButtonType.Button)
                    if (model.isChoosing) disabled()
                    onClick { model.onFindAutomatically() }
                }) { Text("Find automatically") }
            }
            CancelButton(model.onDismiss)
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
    option: MatchOption,
    kind: MatchKind,
    isEnabled: Boolean,
) {
    val details = listOfNotNull(option.detail.ifEmpty { null }, "Current match".takeIf { option.isCurrent }).joinToString(" · ")
    Button({
        classes("as-match-candidate")
        type(ButtonType.Button)
        attr("aria-label", listOf("Select ${option.title}", details).filter(String::isNotEmpty).joinToString(", "))
        if (option.isCurrent) attr("aria-current", "true")
        if (!isEnabled) disabled()
        onClick { option.onChoose() }
    }) {
        Span({ classes(listOfNotNull("as-match-poster", "is-square".takeIf { !kind.hasPoster })) }) {
            // Not every album has the cover that is asked for.
            var isMissing by remember(option.pictureUrl) { mutableStateOf(false) }
            val pictureUrl = option.pictureUrl
            if (pictureUrl == null || isMissing) {
                BiIcon(kind.icon)
            } else {
                Img(pictureUrl, "") {
                    attr("loading", "lazy")
                    // Nobody there has to know where the server is.
                    attr("referrerpolicy", "no-referrer")
                    addEventListener("error") { isMissing = true }
                }
            }
        }
        Span({ classes("as-match-copy") }) {
            Span({ classes("as-match-title") }) { Text(option.title) }
            Span({ classes("as-match-meta") }) { Text(details) }
        }
        BiIcon(if (option.isCurrent) "bi-check-lg" else "bi-chevron-right")
    }
}

private val MatchKind.icon: String
    get() = when (this) {
        MatchKind.BOOK -> "bi-book"
        MatchKind.ALBUM -> "bi-disc"
        MatchKind.ARTIST -> "bi-person"
        MatchKind.SHOW -> "bi-tv"
    }
