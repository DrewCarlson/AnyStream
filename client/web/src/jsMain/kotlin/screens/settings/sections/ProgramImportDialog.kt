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
import anystream.components.Chips
import anystream.components.ChoiceChip
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.ErrorBar
import anystream.components.media.count
import anystream.components.settings.Alert
import anystream.components.settings.DiscardQuestion
import anystream.components.settings.FIRST_CONTROL
import anystream.components.settings.FolderBrowser
import anystream.components.settings.FooterButton
import anystream.components.settings.FormPart
import anystream.components.settings.ROW_ID
import anystream.components.settings.SubmitButton
import anystream.components.settings.focusRow
import anystream.components.settings.hasLostFocus
import anystream.components.settings.rememberFolderBrowserState
import anystream.models.ImportSourceId
import anystream.models.api.ProgramFolder
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramSource
import anystream.presentation.imports.IMPORT_PROGRAMS
import anystream.presentation.imports.ImportSite
import anystream.presentation.imports.ImportSiteSearch
import anystream.presentation.imports.ProgramImportModel
import anystream.presentation.imports.ProgramImportStep
import anystream.presentation.imports.ProgramImportSteps
import anystream.presentation.imports.ProgramUnits
import anystream.presentation.imports.addressExample
import anystream.presentation.imports.details
import anystream.presentation.imports.downloadsText
import anystream.presentation.imports.foundText
import anystream.presentation.imports.hasTitles
import anystream.presentation.imports.heading
import anystream.presentation.imports.help
import anystream.presentation.imports.ignoredText
import anystream.presentation.imports.isSelectable
import anystream.presentation.imports.keepsText
import anystream.presentation.imports.label
import anystream.presentation.imports.moreNotesText
import anystream.presentation.imports.notSelectableText
import anystream.presentation.imports.notesText
import anystream.presentation.imports.problemText
import anystream.presentation.imports.progress
import anystream.presentation.imports.text
import anystream.presentation.imports.units
import anystream.presentation.imports.unknownSourceText
import anystream.screens.DialogSelect
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** Chooses another folder than the suggested ones. */
private const val OTHER_FOLDER = "\u0000other"

/** Takes over what another program has, one step after the other. */
@Composable
internal fun ProgramImportDialog(
    steps: ProgramImportSteps,
    model: ProgramImportModel,
) {
    val title = if (steps.connection == null) "Import from Radarr, Sonarr or Prowlarr" else "Import from ${steps.name}"
    var isLeaving by remember { mutableStateOf(false) }
    // A folder that needs all of the space, with a way back to the steps.
    var openFolder by remember { mutableStateOf<ProgramFolder?>(null) }
    val siteSearch = steps.siteSearch
    val hasPreview = steps.preview?.isRunning == false
    LaunchedEffect(hasPreview) {
        // The row was gone while the preview was made again.
        val lastSite = steps.lastSite
        if (hasPreview && lastSite != null && hasLostFocus) document.querySelector(".as-import-dialog")?.focusRow(lastSite)
    }
    val isDone = steps.step == ProgramImportStep.RESULT

    fun leave() {
        // Before that, nothing was chosen that takes time to choose again.
        if (steps.connection == null || isDone) model.onCloseSteps() else isLeaving = true
    }
    DialogFrame(
        title = title,
        onClose = {
            when {
                openFolder != null -> openFolder = null
                siteSearch != null -> steps.closeSiteSearch()
                else -> leave()
            }
        },
        attrs = { classes("as-form-dialog", "as-import-dialog") },
    ) {
        key(steps.step) {
            FormPart(
                title = title,
                help = null,
                isHidden = openFolder != null || siteSearch != null,
                returnTo = steps.lastSite,
                isBusy = steps.isBusy,
                onSubmit = { if (isDone) model.onCloseSteps() else steps.goOn() },
                footer = { StepButtons(steps, model, ::leave) },
            ) {
                StepList(steps)
                when (steps.step) {
                    ProgramImportStep.CONNECT -> ConnectStep(steps)
                    ProgramImportStep.FOLDERS -> FoldersStep(steps) { openFolder = it }
                    ProgramImportStep.QUALITY -> QualityStep(steps)
                    ProgramImportStep.PREVIEW -> PreviewStep(steps, model)
                    ProgramImportStep.RESULT -> ResultStep(steps, model)
                }
                steps.error?.let { DialogError(it) }
            }
        }
        openFolder?.let { folder ->
            FolderPart(
                folder = folder,
                present = steps.folders[folder.path],
                onUse = {
                    steps.chooseFolder(folder.path, it)
                    openFolder = null
                },
                onBack = { openFolder = null },
            )
        }
        if (siteSearch != null) SitePart(siteSearch, onChoose = { steps.chooseSite(siteSearch.item, it) }, onBack = steps::closeSiteSearch)
        if (isLeaving) DiscardQuestion(onKeep = { isLeaving = false }, onDiscard = model.onCloseSteps)
    }
}

