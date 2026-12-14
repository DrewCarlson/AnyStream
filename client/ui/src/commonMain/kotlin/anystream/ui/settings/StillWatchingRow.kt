/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.ui.LocalAppGraph

@Composable
internal fun StillWatchingRow() {
    val preferences = LocalAppGraph.current.client.playbackPreferences
    var isOn by remember { mutableStateOf(preferences.asksIfStillWatching) }
    ToggleRow(
        label = "Ask if you are still watching",
        description = "After several episodes and two hours without any input",
        isChecked = isOn,
        isEnabled = true,
        onCheckedChange = {
            preferences.asksIfStillWatching = it
            isOn = it
        },
    )
}
