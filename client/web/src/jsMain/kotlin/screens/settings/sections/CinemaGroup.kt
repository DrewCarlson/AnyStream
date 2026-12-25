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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import anystream.LocalAnyStreamClient
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.presentation.player.CINEMA_MODE
import anystream.presentation.player.CINEMA_MODE_DESCRIPTION
import anystream.presentation.player.rememberCinemaSettings
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsToggleRow

@Composable
internal fun CinemaGroup() {
    val settings = rememberCinemaSettings(LocalAnyStreamClient.current.cinema) ?: return
    val toaster = LocalToaster.current
    LaunchedEffect(settings.hasFailedToSave) {
        if (settings.hasFailedToSave) toaster.show("Couldn't save your choice", ToastLevel.Error)
    }
    SettingsGroup("Movies", hint = "Applies to all your devices.") {
        // The browser keeps showing the choice that could not be saved.
        key(settings.hasFailedToSave) {
            SettingsToggleRow(
                label = CINEMA_MODE,
                description = CINEMA_MODE_DESCRIPTION,
                checked = settings.isOn,
                isEnabled = !settings.isSaving,
                onCheckedChange = settings.onChange,
            )
        }
    }
}
