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

import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow

/** A form for what an own presenter saves, with the same fields as the settings. */
internal fun smallForm(
    id: String,
    title: String,
    rows: List<SettingRow>,
    mainText: String,
    onMain: () -> Unit,
    onClose: () -> Unit,
    help: String? = null,
    isBusy: Boolean = false,
    hasChanges: Boolean = false,
    error: String? = null,
    errorCount: Int = 0,
) = SettingFormModel(
    id = id,
    title = title,
    help = help,
    rows = rows,
    isBusy = isBusy,
    hasChanges = hasChanges,
    error = error,
    testResult = null,
    onSave = onMain,
    onTest = null,
    onDismiss = onClose,
    errorCount = errorCount,
    mainText = mainText,
)

/** A field for a password or key that is never kept. */
internal fun secretRow(
    id: String,
    title: String,
    entered: String,
    error: String? = null,
    onChange: (String) -> Unit,
): SettingRow {
    val change = { input: SettingInput -> onChange((input as? SettingInput.Values)?.values?.firstOrNull().orEmpty()) }
    return SettingRow(
        id = id,
        title = title,
        help = null,
        range = null,
        control = SettingControl.Secret(isSaved = false, entered = entered, isRemoved = false),
        text = null,
        isEnabled = true,
        isSaving = false,
        lockedBy = null,
        note = null,
        error = error,
        needsRestart = false,
        default = null,
        onEdit = change,
        onSave = change,
        onCancel = { onChange("") },
        onRestore = { onChange("") },
        onRun = {},
        isRequired = true,
    )
}

internal const val REQUIRED = "This can't be empty."
