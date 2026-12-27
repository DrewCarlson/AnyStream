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
package anystream.ui.forms

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus

/** A password, key or PIN. The saved one can only be replaced or removed, as nobody knows it. */
@Composable
internal fun SecretEntry(
    row: SettingRow,
    control: SettingControl.Secret,
    end: FieldEnd,
    modifier: Modifier = Modifier,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    var isReplacing by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val isPin = row.kind == FieldKind.PIN
    when {
        control.isRemoved -> {
            FieldHelp("Is removed when you save.")
            FormButton("Keep it", { row.onCancel() }, Modifier.takesFormFocus())
        }

        control.isSaved && !isReplacing && control.entered.isEmpty() && row.error == null -> {
            FieldHelp("Saved")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                FormButton("Replace", { isReplacing = true }, Modifier.takesFormFocus())
                if (!row.isRequired) FormButton("Remove", row.onRestore, Modifier.takesFormFocus(), ButtonKind.DANGEROUS)
            }
        }

        isPin && LocalKeyFocus.current.isTelevision -> {
            PinPad(
                pin = control.entered,
                onChange = { row.onEdit(SettingInput.Values(it)) },
                name = row.title,
                maxLength = row.maxLength ?: PIN_MAX,
                modifier = Modifier.focusRequester(field),
            )
        }

        else -> {
            SecretField(
                value = control.entered,
                onValueChange = { row.onEdit(SettingInput.Values(it)) },
                name = row.title,
                end = end,
                modifier = Modifier.focusRequester(field),
                error = row.error,
                isPin = isPin,
                maxLength = row.maxLength ?: if (isPin) PIN_MAX else null,
            )
        }
    }
    // The button that was pressed is gone.
    LaunchedEffect(isReplacing) { if (isReplacing) field.requestFocus() }
}
