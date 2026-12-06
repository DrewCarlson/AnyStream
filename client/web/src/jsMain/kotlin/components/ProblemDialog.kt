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
package anystream.components

import androidx.compose.runtime.Composable
import anystream.models.ProblemType
import anystream.models.api.MAX_PROBLEM_TEXT_LENGTH
import anystream.presentation.problem.ProblemFormModel
import anystream.presentation.problem.label
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea

/** Lets the user report what is wrong with a title or file. */
@Composable
internal fun ProblemDialog(model: ProblemFormModel) {
    Dialog(if (model.isSent) "Problem reported" else "Report a problem", model.onDismiss) {
        // The player listens to the keys of the whole page.
        Div({ onKeyDown { it.stopPropagation() } }) { if (model.isSent) ProblemSent(model) else ProblemForm(model) }
    }
}

@Composable
private fun ProblemSent(model: ProblemFormModel) {
    P({ attr("role", "status") }) { Text("You find the answer under Problem reports in the menu with your name.") }
    Div({ classes("as-dialog-actions") }) {
        Button({
            classes("as-btn-primary")
            type(ButtonType.Button)
            onClick { model.onDismiss() }
            // The button that had the focus is gone, and the player would get the next key.
            ref { button ->
                button.focus()
                onDispose { }
            }
        }) { Text("Close") }
    }
}

@Composable
private fun ProblemForm(model: ProblemFormModel) {
    Form(attrs = {
        addEventListener("submit") {
            it.preventDefault()
            model.onSend()
        }
    }) {
        Label(null, { classes("as-dialog-field", "mb-3") }) {
            Text("What is the problem?")
            Select({
                classes("form-select")
                onChange { event -> ProblemType.entries.find { it.name == event.value }?.let(model.onTypeChanged) }
            }) {
                if (model.type == null) Option("", { selected() }) { Text("Choose…") }
                ProblemType.entries.forEach { type ->
                    Option(type.name, { if (type == model.type) selected() }) { Text(type.label) }
                }
            }
        }
        Label(null, { classes("as-dialog-field") }) {
            Text("What is wrong?")
            TextArea(model.text) {
                classes("form-control")
                attr("rows", "4")
                maxLength(MAX_PROBLEM_TEXT_LENGTH)
                onInput { model.onTextChanged(it.value) }
            }
        }
        model.error?.let { error ->
            P({
                classes("text-danger", "mt-3", "mb-0")
                attr("role", "alert")
            }) { Text(error) }
        }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { model.onDismiss() }
            }) { Text("Cancel") }
            Button({
                classes("as-btn-primary")
                type(ButtonType.Submit)
                if (!model.canSend) disabled()
            }) { Text(if (model.isSending) "Sending…" else "Send") }
        }
    }
}
