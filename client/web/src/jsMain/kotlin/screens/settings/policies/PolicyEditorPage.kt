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
package anystream.screens.settings.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardLink
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.settings.Alert
import anystream.components.settings.AskBeforeUnload
import anystream.components.settings.FooterButton
import anystream.components.settings.QuestionDialog
import anystream.components.settings.SelectInput
import anystream.components.settings.SettingsHeading
import anystream.components.settings.findWith
import anystream.models.api.SettingOption
import anystream.models.api.SettingUnit
import anystream.presentation.policies.POLICY_SETUP
import anystream.presentation.policies.PolicyEditorModel
import anystream.presentation.policies.PolicyEditorPresenter
import anystream.presentation.policies.PolicyEditorProps
import anystream.presentation.policies.PolicyOfferModel
import anystream.presentation.policies.PolicyTimeModel
import anystream.screens.DialogSelect
import anystream.screens.settings.HoldUnsavedChanges
import anystream.screens.settings.overview.BackLink
import anystream.screens.settings.policiesAddress
import anystream.screens.settings.policyAddress
import anystream.screens.settings.sections.LoadingText
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** @param id of the policy, or [anystream.presentation.settings.things.NEW_THING]. */
@Composable
internal fun PolicyEditorPage(
    id: String,
    presenter: PolicyEditorPresenter,
    onDone: (message: String?) -> Unit,
) {
    val model = presenter.model(PolicyEditorProps(id, onDone))
    BackLink(policiesAddress(), "Policies")
    when (model) {
        PolicyEditorModel.Loading -> {
            SettingsHeading("Policy")
            LoadingText()
        }

        is PolicyEditorModel.Failed -> {
            SettingsHeading("Policy")
            PolicyFailure(model.isForbidden, model.onRetry)
        }

        PolicyEditorModel.Unsupported -> {
            LeaveUnsupported()
        }

        is PolicyEditorModel.Ready -> {
            HoldUnsavedChanges(model.hasChanges, policyAddress(id), onDiscard = {})
            AskBeforeUnload(model.hasChanges)
            Editor(model)
            model.question?.let { QuestionDialog(it) }
            model.offer?.let { OfferDialog(it) }
        }
    }
}

@Composable
private fun Editor(model: PolicyEditorModel.Ready) {
    SettingsHeading(model.title, model.text) {
        Div({ classes("as-setting-actions") }) {
            CardLink(policyAddress(POLICY_SETUP), { classes("as-btn-secondary") }) { Text("Set up with questions") }
            Button({
                classes("as-btn-primary")
                attr("type", "button")
                if (!model.canSave) disabled()
                onClick { model.onSave() }
            }) { Text(if (model.isSaving) "Saving…" else "Save") }
        }
    }
    model.error?.let { DialogError(it) }
    model.notice?.let { Alert(it) }
    // The styles put them next to each other when there is space for both.
    Div({ classes("as-policy") }) {
        Div({ classes("as-policy-columns") }) {
            Div {
                if (model.isNew) {
                    Div({ classes("as-policy-start") }) {
                        NameField(model)
                        if (model.starts.isNotEmpty()) {
                            DialogSelect(
                                "Start with",
                                model.starts.map { it.id to it.name },
                                model.starts.find { it.isSelected }?.id,
                            ) { id ->
                                model.starts
                                    .find { it.id == id }
                                    ?.onSelect
                                    ?.invoke()
                            }
                        }
                    }
                }
                Items(model)
                Section({
                    classes("as-settings-group")
                    attr("aria-labelledby", "policy-times")
                }) {
                    H2({ id("policy-times") }) { Text("Waiting and replacing") }
                    model.times.forEach { key(it.id) { TimeRow(it) } }
                }
                if (!model.isNew) Div({ classes("as-policy-start") }) { NameField(model) }
                model.delete?.let { delete ->
                    Div({ classes("as-policy-delete") }) {
                        FooterButton(delete.title, delete.isEnabled && !delete.isBusy, delete.isDangerous, onClick = delete.onRun)
                        delete.help?.let { P({ classes("as-setting-hint") }) { Text(it) } }
                    }
                }
            }
            PolicyPreview(model.preview)
        }
    }
}

