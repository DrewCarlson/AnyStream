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
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.SettingAmount
import anystream.presentation.settings.pages.SettingControl
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus

/** Several texts or numbers, each in its own field. */
@Composable
internal fun EntryList(
    control: SettingControl.Entries,
    onChange: (List<SettingAmount>) -> Unit,
    name: String,
    kind: FieldKind,
    end: FieldEnd,
    modifier: Modifier = Modifier,
    error: String? = null,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    val keyFocus = LocalKeyFocus.current
    val addButton = remember { FocusRequester() }
    val newField = remember { FocusRequester() }
    var added by remember { mutableStateOf<Int?>(null) }
    // Something has to be entered where none isn't an answer.
    val entries = control.entries.ifEmpty {
        if (control.none == null) listOf(SettingAmount("", control.units.firstOrNull())) else emptyList()
    }
    LaunchedEffect(added, entries.size) {
        if (added != entries.lastIndex) return@LaunchedEffect
        newField.requestFocus()
        added = null
    }
    if (entries.isEmpty()) control.none?.let { FieldHelp(it) }
    entries.forEachIndexed { index, entry ->
        // The fields keep their place, only their text moves up.
        key(index) {
            fun change(value: SettingAmount) = onChange(entries.mapIndexed { place, former -> if (place == index) value else former })
            val label = if (entries.size == 1) name else "$name ${index + 1}"
            val field = if (index == added) Modifier.focusRequester(newField) else Modifier
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xxs)) {
                if (control.isNumber) {
                    AmountInput(
                        amount = entry,
                        onChange = ::change,
                        units = control.units,
                        unit = null,
                        name = label,
                        end = end,
                        error = error,
                        modifier = Modifier.weight(1f).then(field),
                    )
                } else {
                    TextInput(
                        value = entry.text,
                        onValueChange = { change(entry.copy(text = it)) },
                        name = label,
                        end = end,
                        keyboard = kind.keyboard(end.action),
                        error = error,
                        example = control.example,
                        isMono = kind.isMono,
                        modifier = Modifier.weight(1f).then(field),
                    )
                }
                if (entries.size > 1 || control.none != null) {
                    FormIconButton(
                        icon = Icons.Rounded.Close,
                        label = "Remove ${entry.text}".trim(),
                        onClick = {
                            // This button is gone in a moment.
                            if (keyFocus.isShown) addButton.requestFocus()
                            onChange(entries.filterIndexed { place, _ -> place != index })
                        },
                    )
                }
            }
        }
    }
    FormButton(
        text = "Add",
        onClick = {
            added = entries.size
            onChange(entries + SettingAmount("", entries.lastOrNull()?.unit ?: control.units.firstOrNull()))
        },
        icon = Icons.Rounded.Add,
        modifier = Modifier.focusRequester(addButton).takesFormFocus(),
    )
}

/** Where each character counts. */
internal val FieldKind.isMono: Boolean get() = this == FieldKind.URL || this == FieldKind.PATH
