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
import anystream.presentation.player.CINEMA_MODE
import anystream.presentation.player.CINEMA_MODE_DESCRIPTION
import anystream.presentation.player.CinemaSettings

@Composable
internal fun CinemaSettingsGroup(settings: CinemaSettings) {
    SettingsGroup("Movies", description = "On all your devices") {
        if (settings.hasFailedToSave) SettingsMessage("Couldn't save your choice. Try again.", isError = true)
        ToggleRow(
            label = CINEMA_MODE,
            description = CINEMA_MODE_DESCRIPTION,
            isChecked = settings.isOn,
            isEnabled = !settings.isSaving,
            onCheckedChange = settings.onChange,
        )
    }
}
