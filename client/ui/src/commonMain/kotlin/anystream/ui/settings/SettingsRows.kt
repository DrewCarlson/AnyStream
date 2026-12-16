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
package anystream.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.keepsFocus
import anystream.ui.util.takesFocus

@Composable
internal fun SettingsHeading(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { heading() },
    )
}

/**
 * Shows the name of [selected] and opens a dialog with all [options].
 *
 * @param isEnabled a remote control can still select it otherwise, or the focus would jump away while a change is saved.
 */
@Composable
internal fun <T> ChoiceRow(
    label: String,
    description: String,
    options: List<Pair<T, String>>,
    selected: T,
    isEnabled: Boolean,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    var isChoosing by rememberSaveable { mutableStateOf(false) }
    val selectedIndex = options.indexOfFirst { (value, _) -> value == selected }
    SettingsRow(
        label = label,
        description = description,
        isEnabled = isEnabled,
        modifier = modifier
            .keepsFocus(isFirst)
            .clickable(
                enabled = isEnabled || LocalKeyFocus.current.isShown,
                onClickLabel = "Change",
                role = Role.Button,
                onClick = { if (isEnabled) isChoosing = true },
            ).semantics { if (!isEnabled) disabled() },
    ) {
        Text(
            text = options.getOrNull(selectedIndex)?.second.orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (isChoosing) {
        AlertDialog(
            onDismissRequest = { isChoosing = false },
            modifier = Modifier.arrowKeys(),
            title = { Text(label) },
            text = {
                LazyColumn(
                    state = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0)),
                    modifier = Modifier.selectableGroup(),
                ) {
                    items(options) { (value, name) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .takesFocus(value == selected)
                                .selectable(selected = value == selected, role = Role.RadioButton) {
                                    isChoosing = false
                                    onSelect(value)
                                }.heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = value == selected, onClick = null)
                            Text(name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { isChoosing = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun ToggleRow(
    label: String,
    description: String,
    isChecked: Boolean,
    isEnabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .keepsFocus()
            .toggleable(
                value = isChecked,
                enabled = isEnabled || LocalKeyFocus.current.isShown,
                role = Role.Switch,
                onValueChange = { if (isEnabled) onCheckedChange(it) },
            ).semantics { if (!isEnabled) disabled() }
            .padding(end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsRow(label, description, isEnabled, Modifier.weight(1f))
        Switch(checked = isChecked, onCheckedChange = null, enabled = isEnabled)
    }
}

@Composable
internal fun SettingsRow(
    label: String,
    description: String,
    isEnabled: Boolean,
    modifier: Modifier = Modifier,
    value: @Composable () -> Unit = {},
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .alpha(if (isEnabled) 1f else 0.5f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        value()
    }
}
