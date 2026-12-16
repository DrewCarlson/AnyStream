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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.models.Permission
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

data class SettingsSectionDef(
    val key: String,
    val label: String,
    val icon: String,
    /** One of these is needed to use it, none for what is about the users themselves. */
    val permissions: Set<Permission> = emptySet(),
) {
    fun isVisibleTo(user: Set<Permission>): Boolean = permissions.isEmpty() || permissions.any { Permission.check(it, user) }
}

val SETTINGS_SECTIONS = listOf(
    SettingsSectionDef("server", "Server", "bi-hdd-network", setOf(Permission.ConfigureSystem)),
    SettingsSectionDef("library", "Libraries", "bi-folder", setOf(Permission.ManageCollection, Permission.ConfigureSystem)),
    SettingsSectionDef("prepared", "Prepared versions", "bi-lightning-charge", setOf(Permission.ManageCollection)),
    SettingsSectionDef("conversion", "Conversion", "bi-gpu-card", setOf(Permission.ConfigureSystem)),
    SettingsSectionDef("profiles", "Account & users", "bi-person"),
    SettingsSectionDef("history", "History", "bi-clock-history"),
    SettingsSectionDef("downloads", "Downloads", "bi-cloud-arrow-down", setOf(Permission.ManageTorrents)),
    SettingsSectionDef("playback", "Playback", "bi-play-circle"),
    SettingsSectionDef("import", "Import", "bi-box-arrow-in-down", setOf(Permission.Global)),
    SettingsSectionDef("advanced", "Advanced", "bi-shield-check", setOf(Permission.ConfigureSystem)),
)

/** The first one that the user can use. */
fun firstSettingsPath(permissions: Set<Permission>): String = "/settings/${SETTINGS_SECTIONS.first { it.isVisibleTo(permissions) }.key}"

@Composable
fun SettingsPage(
    activeKey: String,
    content: @Composable () -> Unit,
) {
    Div({
        classes("as-settings-page", "w-100", "overflow-auto")
        style {
            paddingLeft(32.px)
            paddingRight(32.px)
            paddingTop(16.px)
            paddingBottom(60.px)
        }
    }) {
        H1({
            classes("as-settings-title")
            style {
                marginTop(0.px)
                marginBottom(32.px)
                fontSize(44.px)
                letterSpacing((-1.1).px)
                fontWeight(700)
            }
        }) { Text("Settings") }

        Div({ classes("as-settings-layout") }) {
            SettingsNav(activeKey)
            Div({ classes("as-settings-content") }) { content() }
        }
    }
}

@Composable
private fun SettingsNav(activeKey: String) {
    LaunchedEffect(activeKey) {
        document
            .querySelector(".as-settings-nav .active")
            ?.asDynamic()
            ?.scrollIntoView(js("({block: 'nearest', inline: 'nearest'})"))
    }
    val router = Router.current
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    Nav({
        classes("as-settings-nav")
        style { gap(2.px) }
    }) {
        SETTINGS_SECTIONS.filter { it.isVisibleTo(permissions.orEmpty()) }.forEach { section ->
            SettingsNavButton(
                label = section.label,
                icon = section.icon,
                active = section.key == activeKey,
                onClick = { router.navigate("/settings/${section.key}") },
            )
        }
    }
}

@Composable
private fun SettingsNavButton(
    label: String,
    icon: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Button(attrs = {
        attr("type", "button")
        classes("as-settings-nav-item")
        if (active) classes("active")
        onClick { onClick() }
    }) {
        I({ classes("bi", icon) })
        Span({ classes("ms-2") }) { Text(label) }
    }
}

@Composable
fun SettingsSection(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    Div {
        H2({
            style {
                fontSize(24.px)
                marginTop(0.px)
                marginBottom(6.px)
                letterSpacing((-0.4).px)
                fontWeight(600)
            }
        }) { Text(title) }
        if (subtitle != null) {
            P({
                style {
                    opacity(0.55)
                    fontSize(13.px)
                    marginTop(0.px)
                    marginBottom(24.px)
                }
            }) { Text(subtitle) }
        } else {
            Div({ style { marginBottom(24.px) } })
        }
        content()
    }
}

@Composable
fun SettingsSubheading(text: String) {
    H3({
        style {
            fontSize(16.px)
            marginTop(30.px)
            marginBottom(14.px)
            fontWeight(600)
        }
    }) { Text(text) }
}

data class StatCardData(
    val label: String,
    val value: String,
    val sub: String,
)

@Composable
fun SettingsStatGrid(stats: List<StatCardData>) {
    Div({
        classes("as-settings-stat-grid")
        style {
            display(DisplayStyle.Grid)
            gridTemplateColumns("1fr 1fr")
            gap(14.px)
            marginBottom(26.px)
        }
    }) {
        stats.forEach { SettingsStatCard(it) }
    }
}

@Composable
fun SettingsStatCard(data: StatCardData) {
    Div({
        classes("border", "rounded-3")
        style {
            padding(18.px)
            backgroundColor(rgba(255, 255, 255, 0.03))
        }
    }) {
        Div({
            classes("text-uppercase")
            style {
                fontSize(11.px)
                opacity(0.55)
                letterSpacing(0.8.px)
            }
        }) { Text(data.label) }
        Div({
            style {
                fontSize(24.px)
                fontWeight(700)
                marginTop(6.px)
                letterSpacing((-0.4).px)
            }
        }) { Text(data.value) }
        Div({
            style {
                fontSize(11.px)
                opacity(0.72)
                marginTop(2.px)
            }
        }) { Text(data.sub) }
    }
}

data class ToggleRowData(
    val label: String,
    val description: String,
    val defaultOn: Boolean,
)

/**
 * Renders a list of toggle rows with local (non-persisted) state keyed by label.
 * For state that must survive backend round-trips, call [SettingsToggleRow] directly
 * with hoisted state.
 */
@Composable
fun SettingsToggleList(rows: List<ToggleRowData>) {
    Div {
        rows.forEach { data ->
            key(data.label) {
                var checked by remember { mutableStateOf(data.defaultOn) }
                SettingsToggleRow(
                    label = data.label,
                    description = data.description,
                    checked = checked,
                    onCheckedChange = { checked = it },
                )
            }
        }
    }
}

@Composable
fun SettingsToggleRow(
    label: String,
    description: String,
    checked: Boolean,
    isEnabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Label(attrs = {
        classes("as-toggle-row", "d-flex", "align-items-center", "border-bottom")
    }) {
        Div({ classes("flex-grow-1") }) {
            Div({
                style {
                    fontSize(14.px)
                    fontWeight(500)
                }
            }) { Text(label) }
            Div({
                style {
                    fontSize(12.px)
                    opacity(0.55)
                    marginTop(3.px)
                }
            }) { Text(description) }
        }
        SettingsToggle(checked = checked, isEnabled = isEnabled, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun SettingsToggle(
    checked: Boolean,
    isEnabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Span({
        classes("as-toggle")
        if (checked) classes("is-on")
    }) {
        CheckboxInput(checked = checked) {
            classes("as-toggle-input")
            if (!isEnabled) disabled()
            attr("role", "switch")
            attr("aria-checked", checked.toString())
            onChange { onCheckedChange(it.value) }
        }
        Span({ classes("as-toggle-thumb") })
    }
}