/** Null at the first import. */
private fun ProgramImportModel.findSource(steps: ProgramImportSteps): ProgramSource? =
    sources?.findSource(steps.connection?.sourceId, steps.name)

/** The name only counts without an [id], and only when no other one has it. */
internal fun List<ProgramSource>.findSource(
    id: ImportSourceId?,
    name: String,
): ProgramSource? = if (id != null) find { it.id == id } else filter { it.name == name }.singleOrNull()

/** Where the import is. */
@Composable
private fun StepList(steps: ProgramImportSteps) {
    Ol({
        classes("as-step-list")
        attr("aria-label", "Steps")
    }) {
        steps.steps.forEach { step ->
            Li({
                if (step == steps.step) {
                    attr("aria-current", "step")
                    // For the keyboard while there is nothing else to use.
                    attr("tabindex", "-1")
                }
            }) { Text(step.label) }
        }
    }
}

@Composable
private fun StepButtons(
    steps: ProgramImportSteps,
    model: ProgramImportModel,
    onLeave: () -> Unit,
) {
    when (steps.step) {
        ProgramImportStep.RESULT -> {
            val run = model.run.takeIf { steps.isFollowed }
            if (run?.isRunning == true) {
                FooterButton("Cancel import", isEnabled = !model.isBusy, onClick = model.onCancelRun)
            } else if (run != null) {
                val source = model.findSource(steps)
                if (source != null && source.managedCount > 0 && run.problem == null && !run.isCancelled) {
                    FooterButton("Switch over") { model.onHandOver(source) }
                }
            }
            SubmitButton(if (run?.isRunning == true) "Close" else "Done")
        }

        else -> {
            if (steps.canGoBack) FooterButton("Back", onClick = steps::goBack)
            Span({ classes("as-form-space") })
            FooterButton("Cancel", onClick = onLeave)
            SubmitButton(
                text = when {
                    steps.step == ProgramImportStep.CONNECT && steps.connection == null -> {
                        if (steps.isBusy) "Connecting\u2026" else "Connect"
                    }

                    steps.step == ProgramImportStep.PREVIEW -> {
                        "Import"
                    }

                    else -> {
                        "Next"
                    }
                },
                isEnabled = steps.canGoOn,
            )
        }
    }
}

@Composable
private fun ConnectStep(steps: ProgramImportSteps) {
    Chips("Program") {
        IMPORT_PROGRAMS.forEach { ChoiceChip(it.label, it == steps.program) { steps.choose(it) } }
    }
    StepField("Address", steps.address, InputType.Text, steps.program.addressExample, onInput = steps::enterAddress)
    if (steps.connection != null) {
        P({ classes("as-setting-hint", "mt-3") }) { Text("Connected") }
        return
    }
    StepField("API key", steps.key, InputType.Password, null, isFirst = steps.address.isNotBlank(), onInput = steps::enterKey)
    P({ classes("as-setting-hint", "mt-2") }) {
        Text("It's in ${steps.program.label} below Settings > General. Only used for this import and never stored.")
    }
}

@Composable
private fun StepField(
    label: String,
    value: String,
    type: InputType<String>,
    example: String?,
    isFirst: Boolean = false,
    onInput: (String) -> Unit,
) {
    Label(null, { classes("as-dialog-field", "mt-3") }) {
        Text(label)
        Input(type) {
            classes("form-control")
            value(value)
            if (example != null) placeholder(example)
            if (isFirst) attr(FIRST_CONTROL, "")
            attr("autocomplete", "off")
            attr("autocapitalize", "none")
            attr("spellcheck", "false")
            onInput { onInput(it.value) }
        }
    }
}

