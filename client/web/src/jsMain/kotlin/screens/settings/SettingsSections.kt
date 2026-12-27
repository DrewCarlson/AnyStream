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
package anystream.screens.settings

import anystream.components.activity.ACTIVITY_PERMISSIONS
import anystream.models.Permission

/** A page of the settings. The search also finds it by its [topics]. */
data class SettingsSectionDef(
    val key: String,
    val label: String,
    val icon: String,
    /** One of these is needed to use it, none for what is about the users themselves. */
    val permissions: Set<Permission> = emptySet(),
    val topics: List<String>,
) {
    val url: String get() = "/settings/$key"

    fun isVisibleTo(user: Set<Permission>): Boolean = permissions.isEmpty() || permissions.any { Permission.check(it, user) }

    /** What [query] finds besides the name of the page. */
    fun matchingTopics(query: String): List<String> = topics.filter { it.contains(query.trim(), ignoreCase = true) }
}

class SettingsGroupDef(
    val label: String,
    val sections: List<SettingsSectionDef>,
)

private val SERVER = setOf(Permission.ConfigureSystem)

val SETTINGS_GROUPS = listOf(
    SettingsGroupDef(
        label = "You",
        sections = listOf(
            SettingsSectionDef(
                key = "account",
                label = "Account",
                icon = "bi-person",
                topics = listOf("Password", "Signed-in devices", "Two-step login", "Trakt, Last.fm and ListenBrainz", "API keys"),
            ),
            SettingsSectionDef(
                key = "profiles",
                label = "Profiles",
                icon = "bi-people",
                topics = listOf("Switch profile", "Kids", "Age limit", "PIN"),
            ),
            SettingsSectionDef(
                key = "home",
                label = "Home screen",
                icon = "bi-house",
                topics = listOf("Rows", "Order", "Continue watching"),
            ),
            SettingsSectionDef(
                key = "playback",
                label = "Playback",
                icon = "bi-play-circle",
                topics = listOf(
                    "Quality",
                    "Audio language",
                    "Skip intros and credits",
                    "Still watching",
                    "Theme music",
                    "Normalize volume",
                    "Crossfade",
                ),
            ),
            SettingsSectionDef(
                key = "subtitles",
                label = "Subtitles",
                icon = "bi-badge-cc",
                topics = listOf("Subtitle language", "Size", "Color", "Background", "Position", "SDH subtitles"),
            ),
            SettingsSectionDef(
                key = "history",
                label = "History",
                icon = "bi-clock-history",
                topics = listOf("What you watched", "Clear history"),
            ),
        ),
    ),
    SettingsGroupDef(
        label = "Server",
        sections = listOf(
            SettingsSectionDef(
                key = "server",
                label = "Dashboard",
                icon = "bi-speedometer2",
                permissions = SERVER,
                topics = listOf("Now playing", "CPU", "Memory", "Storage", "Network"),
            ),
            SettingsSectionDef(
                key = "activity",
                label = "Activity",
                icon = "bi-activity",
                permissions = ACTIVITY_PERMISSIONS,
                topics = listOf("Running tasks", "Progress", "Files that need attention", "Pause background work"),
            ),
            SettingsSectionDef(
                key = "library",
                label = "Libraries",
                icon = "bi-collection",
                permissions = setOf(Permission.ManageCollection, Permission.ConfigureSystem),
                topics = listOf("Folders", "Scan", "Files that need attention", "Missing files", "NFO files", "Storage", "Duplicates"),
            ),
            SettingsSectionDef(
                key = "users",
                label = "Users",
                icon = "bi-person-gear",
                permissions = setOf(Permission.Global),
                topics = listOf("Invites", "Permissions", "Age limit", "Streaming limits", "Reset a password"),
            ),
            SettingsSectionDef(
                key = "statistics",
                label = "Statistics",
                icon = "bi-bar-chart",
                permissions = setOf(Permission.Global),
                topics = listOf("Watch history of all users", "Most watched"),
            ),
            SettingsSectionDef(
                key = "conversion",
                label = "Transcoding",
                icon = "bi-lightning-charge",
                permissions = setOf(Permission.ManageCollection, Permission.ConfigureSystem),
                topics = listOf("Optimized versions", "Storage limit", "Simultaneous transcodes", "Hardware acceleration", "HDR"),
            ),
            SettingsSectionDef(
                key = "downloads",
                label = "Downloads",
                icon = "bi-download",
                permissions = SERVER,
                topics = listOf("qBittorrent", "SABnzbd", "Torrents", "Usenet", "Download folder", "Path mapping", "Seeding", "File names"),
            ),
            SettingsSectionDef(
                key = "network",
                label = "Network and access",
                icon = "bi-globe",
                permissions = SERVER,
                topics = listOf("Server name", "Local network discovery", "Home network", "Remote bandwidth limit"),
            ),
            SettingsSectionDef(
                key = "integrations",
                label = "Integrations",
                icon = "bi-puzzle",
                permissions = SERVER,
                topics = listOf(
                    "Webhooks",
                    "Plugins",
                    "Import from Plex or Jellyfin",
                    "OpenSubtitles",
                    "Last.fm and Trakt",
                    "DLNA",
                ),
            ),
            SettingsSectionDef(
                key = "maintenance",
                label = "Maintenance",
                icon = "bi-tools",
                permissions = SERVER,
                topics = listOf("Health", "Backups", "Scheduled tasks", "Log", "All server settings"),
            ),
        ),
    ),
)
