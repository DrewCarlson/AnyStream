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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.ErrorBar
import anystream.components.activity.Disclosure
import anystream.models.AutomationMode
import anystream.models.ReleaseNumbering
import anystream.presentation.releases.EpisodeMonitoringModel
import anystream.presentation.releases.EpisodeMonitoringPresenter
import anystream.presentation.releases.EpisodeMonitoringProps
import anystream.presentation.releases.KeptChoices
import anystream.presentation.releases.MissingEpisodesModel
import anystream.presentation.releases.SeasonOption
import anystream.presentation.releases.ShowMonitoringPresenter
import anystream.presentation.releases.ShowMonitoringProps
import anystream.presentation.releases.VersionChoice
import anystream.presentation.server.effect
import anystream.screens.settings.sections.Choice
import anystream.screens.settings.sections.Choices
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.MissingChoice
import anystream.screens.settings.sections.rememberLoaded
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** Which episodes of a show the server looks for by itself. */
@Composable
internal fun ShowMonitoringDialog(
    title: String,
    props: ShowMonitoringProps,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val model = remember(client) { ShowMonitoringPresenter(client) }.model(props)
    Dialog("Monitored episodes of $title", onClose) {
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                if (model.canSave) model.onSave()
            }
        }) {
            ChoiceField(WHICH_EPISODES, model.episodes, !model.isSaving)
            model.seasons?.let { SeasonFields(it, !model.isSaving) }
            model.choices?.let { KeptChoicesField(it, !model.isSaving) }
            model.missing?.let { MissingFields(it, !model.isSaving) }
            model.numbering?.let { NumberingField(it, !model.isSaving) }
            model.error?.let { DialogError(it) }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(onClose)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (!model.canSave) disabled()
                }) { Text("Save") }
            }
        }
    }
}

internal const val WHICH_EPISODES = "Which episodes?"

/** Asks only when some of them have aired already. */
@Composable
internal fun EpisodeMonitoringDialog(
    /** Of the season or episode. */
    title: String,
    props: EpisodeMonitoringProps,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val model = remember(client) { EpisodeMonitoringPresenter(client) }.model(props)
    if (model.isAsked) EpisodeMonitoringQuestion(title, model, onClose)
}

@Composable
private fun EpisodeMonitoringQuestion(
    title: String,
    model: EpisodeMonitoringModel,
    onClose: () -> Unit,
) {
    Dialog("Monitor $title?", onClose) {
        model.missing?.let { MissingFields(it, isEnabled = model.canSave) }
        model.error?.let { DialogError(it) }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                if (!model.canSave) disabled()
                onClick { model.onSave() }
            }) { Text("Monitor") }
        }
    }
}

@Composable
internal fun SeasonFields(
    seasons: List<SeasonOption>,
    isEnabled: Boolean,
) {
    Div({
        classes("as-checks", "mt-3")
        attr("role", "group")
        attr("aria-label", "Seasons")
    }) {
        seasons.forEach { season ->
            key(season.number) {
                Label(attrs = { classes("as-check") }) {
                    CheckboxInput(checked = season.switch.isOn) {
                        classes("form-check-input")
                        if (!isEnabled) disabled()
                        onChange { season.switch.onChange(it.value) }
                    }
                    Span { Text(season.label) }
                    season.details?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
                }
            }
        }
    }
}

/** Never leaves open what is downloaded, or why that isn't known. */
@Composable
internal fun MissingFields(
    missing: MissingEpisodesModel,
    isEnabled: Boolean,
) {
    val client = LocalAnyStreamClient.current
    val mode = rememberLoaded { client.automation.get().mode }.value
    Div({
        classes("mt-3")
        attr("aria-live", "polite")
    }) {
        missing.text?.let { P { Text(it) } }
        if (missing.isLoading) LoadingText()
        if (missing.hasFailed) {
            ErrorBar(
                "Couldn't check what this changes. Missing episodes are only suggested, but better files can replace present ones.",
                missing.onRetry,
            )
        }
        missing.includesMissing?.let { includesMissing ->
            MissingChoice(
                includesMissing = includesMissing,
                isEnabled = isEnabled,
                isTurnedOn = mode == AutomationMode.ON,
                items = "episodes",
                onSelect = missing.onSelect,
            )
        }
        val others = missing.others + listOfNotNull(mode?.takeIf { it != AutomationMode.ON }?.effect)
        others.forEach { P({ classes("as-setting-hint", "mt-3", "mb-0") }) { Text(it) } }
    }
}

@Composable
private fun KeptChoicesField(
    choices: KeptChoices,
    isEnabled: Boolean,
) {
    Div({ classes("mt-3") }) {
        P { Text(choices.text) }
        Choices(
            label = choices.text,
            name = "kept-choices",
            options = listOf(Choice(true, "Keep them", hint = null), Choice(false, "Use this for all", hint = null)),
            selected = choices.areKept,
            isEnabled = isEnabled,
            onSelect = choices.onSelect,
        )
    }
}

/** Hardly ever needed, as the server finds it out by itself. */
@Composable
internal fun NumberingField(
    numbering: VersionChoice<ReleaseNumbering?>,
    isEnabled: Boolean,
) {
    Disclosure("More") {
        ChoiceField("Numbering", numbering, isEnabled)
        P({ classes("as-setting-hint", "mt-2", "mb-0") }) { Text("How releases of this show count its episodes.") }
    }
}
