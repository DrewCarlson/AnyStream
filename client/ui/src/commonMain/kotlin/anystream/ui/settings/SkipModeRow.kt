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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.SkipMode
import anystream.ui.LocalAppGraph

private val modes = SkipMode.entries.map { it to it.label }

@Composable
internal fun SkipModeRow() {
    val preferences = LocalAppGraph.current.client.playbackPreferences
    var skipMode by remember { mutableStateOf(preferences.skipMode) }
    ChoiceRow(
        label = "Intros, recaps and credits",
        description = "What happens when the server knows where they are",
        options = modes,
        selected = skipMode,
        isEnabled = true,
        onSelect = {
            preferences.skipMode = it
            skipMode = it
        },
    )
}
