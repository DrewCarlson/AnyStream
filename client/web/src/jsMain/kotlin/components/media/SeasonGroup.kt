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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.Dialog
import anystream.components.activity.BiIcon
import anystream.components.settings.QuestionDialog
import anystream.presentation.policies.SeasonGroupModel
import anystream.presentation.policies.SeasonGroupsModel
import anystream.screens.ShowFeedback
import anystream.screens.settings.sections.SettingsButton
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** A small button with the release group that the season follows, once for each version. */
@Composable
internal fun SeasonGroups(model: SeasonGroupsModel) {
    ShowFeedback(model.feedback)
    val versions = model.versions.filter { it.isShown }
    if (versions.isEmpty()) return
    Div({ classes("as-season-groups") }) {
        versions.forEach { version -> key(version.versionId.value) { SeasonGroupButton(version) } }
    }
}

@Composable
private fun SeasonGroupButton(model: SeasonGroupModel) {
    var isChanging by remember { mutableStateOf(false) }
    Button({
        classes("as-btn-secondary", "as-season-group")
        type(ButtonType.Button)
        attr("aria-haspopup", "dialog")
        attr("aria-label", model.buttonLabel)
        title("Release group")
        if (model.isBusy) disabled()
        onClick { isChanging = true }
    }) {
        BiIcon("bi-people")
        Span { Text(model.buttonText) }
    }
    if (isChanging) ChangeGroupDialog(model) { isChanging = false }
    model.question?.let { QuestionDialog(it) }
}

@Composable
private fun ChangeGroupDialog(
    model: SeasonGroupModel,
    onClose: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    Dialog(model.changeLabel, onClose) {
        Div({ classes("as-season-group-state") }) {
            H3 {
                Text(model.title)
                model.label?.let {
                    Text(" ")
                    Span({ classes("as-label") }) { Text(it) }
                }
            }
            P({ classes("as-setting-hint") }) { Text(model.text) }
            model.replace?.let { replace ->
                SettingsButton(replace.title, isEnabled = replace.isEnabled && !replace.isBusy) {
                    onClose()
                    replace.onRun()
                }
            }
        }
        Div({
            classes("as-options")
            attr("role", "group")
            attr("aria-label", "Groups")
        }) {
            model.options.forEach { option ->
                key(option.id) {
                    Button({
                        classes("as-option")
                        type(ButtonType.Button)
                        attr("aria-pressed", option.isSelected.toString())
                        onClick {
                            onClose()
                            option.onSelect()
                        }
                    }) {
                        Span({ classes("as-setting-text", "as-setting-label") }) { Text(option.name) }
                        if (option.isSelected) BiIcon("bi-check-lg")
                    }
                }
            }
        }
        Form(attrs = {
            classes("as-dialog-part")
            addEventListener("submit") {
                it.preventDefault()
                if (name.isNotBlank()) {
                    onClose()
                    model.onEnterGroup(name)
                }
            }
        }) {
            Label(null, { classes("as-dialog-field") }) {
                Text("Another group")
                Input(InputType.Text) {
                    classes("form-control")
                    value(name)
                    attr("autocomplete", "off")
                    attr("autocapitalize", "off")
                    attr("spellcheck", "false")
                    onInput { name = it.value }
                }
            }
            Div({ classes("as-dialog-actions") }) {
                Button({
                    classes("as-btn-secondary")
                    type(ButtonType.Button)
                    onClick { onClose() }
                }) { Text("Cancel") }
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (name.isBlank()) disabled()
                }) { Text("Follow this group") }
            }
        }
    }
}
