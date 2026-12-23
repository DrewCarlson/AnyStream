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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.screens.settings.SettingsToggleRow
import anystream.util.GoogleCast

@Composable
internal fun GoogleCastRow() {
    val preferences = LocalAnyStreamClient.current.playbackPreferences
    var isOn by remember { mutableStateOf(preferences.usesGoogleCast) }
    SettingsToggleRow(
        label = "Google Cast",
        description = "Plays on TVs from Chrome. Loads a script from Google when you watch something",
        checked = isOn,
        onCheckedChange = {
            preferences.usesGoogleCast = it
            isOn = it
            // Otherwise the player loads it.
            if (!it) GoogleCast.turnOff()
        },
    )
}
