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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.ErrorBar
import anystream.components.OverflowMenu
import anystream.components.media.count
import anystream.components.settings.Alert
import anystream.components.settings.FooterButton
import anystream.components.settings.FormPart
import anystream.components.settings.QuestionFrame
import anystream.components.settings.SubmitButton
import anystream.models.AutomationMode
import anystream.models.api.ProgramImportRun
import anystream.models.api.ProgramSource
import anystream.presentation.imports.ProgramHandoverModel
import anystream.presentation.imports.ProgramImportModel
import anystream.presentation.imports.ProgramImportPresenter
import anystream.presentation.imports.ProgramImportProps
import anystream.presentation.imports.ProgramProblemsModel
import anystream.presentation.imports.countTexts
import anystream.presentation.imports.details
import anystream.presentation.imports.goneText
import anystream.presentation.imports.heading
import anystream.presentation.imports.managingText
import anystream.presentation.imports.missingText
import anystream.presentation.imports.name
import anystream.presentation.imports.stateText
import anystream.presentation.imports.units
import anystream.presentation.imports.upgradeText
import anystream.presentation.server.effect
import anystream.screens.ShowFeedback
import anystream.screens.settings.settingsAddress
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private val AUTOMATION_ADDRESS = settingsAddress("downloads", "downloads.automatic")

/** What was taken over from Radarr, Sonarr and Prowlarr, and who takes care of the titles. */
@Composable
internal fun ProgramImportContent() {
    val client = LocalAnyStreamClient.current
    val model = remember(client) { ProgramImportPresenter(client) }.model(ProgramImportProps)
    ShowFeedback(model.feedback)
    val sources = model.sources
    if (sources == null) {
        if (model.hasFailed) ErrorBar("Couldn't load the imports.", model.onRetry) else LoadingText()
        return
    }
    // The steps show it themselves.
    val run = model.run?.takeIf { model.steps == null }
    run?.let { RunProgress(it, model) }
    var forgotten by remember { mutableStateOf<ProgramSource?>(null) }
    var handedBack by remember { mutableStateOf<ProgramSource?>(null) }
    if (sources.isNotEmpty()) {
        Ul({
            classes("list-unstyled")
            attr("aria-label", "Radarr, Sonarr and Prowlarr")
        }) {
            sources.forEach { source ->
                key(source.id.value) {
                    SourceRow(source, model, onHandBack = { handedBack = source }, onForget = { forgotten = source })
                }
            }
        }
    }
    val isRunning = model.run?.isRunning == true
    SettingsButton(
        text = "Import",
        label = "Import from Radarr, Sonarr or Prowlarr",
        isEnabled = !isRunning,
    ) { model.onImport(null) }
    if (model.hasFailed) ErrorBar("Couldn't update the state of the import.", model.onRetry)

    model.steps?.let { ProgramImportDialog(it, model) }
    model.handover?.let { HandoverDialog(it, model) }
    model.problems?.let { ProblemsDialog(it) }
    handedBack?.let { source ->
        QuestionFrame(
            title = "Let ${source.name} take care again?",
            text = "AnyStream no longer downloads the ${source.program.units.titles} from ${source.name}. " +
                "Turn on ${source.name} again yourself.",
            confirm = "Let it take care",
            onConfirm = {
                handedBack = null
                model.onHandBack(source)
            },
            onDismiss = { handedBack = null },
        )
    }
    forgotten?.let { source ->
        QuestionFrame(
            title = "Remove ${source.name}?",
            text = "Everything that was imported stays. The next import no longer knows what you have changed since then.",
            confirm = "Remove",
            onConfirm = {
                forgotten = null
                model.onForget(source)
            },
            onDismiss = { forgotten = null },
        )
    }
}

@Composable
private fun RunProgress(
    run: ProgramImportRun,
    model: ProgramImportModel,
) {
    // What it has done before is in the row of the program.
    if (!run.isRunning && run.problem == null) return
    Div({ classes("as-setting-row") }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text("Import from ${run.program.name}") }
            Div({
                classes("as-setting-hint")
                attr("role", "status")
            }) { Text(run.stateText()) }
            run.problem?.let { Div({ classes("as-setting-problem") }) { Text(it) } }
        }
        if (run.isRunning) SettingsButton("Cancel", "Cancel the import", !model.isBusy, onClick = model.onCancelRun)
    }
}

