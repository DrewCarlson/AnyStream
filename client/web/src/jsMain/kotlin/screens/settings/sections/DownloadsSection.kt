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
fun DownloadsSection() {
    SettingsSection(
        title = "Downloads",
        subtitle = "Connected to qBittorrent · SABnzbd · Real-Debrid",
    ) {
        SettingsToggleList(
            listOf(
                ToggleRowData(
                    label = "Auto-download missing episodes",
                    description = "New episodes are fetched as soon as they're available.",
                    defaultOn = true,
                ),
                ToggleRowData(
                    label = "Preferred quality",
                    description = "2160p HDR · fallback to 1080p",
                    defaultOn = true,
                ),
                ToggleRowData(
                    label = "Offline downloads on mobile",
                    description = "Allow users to save titles to device.",
                    defaultOn = true,
                ),
                ToggleRowData(
                    label = "Download schedule",
                    description = "Only between 22:00 – 07:00",
                    defaultOn = false,
                ),
            ),
        )
    }
}
