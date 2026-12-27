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
package anystream.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import anystream.ui.forms.FormSheet
import anystream.ui.forms.savesAtOnce

/** Changes one setting. It stays open until that was saved, so what is wrong can be corrected. */
@Composable
internal fun SettingValueSheet(
    row: SettingRow,
    onClose: () -> Unit,
) {
    val current by rememberUpdatedState(row)
    val close by rememberUpdatedState(onClose)
    // What was typed isn't kept for the next time.
    DisposableEffect(Unit) { onDispose { current.onCancel() } }

    var entered by remember { mutableStateOf<SettingInput?>(null) }
    var isSent by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf(row.error) }
    var errorCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(isSent, row.isSaving, row.error) {
        if (!isSent || row.isSaving) return@LaunchedEffect
        val error = row.error
        if (error == null) {
            close()
        } else {
            // The row can show what somebody else saved meanwhile. What was entered here replaces it with the next try.
            entered?.let { row.onEdit(it) }
            problem = error
            errorCount += 1
            isSent = false
        }
    }
    val isBusy = isSent || row.isSaving

    fun edit(input: SettingInput?) {
        if (isBusy) return
        problem = null
        entered = input
        if (input == null) row.onCancel() else row.onEdit(input)
    }

    fun save() {
        if (isBusy) return
        val input = entered ?: return onClose()
        isSent = true
        row.onSave(input)
    }
    FormSheet(sheetForm(row, problem, errorCount, isBusy, hasChanges = entered != null, ::edit, ::save, onClose))
}

/** A form with nothing but this [row]. */
private fun sheetForm(
    row: SettingRow,
    problem: String?,
    errorCount: Int,
    isBusy: Boolean,
    hasChanges: Boolean,
    onEdit: (SettingInput?) -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
): SettingFormModel {
    fun form(onRestore: () -> Unit) =
        SettingFormModel(
            id = row.id,
            title = row.title,
            help = null,
            rows = listOf(row.inSheet(problem, onEdit, onRestore)),
            isBusy = isBusy,
            hasChanges = hasChanges,
            error = null,
            testResult = null,
            onSave = onSave,
            onTest = null,
            onDismiss = onClose,
            errorCount = errorCount,
        )
    // Without a button for it the default is saved like any other option.
    val savesAtOnce = form {}.savesAtOnce
    return form {
        onEdit(SettingInput.Default)
        if (savesAtOnce) onSave()
    }
}

private fun SettingRow.inSheet(
    error: String?,
    onEdit: (SettingInput?) -> Unit,
    onRestore: () -> Unit,
) = SettingRow(
    id = id,
    title = title,
    help = help,
    range = range,
    control = control,
    text = text,
    isEnabled = isEnabled,
    isSaving = false,
    lockedBy = lockedBy,
    note = note,
    error = error,
    needsRestart = needsRestart,
    default = default,
    onEdit = onEdit,
    onSave = onEdit,
    onCancel = { onEdit(null) },
    onRestore = onRestore,
    onRun = onRun,
    kind = kind,
    maxLength = maxLength,
    isRequired = isRequired,
)
