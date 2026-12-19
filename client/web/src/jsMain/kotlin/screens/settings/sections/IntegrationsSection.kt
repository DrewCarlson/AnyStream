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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.models.Permission
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsLink
import anystream.screens.settings.SettingsSection

/** What connects the server with other programs and services. */
@Composable
fun IntegrationsSection() {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val isAdministrator = Permission.Global in permissions.orEmpty()
    val settings = rememberServerSettings()
    SettingsSection("Integrations") {
        SettingsGroup("Other servers and programs") {
            if (isAdministrator) {
                SettingsLink(
                    label = "Import from Plex or Jellyfin",
                    url = "/settings/import",
                    hint = "What everybody watched and rated, their watchlists and playlists",
                )
            }
            SettingsLink("API keys", "/settings/account", "Each key belongs to a user, yours are in your account")
        }
        LoadingState(settings.loaded, "The settings could not be loaded.")
        ServerSettingsGroup(settings, "TVs without an app (DLNA)", "dlna.")
        ServerSettingsGroup(settings, "Subtitles from OpenSubtitles.com", "subtitles.")
        ServerSettingsGroup(
            settings,
            "Last.fm and Trakt",
            "scrobbling.",
            hint = "With these keys, everybody can connect their account there in their own settings. ListenBrainz needs no key.",
        )
        SettingsGroup(
            title = "Webhooks",
            hint = "Tell other programs what happens, like a home automation that dims the lights. " +
                "They get the names of users and of all titles, also of those that others can't see.",
        ) { WebhookList() }
        if (isAdministrator) SettingsGroup("Plugins") { PluginList() }
    }
}