@Composable
private fun FoldersStep(
    steps: ProgramImportSteps,
    onBrowse: (ProgramFolder) -> Unit,
) {
    val connection = steps.connection ?: return
    connection.warnings.forEach { Alert(it) }
    P({ classes("as-setting-hint") }) { Text("Where this server finds the ${steps.program.units.titles} of ${steps.name}.") }
    connection.folders.forEach { folder ->
        key(folder.path) {
            val chosen = steps.folders[folder.path]
            val suggested = folder.suggestions.map { it.serverPath to it.text }
            val own = chosen?.takeIf { path -> suggested.none { it.first == path } }?.let { it to it }
            StepSelect(
                title = folder.path,
                hint = listOfNotNull(
                    count(folder.titleCount, steps.program.units.title),
                    folder.episodeCount.takeIf { it > 0 }?.let { count(it, "episode") },
                    folder.suggestions.find { it.serverPath == chosen }?.foundText,
                ).joinToString(" · "),
                options = suggested + listOfNotNull(own) + listOf(OTHER_FOLDER to "Another folder\u2026", null to "Don't import"),
                selected = chosen,
                isEnabled = !steps.isBusy,
            ) { if (it == OTHER_FOLDER) onBrowse(folder) else steps.chooseFolder(folder.path, it) }
        }
    }
    connection.downloadsText().forEach { P({ classes("as-setting-hint", "mt-3") }) { Text(it) } }
}

@Composable
private fun QualityStep(steps: ProgramImportSteps) {
    val own = steps.ownProfiles.map { it.id to it.name }
    steps.connection?.profiles.orEmpty().forEach { profile ->
        key(profile.id) {
            StepSelect(
                title = profile.name,
                hint = listOfNotNull(
                    count(profile.titleCount, steps.program.units.title),
                    // The best first, more would only be a long list.
                    profile.qualities
                        .flatten()
                        .take(SHOWN_QUALITIES)
                        .joinToString()
                        .ifEmpty { null },
                ).joinToString(" · "),
                options = listOf(null to "Create \u201c${profile.name}\u201d") + own,
                selected = steps.profiles[profile.id],
                isEnabled = !steps.isBusy,
            ) { steps.chooseProfile(profile.id, it) }
            val left = profile.notImported
            if (left.isNotEmpty() && steps.profiles[profile.id] == null) {
                P({ classes("as-setting-hint") }) {
                    Text(
                        "Prefers or avoids ${count(left.size, "format")}. " +
                            (if (left.size == 1) "It isn't imported." else "They aren't imported."),
                    )
                }
            }
        }
    }
}

private const val SHOWN_QUALITIES = 3

/** A folder or profile of the other program, and below it what it becomes here. */
@Composable
private fun <T> StepSelect(
    title: String,
    hint: String,
    options: List<Pair<T, String>>,
    selected: T,
    isEnabled: Boolean,
    onSelect: (T) -> Unit,
) {
    Div({ classes("as-import-choice") }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(title) }
            Div({ classes("as-setting-hint") }) { Text(hint) }
        }
        DialogSelect(title, options, selected, isEnabled, isLabelShown = false, onSelect = onSelect)
    }
}

@Composable
private fun FolderPart(
    folder: ProgramFolder,
    present: String?,
    onUse: (String) -> Unit,
    onBack: () -> Unit,
) {
    val state = rememberFolderBrowserState(present ?: folder.suggestions.firstOrNull()?.serverPath)
    FormPart(
        title = "Folder for ${folder.path}",
        help = null,
        onSubmit = { state.chosen?.let(onUse) },
        footer = {
            FooterButton("Back", onClick = onBack)
            SubmitButton("Use this folder", isEnabled = state.chosen != null)
        },
    ) { FolderBrowser(state) }
}

/** Everything that the server can search, to choose what a site of the other program is. */
@Composable
private fun SitePart(
    search: ImportSiteSearch,
    onChoose: (id: String) -> Unit,
    onBack: () -> Unit,
) {
    FormPart(
        title = "Choose the site for ${search.item.title}",
        help = null,
        onSubmit = {},
        footer = { FooterButton("Back", onClick = onBack) },
    ) {
        val sites = search.sites
        Input(InputType.Search) {
            classes("form-control")
            value(search.text)
            placeholder("Search sites")
            attr("aria-label", "Search sites")
            attr("autocomplete", "off")
            onInput { search.search(it.value) }
        }
        Div({
            classes("visually-hidden")
            attr("role", "status")
        }) { Text(search.countText) }
        when {
            search.hasFailed -> {
                ErrorBar("Couldn't load the sites.", search::load)
            }

            sites == null -> {
                LoadingText()
            }

            sites.isEmpty() -> {
                P({ classes("as-setting-hint", "mt-3") }) { Text("No sites found. Try another name.") }
            }

            else -> {
                Ul({ classes("as-things", "mt-3") }) { sites.forEach { key(it.id) { SiteRow(it, onChoose) } } }
                search.moreText?.let { P({ classes("as-setting-hint") }) { Text(it) } }
            }
        }
    }
}

