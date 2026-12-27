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
import androidx.compose.runtime.DisposableEffect
import anystream.screens.settings.SettingRow
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Text

@Composable
internal fun <T> SelectRow(
    label: String,
    description: String?,
    options: List<Pair<T, String>>,
    selected: T,
    isEnabled: Boolean,
    onSelect: (T) -> Unit,
) {
    SettingRow(label, description) {
        Select({
            classes("form-select", "w-auto")
            if (!isEnabled) disabled()
            onChange { event -> event.value?.toIntOrNull()?.let { onSelect(options[it].first) } }
        }) {
            options.forEachIndexed { index, (value, name) ->
                Option(index.toString(), { if (value == selected) selected() }) { Text(name) }
            }
            // The browser ignores the selected attribute once the user has chosen, also when that couldn't be saved.
            val selectedIndex = options.indexOfFirst { it.first == selected }
            DisposableEffect(selectedIndex, options, isEnabled) {
                if (isEnabled) scopeElement.selectedIndex = selectedIndex
                onDispose { }
            }
        }
    }
}
