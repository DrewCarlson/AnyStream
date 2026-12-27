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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Chips
import anystream.components.ChoiceChip
import anystream.components.ContextMenuItem
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.ToastLevel
import anystream.components.activity.Disclosure
import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.FILE_NAME_PATTERN_LENGTH_MAX
import anystream.models.api.FileNameExample
import anystream.models.api.FileNameIssue
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import anystream.models.api.FileNamePresetInfo
import anystream.models.api.FileNamePreviewBody
import anystream.models.api.LibraryImportInfo
import anystream.models.api.LibraryImportSettings
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.default
import anystream.presentation.server.fileNamePlaceholders
import anystream.presentation.server.furtherFieldsOf
import anystream.presentation.server.get
import anystream.presentation.server.label
import anystream.presentation.server.mainFieldsOf
import anystream.presentation.server.message
import anystream.presentation.server.transferText
import anystream.presentation.server.with
import anystream.screens.settings.SettingsGroup
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Code
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H4
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLTextAreaElement
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val PREVIEW_DELAY = 400.milliseconds
private val CHECK_TIME = 3.seconds

/** How the files of finished downloads are named. Nothing is imported into a library without it. */
@Composable
internal fun FileNamesGroup() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val imports = rememberLoaded { client.acquisitions.getLibraryImports() }
    var edited by remember { mutableStateOf<LibraryId?>(null) }
    val libraries = imports.value?.libraries
    // Without a library for movies or shows there is nothing to name.
    if (libraries?.isEmpty() == true || (libraries == null && !imports.hasFailed)) return

    fun stop(info: LibraryImportInfo) {
        scope.launch {
            try {
                client.acquisitions.deleteLibraryImport(info.libraryId)
                if (edited == info.libraryId) edited = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toaster.show("Couldn't change ${info.name}", ToastLevel.Error, e.acquisitionExplanation())
            }
            imports.load()
        }
    }

    SettingsGroup(
        title = "File names",
        hint = "Downloads are added to a library once its file names are set up. Files that are already in it aren't renamed.",
    ) {
        LoadingState(imports, "Couldn't load the libraries.")
        if (libraries == null) return@SettingsGroup
        Ul({
            classes("list-unstyled", "mb-3")
            attr("aria-label", "File names of the libraries")
        }) {
            libraries.forEach { info ->
                key(info.libraryId.value) {
                    LibraryNamesRow(info, onEdit = { edited = info.libraryId }, onStop = { stop(info) })
                }
            }
        }
        val info = libraries.find { it.libraryId == edited } ?: return@SettingsGroup
        key(info.libraryId.value) {
            FileNamesForm(
                info = info,
                presets = imports.value
                    ?.presets
                    .orEmpty()
                    .filter { it.mediaKind == info.mediaKind },
                onCancel = { edited = null },
                onSaved = {
                    edited = null
                    toaster.show("File names saved")
                    scope.launch {
                        imports.load()
                        // How files get into the library is found out afterwards.
                        delay(CHECK_TIME)
                        imports.load()
                    }
                },
            )
        }
    }
}

