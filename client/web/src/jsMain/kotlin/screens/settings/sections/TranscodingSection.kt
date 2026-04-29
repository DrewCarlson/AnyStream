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
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsToggleList
import anystream.screens.settings.ToggleRowData

@Composable
fun TranscodingSection() {
    SettingsSection(
        title = "Transcoding",
        subtitle = "Hardware acceleration via Intel Quick Sync.",
    ) {
        SettingsToggleList(
            listOf(
                ToggleRowData("Hardware acceleration", "Enabled · Intel Quick Sync", defaultOn = true),
                ToggleRowData("Allow 4K transcoding", "Off (direct stream only)", defaultOn = false),
                ToggleRowData("Max bitrate (remote)", "20 Mbps", defaultOn = true),
                ToggleRowData("Subtitle burn-in", "Only when required", defaultOn = true),
            ),
        )
    }
}
