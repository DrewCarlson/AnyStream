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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import anystream.models.LibraryId
import anystream.screens.admin.ActivityRoutes
import anystream.screens.settings.library.LibrariesScreen
import anystream.screens.settings.library.MediaLinkListScreen
import anystream.screens.settings.sections.DownloadsSection
import anystream.screens.settings.sections.PlaybackSection
import anystream.screens.settings.sections.ServerSection
import anystream.screens.settings.sections.TranscodingSection
import app.softwork.routingcompose.RouteBuilder

@Composable
fun RouteBuilder.SettingsScreen(subscreen: String) {
    SettingsPage(activeKey = if (subscreen == "activity") "library" else subscreen) {
        when (subscreen) {
            "server" -> {
                ServerSection()
            }

            "library" -> {
                ActivityRoutes()
            }

            "activity" -> {
                ActivityRoutes()
            }

            "profiles" -> {
                SettingsSection(
                    title = "Household profiles",
                    subtitle = "Manage users, invites, and permissions.",
                ) { UserManagerScreen() }
            }

            "downloads" -> {
                DownloadsSection()
            }

            "playback" -> {
                PlaybackSection()
            }

            "transcoding" -> {
                TranscodingSection()
            }

            else -> {
                SettingsPlaceholder(subscreen)
            }
        }
    }
}
