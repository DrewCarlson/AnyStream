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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.api.PluginBody
import anystream.models.api.PluginFeature
import anystream.models.api.PluginInfo
import anystream.models.api.PluginSettingInfo
import anystream.models.api.PluginSettingType
import io.ktor.http.HttpStatusCode
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.*

private const val WARNING =
    "A plugin has all rights of the server: it can read, change and delete your files, see all users and send " +
        "anything to the internet. Only use plugins from people you trust."

/** Turns plugins on and off that are already on the server. They can't be added here on purpose. */
@Composable
internal fun PluginList() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val plugins = rememberLoaded { client.admin.getPlugins() }
    var isBusy by remember { mutableStateOf(false) }

    /** The id of the plugin in the form. */
    var edited by remember { mutableStateOf<String?>(null) }

    fun change(
        failure: String,
        request: suspend () -> Unit,
    ) {
        if (isBusy) return
        isBusy = true
        scope.launch {
            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val isExplained = (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.UnprocessableEntity
                toaster.show(failure, ToastLevel.Error, e.message.takeIf { isExplained })
            } finally {
                isBusy = false
            }
            plugins.load()
        }
    }

    fun update(
        id: String,
        name: String,
        body: PluginBody,
        onSaved: () -> Unit = {},
    ) = change("$name could not be changed") {
        val problem = client.admin.updatePlugin(id, body).problem
        onSaved()
        if (body.isEnabled && problem != null) toaster.show("$name doesn't run", ToastLevel.Warning, problem)
    }

    FormMessage(WARNING, isError = false)
    LoadingState(plugins, "The plugins could not be loaded.")
    val response = plugins.value ?: return
    P {
        Text("Put the .jar file of a plugin into the folder ")
        Code { Text(response.folder) }
        Text(" on the server and look for plugins. It does nothing until you turn it on.")
    }
    response.problem?.let { FormMessage(it, isError = true) }
    if (response.plugins.isNotEmpty()) {
        Ul({
            classes("list-unstyled", "mb-3")
            attr("aria-label", "Plugins")
        }) {
            response.plugins.forEach { plugin ->
                key(plugin.fileName ?: plugin.id) {
                    PluginRow(
                        plugin = plugin,
                        isEnabled = !isBusy,
                        onEdit = { edited = plugin.id },
                        onToggle = { id ->
                            val question = "Turn on ${plugin.name}? $WARNING"
                            if (plugin.isEnabled || window.confirm(question)) {
                                update(id, plugin.name, PluginBody(isEnabled = !plugin.isEnabled))
                            }
                        },
                    )
                }
            }
        }
    }
    SettingsButton(if (isBusy) "Working…" else "Look for plugins", isEnabled = !isBusy) {
        change("The server could not look for plugins") { client.admin.reloadPlugins() }
    }
    val plugin = response.plugins.firstOrNull { it.id != null && it.id == edited } ?: return
    val id = plugin.id ?: return
    key(id) {
        PluginForm(plugin, isBusy, onCancel = { edited = null }) { settings ->
            update(id, plugin.name, PluginBody(plugin.isEnabled, settings)) { edited = null }
        }
    }
}

@Composable
private fun PluginRow(
    plugin: PluginInfo,
    isEnabled: Boolean,
    onEdit: () -> Unit,
    onToggle: (id: String) -> Unit,
) {
    val id = plugin.id
    val origin = listOfNotNull(
        plugin.version?.let { "Version $it" },
        plugin.author?.let { "by $it" },
        plugin.fileName?.takeIf { it != plugin.name },
    ).joinToString(" · ")
    val features = plugin.features.joinToString { it.label }
    val missing = plugin.settings.firstOrNull { it.isRequired && !it.hasValue }
    SettingsRow(
        title = plugin.name,
        details = listOf(
            plugin.description,
            origin,
            if (features.isEmpty()) "" else "Adds $features",
            if (missing == null || plugin.isEnabled) "" else "Enter \"${missing.title}\" in its settings before you turn it on.",
        ).filter { it.isNotEmpty() },
        problem = plugin.problem ?: plugin.lastFailure?.let { "${it.time.toLocalText()}: ${it.message}" },
        label = {
            val (color, text) = when {
                plugin.isRunning -> "text-bg-success" to "On"
                plugin.problem != null -> "text-bg-danger" to "Problem"
                plugin.isEnabled -> "text-bg-primary" to "Starting"
                else -> "text-bg-secondary" to "Off"
            }
            Span({ classes("badge", color, "ms-2") }) { Text(text) }
        },
    ) {
        if (id != null) {
            if (plugin.isUsable && plugin.settings.isNotEmpty()) {
                SettingsButton("Settings", "Settings of ${plugin.name}", isEnabled, onClick = onEdit)
            }
            if (plugin.isEnabled || plugin.isUsable) {
                val action = if (plugin.isEnabled) "Turn off" else "Turn on"
                SettingsButton(action, "$action ${plugin.name}", isEnabled && (plugin.isEnabled || missing == null)) { onToggle(id) }
            }
        }
    }
}