@Composable
private fun NameField(model: PolicyEditorModel.Ready) {
    val error = model.nameError
    Label(null, { classes("as-dialog-field") }) {
        Text("Name")
        Input(InputType.Text) {
            classes("form-control")
            value(model.name)
            attr("autocomplete", "off")
            if (error != null) {
                attr("aria-invalid", "true")
                attr("aria-describedby", "policy-name-error")
            }
            onInput { model.onName(it.value) }
        }
    }
    if (error != null) {
        Div({
            classes("as-setting-problem")
            id("policy-name-error")
        }) { Text(error) }
    }
}

@Composable
private fun Items(model: PolicyEditorModel.Ready) {
    var openId by remember { mutableStateOf<Int?>(null) }
    var isAdding by remember { mutableStateOf(false) }
    LaunchedEffect(model.addedId) {
        val added = model.addedId ?: return@LaunchedEffect
        openId = added
        // The dialog has given the focus back by then.
        document.body?.findWith(POLICY_ITEM, "$added")?.focus()
    }
    Section({
        classes("as-settings-group")
        attr("aria-labelledby", "policy-items")
    }) {
        H2({ id("policy-items") }) { Text("What matters to you") }
        P({ classes("as-setting-hint") }) {
            Text("The more important an item, the more it counts. Several smaller ones can outweigh a bigger one.")
        }
        Ul({ classes("as-policy-items") }) {
            model.items.forEach { item ->
                key(item.id) {
                    PolicyItemView(item, isOpen = openId == item.id) { openId = item.id.takeIf { openId != item.id } }
                }
            }
        }
        model.keptText?.let { P({ classes("as-setting-hint") }) { Text(it) } }
        if (model.addable.isNotEmpty()) {
            Button({
                classes("as-btn-secondary", "as-policy-add")
                attr("type", "button")
                attr("aria-haspopup", "dialog")
                onClick { isAdding = true }
            }) { Text("Add another item") }
        }
    }
    if (isAdding) PolicyOptionsDialog("Add another item", model.addable) { isAdding = false }
}

@Composable
private fun TimeRow(time: PolicyTimeModel) {
    val id = "policy-time-${time.id.lowercase()}"
    Div({
        classes("as-setting-row")
        if (!time.isUsed) classes("is-unused")
    }) {
        Div({ classes("as-setting-text") }) {
            Div({
                classes("as-setting-label")
                id(id)
            }) { Text(time.title) }
            Div({
                classes("as-setting-hint")
                id("$id-help")
            }) { Text(time.help) }
            time.error?.let {
                Div({
                    classes("as-setting-problem")
                    id("$id-error")
                }) { Text(it) }
            }
        }
        Div({ classes("as-setting-control") }) {
            Div({ classes("as-number") }) {
                Input(InputType.Text) {
                    classes("form-control", "is-number")
                    value(time.amount)
                    attr("inputmode", "decimal")
                    attr("autocomplete", "off")
                    attr("aria-labelledby", id)
                    attr("aria-describedby", if (time.error == null) "$id-help" else "$id-error")
                    if (time.error != null) attr("aria-invalid", "true")
                    onInput { time.onAmount(it.value) }
                }
                if (time.units.size > 1) {
                    SelectInput(
                        options = time.units.map { SettingOption(it.name, it.plural) },
                        selected = time.unit.name,
                        attrs = { attr("aria-label", "Unit of ${time.title}") },
                    ) { name -> SettingUnit.find(name)?.let(time.onUnit) }
                } else {
                    Span({ classes("as-unit") }) { Text(time.unit.plural) }
                }
            }
        }
    }
}

/** Closing it any other way leaves the files as they are. */
@Composable
private fun OfferDialog(offer: PolicyOfferModel) {
    DialogFrame(offer.title, offer.onKeep, attrs = { classes("as-form-dialog", "is-small") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) { H2 { Text(offer.title) } }
            Div({ classes("as-form-body") }) {
                P { Text(offer.text) }
                if (offer.titles.isNotEmpty()) Ul({ classes("as-release-files") }) { offer.titles.forEach { Li { Text(it) } } }
                offer.error?.let { DialogError(it) }
            }
            Div({ classes("as-form-footer") }) {
                FooterButton("Keep my files", isEnabled = !offer.isBusy, hasFocus = true, onClick = offer.onKeep)
                Button({
                    classes("as-btn-primary")
                    attr("type", "button")
                    if (offer.isBusy) disabled()
                    onClick { offer.onReplace() }
                }) {
                    if (offer.isBusy) Span({ classes("spinner-border", "spinner-border-sm") })
                    Text(offer.confirm)
                }
            }
        }
    }
}