@Composable
private fun SiteRow(
    site: ImportSite,
    onChoose: (id: String) -> Unit,
) {
    Li({ classes("as-thing") }) {
        Button({
            classes("as-thing-main")
            type(ButtonType.Button)
            onClick { onChoose(site.id) }
        }) {
            Span({ classes("as-setting-text") }) {
                Span({ classes("as-setting-label") }) { Text(site.name) }
                site.text?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
            }
        }
    }
}

/** When the server can't tell what a site of the other program is. */
@Composable
private fun SiteChoice(
    steps: ProgramImportSteps,
    item: ProgramPreviewItem,
) {
    val choices = item.siteChoices ?: return
    val chosen = item.chosenSite
    Div({
        classes("as-import-site")
        attr(ROW_ID, item.key)
    }) {
        if (choices.isEmpty()) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                attr("aria-label", "Choose the site for ${item.title}")
                if (steps.isBusy) disabled()
                onClick { steps.searchSite(item) }
            }) { Text(if (chosen == null) "Choose the site\u2026" else "Choose another site\u2026") }
        } else {
            val options = choices.map { it.routeId to it.name }
            DialogSelect(
                label = "Site for ${item.title}",
                options = listOfNotNull((null to "Choose the site").takeIf { chosen == null }) + options,
                selected = chosen,
                isEnabled = !steps.isBusy,
                isLabelShown = false,
            ) { id -> if (id != null && id != chosen) steps.chooseSite(item, id) }
        }
    }
}

@Composable
private fun PreviewStep(
    steps: ProgramImportSteps,
    model: ProgramImportModel,
) {
    val preview = steps.preview
    if (steps.program.hasTitles) {
        P({ classes("as-import-keeps") }) { Text(model.findSource(steps).keepsText(steps.name, steps.program.units)) }
    }
    when {
        preview == null || preview.isRunning -> {
            Div({
                classes("as-release-progress")
                attr("role", "status")
            }) {
                Span({ classes("spinner-border", "spinner-border-sm") })
                Text(preview?.progress ?: "Starting")
            }
        }

        preview.problem != null -> {
            ErrorBar(preview.problem.orEmpty(), steps::previewAgain)
        }

        preview.asksIfSame -> {
            H3 { Text("Is this the same ${steps.program.label}?") }
            preview.warnings.forEach { P { Text(it) } }
            Div({ classes("as-import-answers") }) {
                SettingsButton("Yes, it's the same") { steps.answerIfSame(true) }
                SettingsButton("No, it's another one") { steps.answerIfSame(false) }
            }
        }

        else -> {
            PreviewContent(steps, preview)
        }
    }
}

@Composable
private fun PreviewContent(
    steps: ProgramImportSteps,
    preview: ProgramPreview,
) {
    preview.warnings.forEach { Alert(it) }
    val counts = preview.titleCounts.filter { it.count > 0 }
    val units = steps.program.units
    if (counts.isNotEmpty()) {
        Div({ classes("as-form-section") }) {
            H3 { Text(units.heading) }
            preview.unknownSourceText?.let { P({ classes("as-setting-hint") }) { Text(it) } }
            P({
                classes("as-setting-hint")
                attr("role", "status")
            }) { Text("${steps.selectedTitles} of ${counts.sumOf { it.count }} selected") }
            Chips("Show") {
                ChoiceChip("All ${counts.sumOf { it.count }}", steps.group == null) { steps.showGroup(null) }
                counts.forEach { entry ->
                    key(
                        entry.group,
                    ) { ChoiceChip("${entry.group.label} ${entry.count}", steps.group == entry.group) { steps.showGroup(entry.group) } }
                }
            }
            steps.group?.let { group ->
                group.help(steps.name)?.let { P({ classes("as-setting-hint", "mt-2") }) { Text(it) } }
            }
            Input(InputType.Search) {
                classes("form-control", "mt-3")
                value(steps.query)
                placeholder("Search")
                attr("aria-label", "Search the ${units.titles}")
                attr("autocomplete", "off")
                onInput { steps.search(it.value) }
                // Isn't the end of the choice.
                onKeyDown { if (it.key == "Enter") it.preventDefault() }
            }
            TitleList(steps)
        }
    }
    preview.ignoredText?.let { P({ classes("as-setting-hint", "mt-3") }) { Text(it) } }
    preview.others.groupBy { it.kind }.forEach { (kind, items) ->
        key(kind) {
            Div({ classes("as-form-section") }) {
                H3 { Text(kind.heading) }
                Ul({ classes("list-unstyled", "mb-0") }) { items.forEach { key(it.key) { PreviewRow(steps, it) } } }
            }
        }
    }
    if (counts.isEmpty() && preview.others.isEmpty()) P { Text("There is nothing to import.") }
}