/** Only passes on what was changed, as the server never tells secrets. */
@Composable
private fun PluginForm(
    plugin: PluginInfo,
    isBusy: Boolean,
    onCancel: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
) {
    val changes = remember { mutableStateMapOf<String, String>() }
    Form(attrs = {
        classes("mt-3")
        attr("aria-label", "Settings of ${plugin.name}")
        onSubmit {
            it.preventDefault()
            if (!isBusy) onSave(changes.toMap())
        }
    }) {
        plugin.settings.forEach { setting ->
            key(setting.key) { PluginField(setting, changes[setting.key]) { changes[setting.key] = it } }
        }
        FormActions("Save settings", !isBusy, onCancel)
    }
}

/** @param changed null as long as it is the value on the server. */
@Composable
private fun PluginField(
    setting: PluginSettingInfo,
    changed: String?,
    onValue: (String) -> Unit,
) {
    val current = changed ?: setting.value
    if (setting.type == PluginSettingType.SWITCH) {
        Div({ classes("mb-3") }) {
            Label(attrs = { classes("form-check") }) {
                CheckboxInput(checked = current == "true") {
                    classes("form-check-input")
                    onChange { onValue(it.value.toString()) }
                }
                Text(setting.title)
            }
            SettingDescription(setting)
        }
        return
    }
    Label(attrs = { classes("d-block", "mb-3") }) {
        Text(if (setting.isRequired) "${setting.title} (required)" else setting.title)
        when (setting.type) {
            PluginSettingType.CHOICE -> {
                Select({
                    classes("form-select", "mt-1")
                    onChange { onValue(it.value.orEmpty()) }
                }) {
                    (listOf(current) + setting.choices).distinct().forEach { choice ->
                        Option(choice, { if (choice == current) selected() }) { Text(choice.ifEmpty { "Not chosen" }) }
                    }
                }
            }

            PluginSettingType.SECRET -> {
                Input(InputType.Password) {
                    // It isn't a password of the user, so the browser must not fill it in or offer to save it.
                    attr("autocomplete", "new-password")
                    value(current)
                    if (setting.hasValue) {
                        placeholder(if (changed == null) "Saved, enter another one to replace it" else "Is removed when you save")
                    }
                    classes("form-control", "mt-1")
                    onInput { onValue(it.value) }
                }
            }

            // A field for numbers has no value as long as only the minus is entered.
            PluginSettingType.TEXT, PluginSettingType.NUMBER, PluginSettingType.SWITCH, null -> {
                Input(InputType.Text) {
                    value(current)
                    classes("form-control", "mt-1")
                    onInput { onValue(it.value) }
                }
            }
        }
        SettingDescription(setting)
    }
}

@Composable
private fun SettingDescription(setting: PluginSettingInfo) {
    if (setting.description.isNotEmpty()) Small({ classes("d-block", "text-secondary") }) { Text(setting.description) }
}

private val PluginFeature.label: String
    get() = when (this) {
        PluginFeature.METADATA -> "titles"
        PluginFeature.SUBTITLES -> "subtitles"
        PluginFeature.NOTIFICATIONS -> "notifications"
        PluginFeature.TASKS -> "regular work"
    }
