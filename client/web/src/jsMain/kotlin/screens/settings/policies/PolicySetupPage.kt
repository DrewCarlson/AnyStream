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
import anystream.components.DialogError
import anystream.components.TextSkeleton
import anystream.components.focusPage
import anystream.components.settings.Alert
import anystream.components.settings.AskBeforeUnload
import anystream.components.settings.FooterButton
import anystream.components.settings.SettingsHeading
import anystream.presentation.policies.POLICY_SETUP
import anystream.presentation.policies.PolicyExampleModel
import anystream.presentation.policies.PolicySetupModel
import anystream.presentation.policies.PolicySetupPresenter
import anystream.presentation.policies.PolicySetupProps
import anystream.screens.ReleaseLabels
import anystream.screens.settings.HoldUnsavedChanges
import anystream.screens.settings.overview.BackLink
import anystream.screens.settings.policiesAddress
import anystream.screens.settings.policyAddress
import anystream.screens.settings.sections.LoadingText
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.name
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.RadioInput
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private const val HEADING = "policy-setup-heading"
private const val WHOLE = 100

/** One question after the other, then what the answers mean. */
@Composable
internal fun PolicySetupPage(
    presenter: PolicySetupPresenter,
    onDone: (message: String?) -> Unit,
) {
    val model = presenter.model(PolicySetupProps(onDone))
    val page = when (model) {
        is PolicySetupModel.Question -> model.index
        is PolicySetupModel.Result -> Int.MAX_VALUE
        else -> null
    }
    var lastPage by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(page) {
        // The heading says where you are. The first one gets the focus like that of any page.
        if (page != null && lastPage != null) focusPage(preventScroll = false)
        if (page != null) lastPage = page
    }
    val hasChanges = model is PolicySetupModel.Result || (model as? PolicySetupModel.Question)?.hasChanges == true
    HoldUnsavedChanges(hasChanges, policyAddress(POLICY_SETUP), onDiscard = {})
    AskBeforeUnload(hasChanges)
    Div({ classes("as-policy-setup") }) {
        when (model) {
            is PolicySetupModel.Question -> {
                key(model.index) { Question(model) }
            }

            is PolicySetupModel.Result -> {
                Result(model)
            }

            else -> {
                BackLink(policiesAddress(), "Policies")
                SettingsHeading("Set up with questions")
                when (model) {
                    is PolicySetupModel.Failed -> PolicyFailure(model.isForbidden, model.onRetry)
                    PolicySetupModel.Unsupported -> LeaveUnsupported()
                    else -> LoadingText()
                }
            }
        }
    }
}

@Composable
private fun Progress(
    text: String,
    share: Float,
) {
    P({ classes("as-setting-hint") }) { Text(text) }
    Div({
        classes("as-policy-progress")
        attr("aria-hidden", "true")
    }) { Div({ style { width((share * WHOLE).percent) } }) }
}

@Composable
private fun Heading(
    title: String,
    text: String,
) {
    H1({ id(HEADING) }) { Text(title) }
    P({ classes("as-policy-setup-text") }) { Text(text) }
}

@Composable
private fun Question(model: PolicySetupModel.Question) {
    Progress(model.progressText, model.progress)
    Heading(model.title, model.text)
    Div({
        classes("as-policy-answers")
        attr("role", "radiogroup")
        attr("aria-labelledby", HEADING)
    }) {
        model.answers.forEach { answer ->
            key(answer.id) {
                Label(attrs = {
                    classes("as-option")
                    if (answer.isSelected) classes("is-selected")
                }) {
                    RadioInput(checked = answer.isSelected) {
                        classes("visually-hidden")
                        name("policy-answer-${model.index}")
                        onChange { answer.onSelect() }
                    }
                    Span({ classes("as-setting-text") }) {
                        Span({ classes("as-setting-label") }) { Text(answer.name) }
                        answer.help?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
                    }
                }
            }
        }
    }
    Buttons(model.backText, model.onBack, model.nextText, model.onNext)
}

@Composable
private fun Result(model: PolicySetupModel.Result) {
    Progress("Done", 1f)
    Heading(model.title, model.text)
    Ul({ classes("as-policy-summary") }) { model.summary.forEach { Li { Text(it) } } }
    model.warning?.let { Alert(it) }
    val examples = model.examples
    if (examples == null || examples.isNotEmpty()) {
        Section({
            classes("as-settings-group")
            attr("aria-labelledby", "policy-examples")
        }) {
            H2({ id("policy-examples") }) { Text(model.examplesTitle) }
            P({ classes("as-setting-hint") }) { Text(model.examplesText) }
            if (examples == null) {
                Div({
                    attr("role", "status")
                    attr("aria-label", "Loading")
                }) { TextSkeleton(lines = 2) }
            } else {
                examples.forEach { Example(it) }
            }
        }
    }
    model.error?.let { DialogError(it) }
    Buttons("Back", model.onBack, if (model.isSaving) "Saving…" else model.saveText, model.onSave, isBusy = model.isSaving)
}

@Composable
private fun Example(example: PolicyExampleModel) {
    Div({ classes("as-setting-row") }) {
        Div({ classes("as-setting-text", "as-setting-label") }) { Text(example.title) }
        val emptyText = example.emptyText
        if (emptyText == null) ReleaseLabels(example.labels) else Span({ classes("as-setting-value") }) { Text(emptyText) }
    }
}

@Composable
private fun Buttons(
    backText: String,
    onBack: () -> Unit,
    nextText: String,
    onNext: () -> Unit,
    isBusy: Boolean = false,
) {
    Div({ classes("as-policy-setup-buttons") }) {
        FooterButton(backText, isEnabled = !isBusy, onClick = onBack)
        Button({
            classes("as-btn-primary")
            attr("type", "button")
            if (isBusy) disabled()
            onClick { onNext() }
        }) { Text(nextText) }
    }
}
