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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.ErrorBar
import anystream.components.settings.FooterButton
import anystream.components.settings.FormPart
import anystream.components.settings.SubmitButton
import anystream.components.settings.focusInPlace
import anystream.components.settings.hasLostFocus
import anystream.models.AutomationMode
import anystream.presentation.releases.AutomationPresenter
import anystream.presentation.releases.AutomationProps
import anystream.presentation.releases.AutomationQuestion
import anystream.presentation.server.help
import anystream.presentation.server.label
import anystream.screens.AutomationNotices
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.name
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.RadioInput
import org.jetbrains.compose.web.dom.Small
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement

private const val MODE_CHOICE = "automatic-downloads"

/** Whether the server downloads something by itself. */
@Composable
internal fun AutomationContent() {
    val client = LocalAnyStreamClient.current
    val model = remember(client) { AutomationPresenter(client) }.model(AutomationProps())
    val mode = model.mode
    if (model.isForbidden) {
        P({ classes("as-setting-hint") }) { Text("You need the permission to manage downloads for this.") }
        return
    }
    if (mode == null) {
        if (model.hasFailed) ErrorBar("Couldn't load automatic downloads.", model.onRetry) else LoadingText()
        return
    }
    Choices(
        label = "Automatic downloads",
        name = MODE_CHOICE,
        options = AutomationMode.entries.map { Choice(it, it.label, it.help) },
        // What was chosen is shown behind the question about it.
        selected = if (model.question != null) AutomationMode.ON else mode,
        isEnabled = !model.isSaving,
        onSelect = model.onSelectMode,
    )
    if (model.question == null) model.error?.let { FormMessage(it, isError = true) }
    if (mode != AutomationMode.OFF) {
        Div({ classes("mt-3") }) { AutomationNotices(model) }
        model.lastDay?.let { P({ classes("as-setting-hint") }) { Text("Last 24 hours: $it") } }
    }
    model.question?.let { TurnOnDialog(it, model.isSaving, model.error) }

    // The choices are off while it's asked and saved, so they lose the focus.
    var needsFocus by remember { mutableStateOf(false) }
    LaunchedEffect(model.question != null, model.isSaving) {
        if (model.question != null || model.isSaving) {
            needsFocus = needsFocus || model.question != null || hasLostFocus
        } else if (needsFocus) {
            needsFocus = false
            (document.querySelector("input[name='$MODE_CHOICE']:checked") as? HTMLElement)?.focusInPlace()
        }
    }
}

@Composable
private fun TurnOnDialog(
    question: AutomationQuestion,
    isSaving: Boolean,
    error: String?,
) {
    val title = "Turn on automatic downloads?"
    DialogFrame(title, question.onDismiss, attrs = { classes("as-form-dialog", "is-small") }) {
        FormPart(
            title = title,
            help = null,
            isBusy = isSaving,
            onSubmit = question.onConfirm,
            footer = {
                FooterButton("Cancel", isEnabled = !isSaving, onClick = question.onDismiss)
                SubmitButton("Turn on", isEnabled = !isSaving)
            },
        ) {
            question.missing?.let {
                P { Text(it) }
                MissingChoice(question.includesMissing, !isSaving, isTurnedOn = true, onSelect = question.onSelect)
            }
            question.upgrades?.let { P({ classes("mt-3") }) { Text(it) } }
            error?.let { DialogError(it) }
        }
    }
}

/**
 * Whether movies and episodes that are missing already are downloaded too.
 *
 * @param isTurnedOn false when their releases are only suggested for now.
 * @param items what can be missing.
 */
@Composable
internal fun MissingChoice(
    includesMissing: Boolean,
    isEnabled: Boolean,
    isTurnedOn: Boolean,
    items: String = "movies and episodes",
    onSelect: (Boolean) -> Unit,
) = Choices(
    label = "Which $items",
    name = "missing-titles",
    options = listOf(
        Choice(false, "Only from now on", "Releases for missing $items are only suggested"),
        Choice(true, "Also the missing ones", missingLimit(items).takeIf { isTurnedOn }),
    ),
    selected = includesMissing,
    isEnabled = isEnabled,
    onSelect = onSelect,
)

/** The server would fill the disk and annoy the sites otherwise. */
private fun missingLimit(items: String): String {
    val episodes = "8 single episodes or 2 seasons"
    return when (items) {
        "movies" -> "At most 2 an hour"
        "episodes" -> "At most $episodes an hour"
        else -> "At most 2 movies, $episodes an hour"
    }
}

internal class Choice<T>(
    val value: T,
    val title: String,
    val hint: String?,
    val isEnabled: Boolean = true,
)

/** One of a few, each with what it means. */
@Composable
internal fun <T> Choices(
    label: String,
    name: String,
    options: List<Choice<T>>,
    selected: T,
    isEnabled: Boolean,
    onSelect: (T) -> Unit,
) {
    Div({
        classes("as-options")
        attr("role", "radiogroup")
        attr("aria-label", label)
    }) {
        options.forEach { option ->
            key(option.value) {
                val isSelected = option.value == selected
                Label(attrs = {
                    classes("as-option")
                    if (isSelected) classes("is-selected")
                }) {
                    RadioInput(checked = isSelected) {
                        name(name)
                        if (!isEnabled || !option.isEnabled) disabled()
                        onChange { onSelect(option.value) }
                    }
                    Span({ classes("as-setting-text") }) {
                        Span({ classes("as-setting-label") }) { Text(option.title) }
                        option.hint?.let { Small({ classes("as-setting-hint") }) { Text(it) } }
                    }
                }
            }
        }
    }
}
