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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.EmptyState
import anystream.components.PageHeader
import anystream.components.activity.BiIcon
import anystream.models.Permission
import anystream.models.PlaybackSessionId
import anystream.screens.admin.ActivityRoutes
import anystream.screens.settings.sections.AccountSection
import anystream.screens.settings.sections.ActivitySection
import anystream.screens.settings.sections.AllServerSettingsSection
import anystream.screens.settings.sections.ConversionSection
import anystream.screens.settings.sections.DashboardSection
import anystream.screens.settings.sections.DownloadsSection
import anystream.screens.settings.sections.HardwareSection
import anystream.screens.settings.sections.HistorySection
import anystream.screens.settings.sections.HomeScreenSection
import anystream.screens.settings.sections.ImportSection
import anystream.screens.settings.sections.IntegrationsSection
import anystream.screens.settings.sections.MaintenanceSection
import anystream.screens.settings.sections.NetworkSection
import anystream.screens.settings.sections.PersonalStatsSection
import anystream.screens.settings.sections.PlaybackSection
import anystream.screens.settings.sections.PlaybackStatisticsSection
import anystream.screens.settings.sections.PlayingDetails
import anystream.screens.settings.sections.ProfilesSection
import anystream.screens.settings.sections.SubtitlesSection
import app.softwork.routingcompose.RouteBuilder
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private const val FIRST_SECTION = "account"

/** Addresses from before the sections were arranged by who they are for. */
private val MOVED_SECTIONS = mapOf(
    "advanced" to "/settings/maintenance",
    "prepared" to "/settings/conversion",
)

/** Pages without an entry of their own, and the section that leads to them. */
private val PARENT_SECTIONS = mapOf(
    "dashboard" to "server",
    "import" to "integrations",
    "system" to "maintenance",
)

/** All sections. Only small windows show them without a section next to it. */
@Composable
fun SettingsOverview() {
    SettingsPage(activeKey = FIRST_SECTION, isOverview = true) { AccountSection() }
}

@Composable
fun RouteBuilder.SettingsScreen(section: String) {
    val movedTo = MOVED_SECTIONS[section]
    if (movedTo != null) {
        noMatch { redirect(movedTo) }
        return
    }
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val entryKey = PARENT_SECTIONS[section] ?: section
    val entry = SETTINGS_GROUPS.firstNotNullOfOrNull { group -> group.sections.find { it.key == entryKey } }
    SettingsPage(activeKey = entryKey, isOverview = false) {
        when {
            entry == null -> {
                EmptyState("bi-gear", "Page not found", "Choose another page from the settings.")
            }

            !entry.isVisibleTo(permissions.orEmpty()) -> {
                EmptyState("bi-lock", "You can't change these settings", "Ask a server administrator for permission.")
            }

            else -> {
                SettingsContent(section)
            }
        }
    }
}

@Composable
private fun RouteBuilder.SettingsContent(section: String) {
    when (section) {
        "account" -> {
            AccountSection()
        }

        "profiles" -> {
            ProfilesSection()
        }

        "home" -> {
            HomeScreenSection()
        }

        "playback" -> {
            PlaybackSection()
        }

        "subtitles" -> {
            SubtitlesSection()
        }

        "history" -> {
            route("stats") { PersonalStatsSection() }
            noMatch { HistorySection() }
        }

        "server", "dashboard" -> {
            route("playing") {
                string { id -> PlayingDetails(PlaybackSessionId(id)) }
                noMatch { redirect("/settings/server") }
            }
            noMatch { DashboardSection() }
        }

        "activity" -> {
            ActivitySection()
        }

        "library" -> {
            ActivityRoutes()
        }

        "users" -> {
            LocalAnyStreamClient.current.user
                .authedUser()
                ?.let { UserManagerScreen(it.id) }
        }

        "statistics" -> {
            PlaybackStatisticsSection()
        }

        "downloads" -> {
            DownloadsSection()
        }

        "conversion" -> {
            route("hardware") { HardwareSection() }
            noMatch { ConversionSection() }
        }

        "network" -> {
            NetworkSection()
        }

        "integrations" -> {
            IntegrationsSection()
        }

        "import" -> {
            ImportSection()
        }

        "maintenance" -> {
            MaintenanceSection()
        }

        "system" -> {
            AllServerSettingsSection()
        }
    }
}

@Composable
private fun SettingsPage(
    activeKey: String,
    isOverview: Boolean,
    content: @Composable () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    LaunchedEffect(activeKey, isOverview) { document.querySelector(".as-settings-page")?.scrollTop = 0.0 }
    Div({
        classes("as-settings-page")
        if (isOverview) classes("is-overview")
    }) {
        PageHeader("Settings")
        CardLink("/settings", { classes("as-settings-back") }) {
            BiIcon("bi-chevron-left")
            Text("Settings")
        }
        Div({ classes("as-settings-layout") }) {
            SettingsNav(activeKey, permissions.orEmpty())
            Div({ classes("as-settings-content") }) { content() }
        }
    }
}

@Composable
private fun SettingsNav(
    activeKey: String,
    permissions: Set<Permission>,
) {
    var query by remember { mutableStateOf("") }
    val search = query.trim()
    val groups = SETTINGS_GROUPS.map { group ->
        group.label to group.sections.filter {
            it.isVisibleTo(permissions) && (it.label.contains(search, ignoreCase = true) || it.matchingTopics(search).isNotEmpty())
        }
    }
    Nav({
        classes("as-settings-nav")
        attr("aria-label", "Settings")
    }) {
        Input(InputType.Search) {
            classes("form-control", "as-settings-search")
            attr("aria-label", "Search settings")
            placeholder("Search settings")
            value(query)
            onInput { query = it.value }
        }
        groups.forEach { (label, sections) ->
            if (sections.isEmpty()) return@forEach
            Div({
                classes("as-settings-nav-title")
                attr("aria-hidden", "true")
            }) { Text(label) }
            Ul({
                classes("list-unstyled")
                attr("aria-label", label)
            }) {
                sections.forEach { section ->
                    Li {
                        SettingsNavLink(
                            section = section,
                            isActive = section.key == activeKey,
                            found = if (search.isEmpty()) emptyList() else section.matchingTopics(search),
                        )
                    }
                }
            }
        }
        // Always there, as screen readers only announce changes of its text.
        P({
            classes("as-setting-hint")
            attr("role", "status")
        }) { if (groups.all { it.second.isEmpty() }) Text("Nothing found") }
    }
}

@Composable
private fun SettingsNavLink(
    section: SettingsSectionDef,
    isActive: Boolean,
    found: List<String>,
) {
    CardLink(section.url, {
        classes("as-settings-nav-item")
        if (isActive) {
            classes("active")
            attr("aria-current", "page")
        }
    }) {
        BiIcon(section.icon)
        Div({ classes("as-settings-nav-label") }) {
            Text(section.label)
            if (found.isNotEmpty()) Span({ classes("as-setting-hint") }) { Text(found.joinToString()) }
        }
        BiIcon("bi-chevron-right", listOf("as-settings-nav-chevron"))
    }
}