@Composable
private fun LibraryNamesRow(
    info: LibraryImportInfo,
    onEdit: () -> Unit,
    onStop: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val patterns = info.settings?.patterns
    var example by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(patterns) {
        example = null
        if (patterns == null) return@LaunchedEffect
        try {
            val body = FileNamePreviewBody(info.libraryId, info.mediaKind, patterns)
            example = client.acquisitions
                .previewNames(body)
                .examples
                .pathOf(FileNamePatternField.FILE)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The pattern says the same.
        }
    }
    val checks = info.checks.filterValues { it.isNotEmpty() }
    val problems = checks.values
        .flatten()
        .filter { it.transfer == null }
        .mapNotNull { check -> check.problem?.let { "${check.path}: $it" } }
        .distinct()
    SettingsRow(
        title = info.name,
        details = listOf(if (patterns == null) "Not set up, so nothing is added to it" else example ?: patterns.file),
        problem = problems.joinToString(" ").takeIf { patterns != null && problems.isNotEmpty() },
    ) {
        Div({ classes("as-setting-actions") }) {
            val action = if (patterns == null) "Set up" else "Edit"
            SettingsButton(action, "$action file names of ${info.name}", onClick = onEdit)
            if (patterns != null) {
                val stop = ContextMenuItem.action("Stop importing", icon = "bi-x-circle", danger = true) {
                    val isConfirmed = window.confirm(
                        "Stop importing into ${info.name}? Its files stay, but new downloads aren't added to it anymore.",
                    )
                    if (isConfirmed) onStop()
                }
                OverflowMenu(listOf(listOf(stop)), label = "More options for ${info.name}", tooltip = "More options")
            }
        }
        if (patterns != null && checks.isNotEmpty()) {
            Div({ classes("as-download-client-check") }) {
                Disclosure("How files get into this library") {
                    val folders = checks.flatMap { (name, folders) -> folders.map { name to it } }.groupBy { (_, folder) -> folder.path }
                    folders.forEach { (path, ofClients) ->
                        Div({ classes("mb-2") }) {
                            Div({ classes("as-download-release", "is-main") }) { Text(path) }
                            ofClients.forEach { (name, folder) ->
                                Div({ classes("as-setting-hint") }) { Text("From $name: ${folder.transferText}") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FileNamesForm(
    info: LibraryImportInfo,
    presets: List<FileNamePresetInfo>,
    onCancel: () -> Unit,
    onSaved: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val kind = info.mediaKind
    var patterns by remember {
        mutableStateOf(info.settings?.patterns ?: presets.firstOrNull()?.patterns ?: FileNamePatterns(titleFolder = "", file = ""))
    }
    var directoryId by remember { mutableStateOf(info.settings?.directoryId) }
    var examples by remember { mutableStateOf<List<FileNameExample>>(emptyList()) }
    var issues by remember { mutableStateOf<List<FileNameIssue>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    LaunchedEffect(patterns) {
        if (examples.isNotEmpty() || issues.isNotEmpty()) delay(PREVIEW_DELAY)
        try {
            val preview = client.acquisitions.previewNames(FileNamePreviewBody(info.libraryId, kind, patterns))
            examples = preview.examples
            issues = preview.issues
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Saving checks it as well.
            examples = emptyList()
            issues = emptyList()
        }
    }

    // Where placeholders are inserted.
    var target by remember { mutableStateOf(PatternTarget(FileNamePatternField.FILE)) }

    fun change(changed: FileNamePatterns) {
        patterns = changed
        error = null
    }
    val shownIssues = issues.distinctBy { it.message(kind, it.field?.let(patterns::get).orEmpty()) }

    fun save() {
        if (isSaving) return
        isSaving = true
        error = null
        scope.launch {
            try {
                val refusal = client.acquisitions.saveLibraryImport(info.libraryId, LibraryImportSettings(patterns, directoryId))
                if (refusal == null) {
                    onSaved()
                } else {
                    examples = refusal.examples
                    issues = refusal.issues
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = "Couldn't save the file names. ${e.acquisitionExplanation()}"
            } finally {
                isSaving = false
            }
        }
    }

    Form(attrs = {
        classes("as-download-client-form")
        attr("aria-label", "File names of ${info.name}")
        onSubmit {
            it.preventDefault()
            save()
        }
    }) {
        H4({ classes("as-setting-label") }) { Text(info.name) }
        val named = presets.mapNotNull { preset -> preset.preset.label?.let { it to preset.patterns } }
        if (named.isNotEmpty()) {
            Chips("Templates") {
                named.forEach { (label, preset) -> ChoiceChip(label, isSelected = patterns == preset) { change(preset) } }
            }
        }
        mainFieldsOf(kind).forEach { field -> PatternField(field, kind, patterns, shownIssues, { target = it }) { change(it) } }
        // Their fields can be hidden.
        shownIssues.filter { it.field == null || it.field in furtherFieldsOf(kind) }.forEach { issue ->
            val message = issue.message(kind, issue.field?.let(patterns::get).orEmpty())
            FormMessage(listOfNotNull(issue.field?.label(kind), message).joinToString(": "), isError = true)
        }
        FileNameExamples(examples, kind, hasIssues = issues.isNotEmpty())
        if (info.folders.size > 1) {
            SelectRow(
                label = "Folder for new titles",
                description = "Titles that are already in the library stay in their folder.",
                options = info.folders.map { it.id to it.path },
                selected = directoryId ?: info.folders.first().id,
                isEnabled = !isSaving,
            ) { directoryId = it }
        }
        Disclosure("Placeholders") {
            Placeholders(kind, target.field.label(kind)) { placeholder ->
                val text = patterns[target.field]
                val start = target.start.coerceIn(0, text.length)
                val end = target.end.coerceIn(start, text.length)
                change(patterns.with(target.field, text.replaceRange(start, end, placeholder)))
                target = PatternTarget(target.field, start + placeholder.length)
            }
        }
        Disclosure("Advanced") {
            furtherFieldsOf(kind).forEach { field -> PatternField(field, kind, patterns, shownIssues, { target = it }) { change(it) } }
            SelectRow(
                label = "Colons in titles",
                description = "Not all systems allow them in file names.",
                options = ColonStyle.entries.sortedByDescending { it == ColonStyle.SMART }.map { it to it.label },
                selected = patterns.colonStyle ?: ColonStyle.SMART,
                isEnabled = !isSaving,
            ) { change(patterns.with(colonStyle = it)) }
            if (kind != MediaKind.MOVIE) {
                SelectRow(
                    label = "Files with several episodes",
                    description = null,
                    options = EpisodeStyle.entries.sortedByDescending { it == EpisodeStyle.PREFIXED_RANGE }.map { it to it.label },
                    selected = patterns.episodeStyle ?: EpisodeStyle.PREFIXED_RANGE,
                    isEnabled = !isSaving,
                ) { change(patterns.with(episodeStyle = it)) }
            }
        }
        error?.let { FormMessage(it, isError = true) }
        Div({ classes("d-flex", "flex-wrap", "gap-2", "mt-3") }) {
            Button({
                type(ButtonType.Submit)
                classes("as-btn-primary")
                if (isSaving || issues.isNotEmpty()) disabled()
            }) { Text("Save") }
            SettingsButton("Cancel", isEnabled = !isSaving, onClick = onCancel)
        }
    }
}

/** The selected text of the field that was edited last. */
private class PatternTarget(
    val field: FileNamePatternField,
    val start: Int = Int.MAX_VALUE,
    val end: Int = start,
)

/** Patterns can be long, so the field grows with them. */
@Composable
private fun PatternField(
    field: FileNamePatternField,
    kind: MediaKind,
    patterns: FileNamePatterns,
    issues: List<FileNameIssue>,
    onEdited: (PatternTarget) -> Unit,
    onChange: (FileNamePatterns) -> Unit,
) {
    val problem = issues.firstOrNull { it.field == field }?.message(kind, patterns[field])
    Label(attrs = { classes("d-block", "my-3") }) {
        Span({ classes("as-setting-label") }) { Text(field.label(kind)) }
        TextArea(patterns[field]) {
            field.default?.let { placeholder(it) }
            attr("rows", "1")
            attr("autocomplete", "off")
            attr("autocapitalize", "off")
            attr("spellcheck", "false")
            maxLength(FILE_NAME_PATTERN_LENGTH_MAX)
            classes("form-control", "mt-1", "as-pattern-field")
            if (problem != null) attr("aria-invalid", "true")
            onInput { onChange(patterns.with(field, it.value.replace("\n", ""))) }
            // Names have no lines.
            onKeyDown { if (it.key == "Enter") it.preventDefault() }
            onBlur { event ->
                val input = event.target as? HTMLTextAreaElement ?: return@onBlur
                onEdited(PatternTarget(field, input.selectionStart ?: Int.MAX_VALUE, input.selectionEnd ?: Int.MAX_VALUE))
            }
        }
        if (problem != null) Div({ classes("as-setting-problem") }) { Text(problem) }
    }
}

/** What becomes of a title of the library, so nobody has to imagine it. */
@Composable
private fun FileNameExamples(
    examples: List<FileNameExample>,
    kind: MediaKind,
    hasIssues: Boolean,
) {
    if (examples.isEmpty()) return
    Div({
        classes("as-file-name-examples")
        attr("aria-label", "Examples")
        attr("role", "group")
    }) {
        // The path of a file has the folders as well.
        val files = examples.filter { it.field != FileNamePatternField.TITLE_FOLDER && it.field != FileNamePatternField.SEASON_FOLDER }
        val shown = files.ifEmpty { examples }.distinctBy { it.path }
        shown.forEach { example ->
            val label = when {
                shown.size == 1 -> "Example"

                shown.first { it.field == example.field } !== example -> if (kind ==
                    MediaKind.MOVIE
                ) {
                    "File of an edition"
                } else {
                    "File with several episodes"
                }

                else -> example.field?.label(kind) ?: "Example"
            }
            Div({ classes("as-setting-hint") }) { Text(label) }
            Code({ classes("as-file-name-example") }) { Text(example.path) }
            // The issues say the same.
            if (!example.isReadable && !hasIssues) FormMessage("The library couldn't recognize this name.", isError = true)
        }
    }
}

@Composable
private fun Placeholders(
    kind: MediaKind,
    target: String,
    onChoose: (String) -> Unit,
) {
    Div({ classes("as-setting-hint", "mb-2") }) {
        Text(
            "Choose one to insert it into \"$target\". Placeholders are replaced with what is known about a file. Text inside " +
                "the brackets is left out when there is no value, like in {edition-{Edition Tags}}. {movie.title} gives the title in lower case with dots.",
        )
    }
    fileNamePlaceholders(kind).forEach { group ->
        H4({ classes("as-setting-label", "mt-3") }) { Text(group.label) }
        Ul({ classes("list-unstyled", "as-placeholders") }) {
            group.placeholders.forEach { placeholder ->
                Li {
                    Button({
                        classes("as-placeholder")
                        type(ButtonType.Button)
                        attr("aria-label", "Insert ${placeholder.token}")
                        onClick { onChoose(placeholder.token) }
                    }) { Code { Text(placeholder.token) } }
                    Text(placeholder.meaning)
                }
            }
        }
    }
}

private fun List<FileNameExample>.pathOf(field: FileNamePatternField): String? = find { it.field == field }?.path
