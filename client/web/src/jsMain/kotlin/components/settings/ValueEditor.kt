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
package anystream.components.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** Changes one setting of a page that needs more space than its row has. */
@Composable
internal fun ValueDialog(
    row: SettingRow,
    onClose: () -> Unit,
) {
    var hasChanges by remember { mutableStateOf(false) }
    var isAsking by remember { mutableStateOf(false) }

    fun close() {
        row.onCancel()
        onClose()
    }

    fun leave() {
        if (hasChanges && !row.isSaving) isAsking = true else close()
    }
    DialogFrame(row.title, onClose = ::leave, attrs = { classes("as-form-dialog") }) {
        ValueEditor(row, isInForm = false, onChanged = { hasChanges = it }, onLeave = ::leave, onClose = onClose)
        if (isAsking) DiscardQuestion(onKeep = { isAsking = false }, onDiscard = ::close)
    }
}

/**
 * The inside of a dialog for a folder, a list or a choice of several.
 *
 * @param isInForm a form keeps every change until it is saved. Without one it is saved here.
 * @param onChanged whether there is something that isn't saved yet.
 * @param onLeave without using what was chosen.
 */
@Composable
internal fun ValueEditor(
    row: SettingRow,
    isInForm: Boolean,
    onChanged: (Boolean) -> Unit = {},
    onLeave: () -> Unit = {},
    onClose: () -> Unit,
) {
    var isSent by remember { mutableStateOf(false) }
    LaunchedEffect(isSent, row.isSaving, row.error) {
        if (!isSent || row.isSaving) return@LaunchedEffect
        isSent = false
        if (row.error == null) onClose()
    }

    fun use(input: SettingInput) {
        if (isInForm) {
            row.onEdit(input)
            onClose()
        } else {
            row.onSave(input)
            isSent = true
        }
    }
    val leave = if (isInForm) onClose else onLeave
    when (val control = row.control) {
        is SettingControl.Folder -> FolderEditor(
            row,
            control,
            if (isInForm) "Back" else "Cancel",
            onLeave = leave,
        ) { use(SettingInput.Values(it)) }

        is SettingControl.Choices -> ChoicesEditor(row, control, isInForm, onChanged, leave, ::use)

        is SettingControl.Entries -> EntriesEditor(row, control, onChanged, leave, ::use)

        else -> LaunchedEffect(Unit) { onClose() }
    }
}

/** @param title of the row, unless it is the whole of a form. */
@Composable
internal fun FolderEditor(
    row: SettingRow,
    control: SettingControl.Folder,
    leaveText: String,
    title: String = row.title,
    help: String? = row.help,
    isBusy: Boolean = row.isSaving,
    error: String? = row.error,
    onLeave: () -> Unit,
    onUse: (path: String) -> Unit,
) {
    val state = rememberFolderBrowserState(control.path)
    FormPart(
        title = title,
        help = help,
        isBusy = isBusy,
        onSubmit = { state.chosen?.let(onUse) },
        footer = {
            if (control.none != null && control.path.isNotEmpty()) FooterButton("Don't use a folder", !isBusy) { onUse("") }
            Span({ classes("as-form-space") })
            FooterButton(leaveText, onClick = onLeave)
            SubmitButton("Use this folder", isEnabled = state.chosen != null && !isBusy)
        },
    ) {
        FolderBrowser(state)
        error?.let { DialogError(it) }
    }
}

@Composable
private fun ChoicesEditor(
    row: SettingRow,
    control: SettingControl.Choices,
    isInForm: Boolean,
    onChanged: (Boolean) -> Unit,
    onLeave: () -> Unit,
    onUse: (SettingInput) -> Unit,
) {
    var selected by remember { mutableStateOf(control.selected) }
    var query by remember { mutableStateOf("") }
    // Those that were chosen before come first, and don't move while others are chosen.
    val options = remember(control.options) {
        if (control.isSearchable) control.options.sortedByDescending { it.value in control.selected } else control.options
    }
    ValuePart(row, isInForm, onLeave, onSubmit = { onUse(SettingInput.Values(selected)) }) {
        if (control.isSearchable) {
            Input(InputType.Search) {
                classes("form-control", "as-value-search")
                value(query)
                placeholder("Search")
                attr("aria-label", "Search in ${row.title}")
                attr("autocomplete", "off")
                onInput { query = it.value }
                // Isn't the end of the choice.
                onKeyDown { if (it.key == "Enter") it.preventDefault() }
            }
        }
        val shown = options.filter { it.title.contains(query.trim(), ignoreCase = true) }
        if (shown.isEmpty()) P({ classes("as-setting-hint") }) { Text("Nothing found") }
        CheckList(shown, selected, attrs = { attr("aria-label", row.title) }) { next ->
            selected = next
            onChanged(next.toSet() != control.selected.toSet())
        }
    }
}

@Composable
private fun EntriesEditor(
    row: SettingRow,
    control: SettingControl.Entries,
    onChanged: (Boolean) -> Unit,
    onLeave: () -> Unit,
    onUse: (SettingInput) -> Unit,
) {
    var entries by remember { mutableStateOf(control.entries) }
    ValuePart(
        row = row,
        isInForm = false,
        onLeave = onLeave,
        onSubmit = { onUse(SettingInput.Amounts(entries.filter { it.text.isNotBlank() })) },
    ) {
        EntryList(row, control, entries) { next ->
            onChanged(next != control.entries)
            entries = next
        }
    }
}

@Composable
private fun ValuePart(
    row: SettingRow,
    isInForm: Boolean,
    onLeave: () -> Unit,
    onSubmit: () -> Unit,
    content: @Composable () -> Unit,
) {
    FormPart(
        title = row.title,
        help = listOfNotNull(row.help, row.range).joinToString("\n").ifEmpty { null },
        isBusy = row.isSaving,
        onSubmit = onSubmit,
        footer = {
            FooterButton(if (isInForm) "Back" else "Cancel", onClick = onLeave)
            SubmitButton(
                text = when {
                    row.isSaving -> "Saving\u2026"
                    isInForm -> "Done"
                    else -> "Save"
                },
                isEnabled = !row.isSaving,
            )
        },
    ) {
        content()
        row.error?.let { DialogError(it) }
    }
}
