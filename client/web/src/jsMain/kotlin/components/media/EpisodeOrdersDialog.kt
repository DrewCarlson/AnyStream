/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.components.Dialog
import anystream.models.api.EpisodeOrderSource
import anystream.presentation.media.EpisodeOrdersModel
import anystream.presentation.media.label
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Hr
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** Lets the user choose how the episodes of a show are arranged. */
@Composable
internal fun EpisodeOrdersDialog(model: EpisodeOrdersModel) {
    Dialog("Episode order", model.onDismiss) {
        // Screen readers only announce changes of its text. It stays in view with many orders.
        P({
            classes("as-media-muted", "as-dialog-status")
            attr("role", "status")
        }) {
            Text(if (model.isUpdating) "Updating episodes…" else model.message ?: "Choose how episodes are sorted into seasons.")
        }
        Div({ attr("aria-busy", model.isUpdating.toString()) }) {
            model.choices.forEach { choice ->
                ChoiceButton(
                    name = choice.name,
                    detail = choice.detail,
                    icon = "check-lg".takeIf { choice.isSelected },
                    isEnabled = !model.isUpdating,
                    isSelected = choice.isSelected,
                ) { model.onChoose(choice) }
            }
            model.onMatchFiles?.let {
                Hr({ classes("my-2") })
                ChoiceButton(
                    "Match files again",
                    if (model.isMatched) "Your files use this order now" else "If your file names are numbered in this order",
                    "arrow-repeat",
                    !model.isUpdating && !model.isMatched,
                    onClick = it,
                )
            }
        }
        model.sources.forEach { source -> P({ classes("as-media-muted", "mt-3", "mb-0") }) { OrderSourceLink(source) } }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { model.onDismiss() }
            }) { Text("Close") }
        }
    }
}

/** @param isSelected null when it isn't a choice. */
@Composable
private fun ChoiceButton(
    name: String,
    detail: String,
    icon: String?,
    isEnabled: Boolean,
    isSelected: Boolean? = null,
    onClick: () -> Unit,
) {
    Button({
        classes("as-playlist-choice")
        type(ButtonType.Button)
        isSelected?.let { attr("aria-pressed", it.toString()) }
        // It keeps the focus while the episodes are moved.
        if (!isEnabled) attr("aria-disabled", "true")
        onClick { if (isEnabled) onClick() }
    }) {
        Span {
            Text(name)
            Span({ classes("d-block", "as-media-muted") }) { Text(detail) }
        }
        icon?.let { MediaIcon(it) }
    }
}

/** The words that the source asks for, with a link to it. */
@Composable
internal fun OrderSourceLink(source: EpisodeOrderSource) {
    val url = source.url
    if (url == null) {
        Text(source.label)
    } else {
        A(url, {
            attr("target", "_blank")
            attr("rel", "noopener noreferrer")
        }) { Text(source.label) }
    }
}