@Composable
private fun SourceRow(
    source: ProgramSource,
    model: ProgramImportModel,
    onHandBack: () -> Unit,
    onForget: () -> Unit,
) {
    val isEnabled = !model.isBusy && model.run?.isRunning != true
    Li({ classes("as-setting-row") }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(source.name) }
            Div({ classes("as-setting-hint") }) { Text(source.details().joinToString(" · ")) }
            source.managingText()?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
            if (source.wasInterrupted) Div({ classes("as-setting-problem") }) { Text("The import was interrupted. Import again.") }
        }
        val canHandOver = source.managedCount > 0 && source.handedOverAt == null
        Div({ classes("as-setting-actions") }) {
            if (canHandOver) SettingsButton("Switch over", "Switch over from ${source.name}", isEnabled) { model.onHandOver(source) }
            OverflowMenu(
                listOf(
                    listOfNotNull(
                        ContextMenuItem.action("Import again", icon = "bi-arrow-repeat", disabled = !isEnabled) { model.onImport(source) },
                        ContextMenuItem
                            .action(
                                "Not fully imported (${source.problemCount})",
                                icon = "bi-exclamation-circle",
                            ) { model.onShowProblems(source) }
                            .takeIf { source.problemCount > 0 },
                        ContextMenuItem
                            .action("Let ${source.name} take care again", icon = "bi-arrow-counterclockwise", disabled = !isEnabled) {
                                onHandBack()
                            }.takeIf { source.handedOverAt != null },
                    ),
                    // It would no longer be known who takes care of its titles.
                    listOf(
                        ContextMenuItem.action("Remove", icon = "bi-trash", danger = true, disabled = !isEnabled) { onForget() },
                    ).filter { source.managedCount == 0 },
                ),
                label = "More for ${source.name}",
                tooltip = "More",
            )
        }
    }
}

/** What an import has done, or how far it is. */
@Composable
internal fun ImportResult(run: ProgramImportRun) {
    P({ attr("role", "status") }) { Text(run.stateText()) }
    if (!run.isRunning) {
        Ul({ classes("list-unstyled", "mb-0") }) { run.countTexts().forEach { Li { Text(it) } } }
    }
    run.problem?.let { DialogError(it) }
}

@Composable
private fun HandoverDialog(
    handover: ProgramHandoverModel,
    model: ProgramImportModel,
) {
    val name = handover.source.name
    val title = "Switch over from $name"
    val info = handover.info
    val units = handover.source.program.units
    DialogFrame(title, handover.onDismiss, attrs = { classes("as-form-dialog") }) {
        FormPart(
            title = title,
            help = null,
            isBusy = handover.isBusy,
            onSubmit = { if (handover.canConfirm) handover.onConfirm() },
            footer = {
                FooterButton("Cancel", isEnabled = !handover.isBusy, onClick = handover.onDismiss)
                if (info?.hasRecentImport != false) {
                    SubmitButton("Switch over", isEnabled = handover.canConfirm)
                } else {
                    FooterButton("Import again") { model.onImport(handover.source) }
                }
            },
        ) {
            if (info == null) {
                if (handover.hasFailed) ErrorBar("Couldn't load what is missing.", handover.onRetry) else LoadingText()
                return@FormPart
            }
            if (!info.hasRecentImport) {
                P { Text("Import from $name once more first. The last complete import is older than a day.") }
                return@FormPart
            }
            P { Text("From then on, AnyStream takes care of ${count(info.managedCount, units.title)} instead of $name.") }
            Ul({ classes("as-import-steps") }) {
                Li { Text("Let running downloads finish in $name.") }
                Li { Text("Turn off $name or its automatic search. Otherwise both download the same ${units.items}.") }
            }
            if (info.isAnswering) {
                Label(null, { classes("as-dialog-check", "mb-3") }) {
                    CheckboxInput(checked = handover.isTurnedOff) {
                        classes("form-check-input")
                        if (handover.isBusy) disabled()
                        onChange { handover.onTurnedOffChange(it.value) }
                    }
                    Text("$name no longer downloads ${units.items}")
                }
            }
            info.missingText(units)?.let { text ->
                P { Text(text) }
                MissingChoice(
                    includesMissing = handover.includesMissing,
                    isEnabled = !handover.isBusy,
                    isTurnedOn = handover.mode == AutomationMode.ON,
                    items = units.items,
                    onSelect = handover.onSelectMissing,
                )
            }
            info.goneText(units)?.let { P({ classes("mt-3") }) { Text(it) } }
            handover.mode?.let { mode ->
                P({ classes("mt-3") }) { Text(listOfNotNull(info.upgradeText(units), mode.effect).joinToString(" ")) }
                if (mode != AutomationMode.ON) CardLink(AUTOMATION_ADDRESS, {}) { Text("Change automatic downloads") }
            }
            handover.error?.let { Alert(it) }
        }
    }
}

@Composable
private fun ProblemsDialog(model: ProgramProblemsModel) {
    val title = "Not fully imported from ${model.source.name}"
    DialogFrame(title, model.onDismiss, attrs = { classes("as-form-dialog") }) {
        FormPart(title, help = null, onSubmit = model.onDismiss, footer = { SubmitButton("Done") }) {
            val problems = model.problems
            if (problems == null) {
                if (model.hasFailed) ErrorBar("Couldn't load the list.", model.onRetry) else LoadingText()
                return@FormPart
            }
            problems.groupBy { it.kind }.forEach { (kind, entries) ->
                key(kind) {
                    Div({ classes("as-form-section") }) {
                        H3 { Text(kind.heading) }
                        // A show can have several.
                        Ul({ classes("list-unstyled") }) {
                            entries.groupBy { it.title }.forEach { (name, found) ->
                                key(name) { SettingsRow(name, found.map { it.problem }) }
                            }
                        }
                    }
                }
            }
        }
    }
}
