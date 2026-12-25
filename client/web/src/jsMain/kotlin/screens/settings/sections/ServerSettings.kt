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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.EmptyState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.Disclosure
import anystream.models.api.SettingView
import anystream.presentation.server.choices
import anystream.presentation.server.hint
import anystream.presentation.server.isSecret
import anystream.presentation.server.isUsed
import anystream.presentation.server.label
import anystream.presentation.server.matching
import anystream.presentation.server.settingRejection
import anystream.presentation.server.text
import anystream.presentation.server.toCategories
import anystream.presentation.server.toValue
import anystream.screens.settings.SettingRow
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsToggleRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea

internal class ServerSettings(
    val loaded: Loaded<List<SettingView>>,
    /** Rows are created again when a value couldn't be saved, as the browser keeps showing the choice. */
    val failures: Int,
    val isSaving: Boolean,
    val onSave: (SettingView, String) -> Unit,
    val onReset: (SettingView) -> Unit,
)

@Composable
internal fun rememberServerSettings(): ServerSettings {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val loaded = rememberLoaded { client.settings.list().filter { it.isUsed } }
    var failures by remember { mutableIntStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }

    fun change(
        setting: SettingView,
        request: suspend () -> Unit,
    ) {
        if (isSaving) return
        isSaving = true
        scope.launch {
            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failures += 1
                toaster.show("Couldn't change ${setting.label}", ToastLevel.Error, e.settingRejection())
            } finally {
                isSaving = false
            }
            loaded.load()
        }
    }
    return ServerSettings(
        loaded = loaded,
        failures = failures,
        isSaving = isSaving,
        onSave = { setting, value -> change(setting) { client.settings.update(setting.key, value) } },
        onReset = { setting -> change(setting) { client.settings.reset(setting.key) } },
    )
}

/** The settings with one of the [prefixes], once they are loaded. Older servers don't have all of them. */
@Composable
internal fun ServerSettingsGroup(
    settings: ServerSettings,
    title: String,
    vararg prefixes: String,
    hint: String? = null,
) {
    val shown = settings.loaded.value
        ?.filter { setting -> prefixes.any { setting.key.startsWith(it) } }
        .orEmpty()
    if (shown.isEmpty()) return
    SettingsGroup(title, hint) { ServerSettingRows(settings, shown) }
}

@Composable
private fun ServerSettingRows(
    settings: ServerSettings,
    shown: List<SettingView>,
) = shown.forEach { setting -> key(setting.key) { ServerSettingRow(settings, setting) } }

@Composable
private fun ServerSettingRow(
    settings: ServerSettings,
    setting: SettingView,
) {
    val choices = setting.choices
    when {
        setting.type == "bool" -> {
            SettingsToggleRow(
                label = setting.label,
                description = setting.hint,
                checked = setting.text == "true",
                isEnabled = !settings.isSaving,
                onCheckedChange = { settings.onSave(setting, it.toString()) },
            )
        }

        choices.isNotEmpty() -> {
            key(settings.failures) {
                SelectRow(
                    label = setting.label,
                    description = setting.hint,
                    options = choices,
                    selected = setting.text,
                    isEnabled = !settings.isSaving,
                ) { settings.onSave(setting, it) }
            }
        }

        else -> {
            TextSettingRow(settings, setting)
        }
    }
}

/** What was entered stays until it could be saved. */
@Composable
private fun TextSettingRow(
    settings: ServerSettings,
    setting: SettingView,
) {
    var entered by remember(setting.value) { mutableStateOf(setting.text) }
    val isChanged = entered.trim() != setting.text
    SettingRow(setting.label, setting.hint, isField = false) {
        Form(attrs = {
            classes("as-setting-form")
            onSubmit {
                it.preventDefault()
                if (isChanged && !settings.isSaving) settings.onSave(setting, setting.toValue(entered))
            }
        }) {
            if (setting.type == "json") {
                TextArea(entered) {
                    classes("form-control")
                    attr("aria-label", setting.label)
                    attr("rows", "3")
                    onInput { entered = it.value }
                }
            } else {
                Input(if (setting.isSecret) InputType.Password else InputType.Text) {
                    // It isn't a password of the user, so the browser must not fill it in or offer to save it.
                    if (setting.isSecret) attr("autocomplete", "new-password")
                    if (setting.type == "int") {
                        attr("inputmode", "numeric")
                        classes("is-number")
                    }
                    classes("form-control")
                    attr("aria-label", setting.label)
                    value(entered)
                    onInput { entered = it.value }
                }
            }
            if (isChanged) {
                Button({
                    type(ButtonType.Submit)
                    classes("as-btn-secondary")
                    if (settings.isSaving) disabled()
                }) { Text("Save") }
            } else if (setting.value != setting.defaultValue) {
                IconButton(
                    icon = "bi-arrow-counterclockwise",
                    label = "Restore default for ${setting.label}",
                    isEnabled = !settings.isSaving,
                ) { settings.onReset(setting) }
            }
        }
    }
}

@Composable
fun NetworkSection() {
    val settings = rememberServerSettings()
    SettingsSection("Network and access") {
        LoadingState(settings.loaded, "Couldn't load your settings.")
        ServerSettingsGroup(settings, "At home", "discovery.")
        ServerSettingsGroup(settings, "Away from home", "streaming.remote_max_mbps", "streaming.local_networks")
    }
}

/** Every setting, also those that other pages show together with what they are for. */
@Composable
fun AllServerSettingsSection() {
    val settings = rememberServerSettings()
    var query by remember { mutableStateOf("") }
    SettingsSection("All server settings", "These settings apply to all users.") {
        LoadingState(settings.loaded, "Couldn't load your settings.")
        val all = settings.loaded.value ?: return@SettingsSection
        Input(InputType.Search) {
            classes("form-control", "as-settings-search")
            attr("aria-label", "Search server settings")
            placeholder("Search server settings")
            value(query)
            onInput { query = it.value }
        }
        val search = query.trim()
        val found = all.matching(search)
        if (found.isEmpty()) EmptyState("bi-search", "No settings match \"$search\"")
        found.toCategories().forEach { category ->
            key(category.id) {
                SettingsGroup(category.title) {
                    ServerSettingRows(settings, category.basic)
                    when {
                        category.advanced.isEmpty() -> Unit

                        // What was searched for must not be hidden.
                        search.isNotEmpty() -> ServerSettingRows(settings, category.advanced)

                        else -> Disclosure("Advanced") { Div { ServerSettingRows(settings, category.advanced) } }
                    }
                }
            }
        }
    }
}
