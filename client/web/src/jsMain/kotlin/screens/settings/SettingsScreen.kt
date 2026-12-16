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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.models.LibraryId
import anystream.models.Permission
import anystream.screens.admin.ActivityRoutes
import anystream.screens.settings.library.LibrariesScreen
import anystream.screens.settings.library.MediaLinkListScreen
import anystream.screens.settings.sections.AccountSection
import anystream.screens.settings.sections.AdvancedSection
import anystream.screens.settings.sections.ConversionSection
import anystream.screens.settings.sections.DownloadsSection
import anystream.screens.settings.sections.HistorySection
import anystream.screens.settings.sections.ImportSection
import anystream.screens.settings.sections.PersonalStatsSection
import anystream.screens.settings.sections.PlaybackSection
import anystream.screens.settings.sections.PreparedVersionsSection
import anystream.screens.settings.sections.ProfilesSection
import anystream.screens.settings.sections.ServerSection
import app.softwork.routingcompose.RouteBuilder
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.Div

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

            "prepared" -> {
                PreparedVersionsSection()
            }

            "conversion" -> {
                ConversionSection()
            }

            "profiles" -> {
                ProfilesSection()
                Div({ classes("mt-5") }) { AccountSection() }
                UserManager()
            }

            "history" -> {
                route("stats") { PersonalStatsSection() }
                noMatch { HistorySection() }
            }

            "downloads" -> {
                DownloadsSection()
            }

            "playback" -> {
                PlaybackSection()
            }

            "import" -> {
                ImportSection()
            }

            "advanced" -> {
                AdvancedSection()
            }

            else -> {
                val router = Router.current
                val user = LocalAnyStreamClient.current.user
                LaunchedEffect(subscreen) { router.navigate(firstSettingsPath(user.userPermissions()), replace = true) }
            }
        }
    }
}

@Composable
private fun UserManager() {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(null)
    val user = remember { client.user.authedUser() } ?: return
    if (Permission.Global !in permissions.orEmpty()) return
    Div({ classes("mt-5") }) {
        SettingsSection(
            title = "Users",
            subtitle = "Change what users may do, and invite new ones.",
        ) { UserManagerScreen(user.id) }
    }
}