@Composable
private fun TitleList(steps: ProgramImportSteps) {
    val group = steps.group
    val titles = steps.titles
    if (group != null && group.isSelectable && steps.query.isBlank()) {
        Label(null, { classes("as-dialog-check", "mb-3") }) {
            CheckboxInput(checked = steps.isGroupSelected(group)) {
                classes("form-check-input")
                onChange { steps.selectGroup(group, it.value) }
            }
            Text("Select all")
        }
    }
    Ul({
        classes("list-unstyled", "mb-0")
        attr("aria-label", steps.program.units.heading)
    }) { titles.items.forEach { key(it.key) { PreviewRow(steps, it) } } }
    when {
        titles.failed -> ErrorBar("Couldn't load the ${steps.program.units.titles}.", steps::retryTitles)

        titles.loading && titles.items.isEmpty() -> LoadingText()

        titles.items.isEmpty() -> P({ classes("as-setting-hint", "mt-3") }) { Text("Nothing found") }

        titles.hasMore -> Button({
            classes("as-btn-secondary", "mt-2")
            type(ButtonType.Button)
            if (titles.loading) disabled()
            onClick { steps.loadMore() }
        }) { Text("Show more") }
    }
}

@Composable
private fun PreviewRow(
    steps: ProgramImportSteps,
    item: ProgramPreviewItem,
) {
    Li {
        Label(attrs = { classes("as-setting-row", "as-import-row") }) {
            CheckboxInput(checked = steps.isSelected(item)) {
                classes("form-check-input")
                if (!steps.canSelect(item)) disabled()
                onChange { steps.select(item, it.value) }
            }
            Div({ classes("as-setting-text") }) {
                Div({ classes("as-setting-label") }) { Text(listOfNotNull(item.title, item.year?.let { "($it)" }).joinToString(" ")) }
                item.details().takeIf { it.isNotEmpty() }?.let { Div({ classes("as-setting-hint") }) { Text(it.joinToString(" · ")) } }
                item.problem?.let { Div({ classes("as-release-reason") }) { Text(it) } }
                item.notSelectableText?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
            }
        }
        // Outside of the label, or opening them would also tick the box.
        item.notesText?.let { text -> PreviewNotes(item, text) }
        SiteChoice(steps, item)
    }
}

/** Single episodes of a show that differ, only on request. */
@Composable
private fun PreviewNotes(
    item: ProgramPreviewItem,
    text: String,
) {
    var isOpen by remember { mutableStateOf(false) }
    Div({ classes("as-setting-row", "as-import-row") }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-hint") }) { Text(text) }
            if (isOpen) {
                Ul({
                    classes("list-unstyled", "mb-0")
                    attr("aria-label", "Episodes of ${item.title}")
                }) {
                    item.notes.forEach { Li({ classes("as-setting-hint") }) { Text(it) } }
                    item.moreNotesText?.let { Li({ classes("as-setting-hint") }) { Text(it) } }
                }
            }
        }
        if (item.notes.isNotEmpty()) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                attr("aria-expanded", isOpen.toString())
                attr("aria-label", "${if (isOpen) "Hide" else "Show"} the episodes of ${item.title}")
                onClick { isOpen = !isOpen }
            }) { Text(if (isOpen) "Hide" else "Show") }
        }
    }
}

private val ProgramUnits.heading: String get() = titles.replaceFirstChar(Char::titlecaseChar)

@Composable
private fun ResultStep(
    steps: ProgramImportSteps,
    model: ProgramImportModel,
) {
    val run = model.run.takeIf { steps.isFollowed }
    if (run == null) {
        if (model.hasFailed) ErrorBar("Couldn't load the state of the import.", model.onRetry) else LoadingText()
        return
    }
    ImportResult(run)
    if (run.isRunning) {
        P({ classes("as-setting-hint", "mt-3") }) { Text("It goes on when you close this.") }
        return
    }
    val source = model.findSource(steps)
    source?.problemText()?.let { P({ classes("as-setting-hint", "mt-3") }) { Text(it) } }
    if (steps.program.hasTitles && run.problem == null && !run.isCancelled) {
        P({ classes("as-import-keeps", "mt-3") }) { Text(source.keepsText(steps.name, steps.program.units)) }
    }
}
