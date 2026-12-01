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
package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.api.SettingView
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.css.DisplayStyle
import org.jetbrains.compose.web.css.FlexDirection
import org.jetbrains.compose.web.css.display
import org.jetbrains.compose.web.css.flexDirection
import org.jetbrains.compose.web.css.gap
import org.jetbrains.compose.web.css.padding
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.H4
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.w3c.dom.HTMLSelectElement

private enum class SettingsTab(
    val id: String,
    val label: String,
) {
    Basic("basic", "Basic"),
    Advanced("advanced", "Advanced"),
}

@Composable
fun SystemSettingsScreen() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    var activeTab by remember { mutableStateOf(SettingsTab.Basic) }
    var refreshTick by remember { mutableStateOf(0) }
    val settings by produceState<List<SettingView>?>(null, refreshTick) {
        value = runCatching { client.settings.list() }.getOrDefault(emptyList())
    }

    Div({
        classes("w-100", "overflow-auto")
        style { padding(32.px) }
    }) {
        H1({ style { property("margin", "0 0 24px 0") } }) { Text("System settings") }

        Div({
            classes("nav", "nav-tabs")
            style { property("margin-bottom", "16px") }
        }) {
            SettingsTab.entries.forEach { tab ->
                Button(attrs = {
                    classes("nav-link")
                    if (activeTab == tab) classes("active")
                    onClick { activeTab = tab }
                }) { Text(tab.label) }
            }
        }

        val rows = settings
        if (rows == null) {
            Div { Text("Loading...") }
        } else {
            val filtered = rows.filter { it.tier.equals(activeTab.id, ignoreCase = true) }
            if (filtered.isEmpty()) {
                Div({ style { property("opacity", "0.55") } }) {
                    Text("No settings in this tier.")
                }
            } else {
                val byCategory = filtered.groupBy { it.category }
                val sortedCategories = byCategory.keys.sorted()
                Div({
                    style {
                        display(DisplayStyle.Flex)
                        flexDirection(FlexDirection.Column)
                        gap(24.px)
                    }
                }) {
                    sortedCategories.forEach { category ->
                        SettingsCategorySection(
                            category = category,
                            settings = byCategory.getValue(category),
                            onSave = { setting, value ->
                                scope.launch {
                                    runCatching { client.settings.update(setting.key, value) }
                                        .onSuccess {
                                            toaster.show(
                                                "Setting saved",
                                                ToastLevel.Success,
                                                setting.title.ifBlank { setting.key },
                                            )
                                            refreshTick += 1
                                        }.onFailure { error ->
                                            // The server tells what is wrong with the value.
                                            val rejection = (error as? AnyStreamClientException)
                                                ?.takeIf { it.response?.status == HttpStatusCode.BadRequest }
                                                ?.message
                                            toaster.show(
                                                rejection ?: "Couldn't save the setting. Try again.",
                                                ToastLevel.Error,
                                            )
                                        }
                                }
                            },
                            onReset = { setting ->
                                scope.launch {
                                    runCatching { client.settings.reset(setting.key) }
                                        .onSuccess {
                                            toaster.show(
                                                "Default restored",
                                                ToastLevel.Success,
                                                setting.title.ifBlank { setting.key },
                                            )
                                            refreshTick += 1
                                        }.onFailure {
                                            toaster.show(
                                                "Couldn't restore the default. Try again.",
                                                ToastLevel.Error,
                                            )
                                        }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCategorySection(
    category: String,
    settings: List<SettingView>,
    onSave: (SettingView, String) -> Unit,
    onReset: (SettingView) -> Unit,
) {
    Div {
        H3({ style { property("margin", "0 0 12px 0") } }) { Text(category) }
        Div({
            style {
                display(DisplayStyle.Flex)
                flexDirection(FlexDirection.Column)
                gap(12.px)
            }
        }) {
            settings.forEach { setting ->
                SettingRow(setting = setting, onSave = onSave, onReset = onReset)
            }
        }
    }
}

@Composable
private fun SettingRow(
    setting: SettingView,
    onSave: (SettingView, String) -> Unit,
    onReset: (SettingView) -> Unit,
) {
    val edits = remember { mutableStateMapOf<String, String>() }
    val current = edits[setting.key] ?: setting.value

    Div({
        classes("border", "rounded-3")
        style { padding(14.px, 16.px) }
    }) {
        H4({
            style {
                property("margin", "0 0 4px 0")
                property("font-size", "15px")
            }
        }) { Text(setting.title.ifBlank { setting.key }) }
        Div({
            style {
                property("font-size", "12px")
                property("opacity", "0.6")
                property("margin-bottom", "8px")
            }
        }) { Text(setting.description) }
        Div({
            style {
                property("font-family", "var(--bs-font-monospace)")
                property("font-size", "11px")
                property("opacity", "0.45")
                property("margin-bottom", "8px")
            }
        }) { Text(setting.key) }

        Div({
            classes("d-flex", "align-items-center")
            style { gap(8.px) }
        }) {
            Div({ style { property("flex-grow", "1") } }) {
                SettingInput(
                    setting = setting,
                    value = current,
                    onValueChange = { edits[setting.key] = it },
                )
            }
            Button(attrs = {
                classes("btn", "btn-sm", "btn-primary")
                onClick { onSave(setting, current) }
            }) { Text("Save") }
            Button(attrs = {
                classes("btn", "btn-sm", "btn-outline-secondary")
                onClick {
                    edits.remove(setting.key)
                    onReset(setting)
                }
            }) { Text("Reset") }
        }
    }
}

@Composable
private fun SettingInput(
    setting: SettingView,
    value: String,
    onValueChange: (String) -> Unit,
) {
    when (setting.type) {
        "bool" -> {
            val isOn = value.equals("true", ignoreCase = true)
            CheckboxInput(checked = isOn) {
                onChange { onValueChange(it.value.toString()) }
            }
        }

        "int" -> {
            Input(type = InputType.Text) {
                classes("form-control", "form-control-sm")
                attr("inputmode", "numeric")
                value(value)
                onInput { onValueChange(it.value) }
            }
        }

        "enum" -> {
            val options = parseEnumChoices(setting.constraints)
            if (options.isEmpty()) {
                Input(type = InputType.Text) {
                    classes("form-control", "form-control-sm")
                    value(value)
                    onInput { onValueChange(it.value) }
                }
            } else {
                Select({
                    classes("form-select", "form-select-sm")
                    onChange { event ->
                        (event.nativeEvent.target as? HTMLSelectElement)
                            ?.value
                            ?.let { onValueChange(it) }
                    }
                }) {
                    options.forEach { choice ->
                        Option(value = choice, attrs = {
                            if (choice == value) selected()
                        }) { Text(choice) }
                    }
                }
            }
        }

        "json" -> {
            TextArea(value = value, attrs = {
                classes("form-control", "form-control-sm")
                attr("rows", "4")
                onInput { onValueChange(it.value) }
            })
        }

        else -> {
            val isSecret = isSecret(setting.constraints)
            Input(type = if (isSecret) InputType.Password else InputType.Text) {
                // It isn't a password of the user, so the browser must not fill it in or offer to save it.
                if (isSecret) attr("autocomplete", "new-password")
                classes("form-control", "form-control-sm")
                value(value)
                onInput { onValueChange(it.value) }
            }
        }
    }
}

private val constraintsJson = Json { ignoreUnknownKeys = true }

private fun isSecret(constraints: String?): Boolean =
    runCatching {
        val element = constraintsJson.parseToJsonElement(constraints.orEmpty()) as? JsonObject
        element
            ?.get("secret")
            ?.jsonPrimitive
            ?.content
            .toBoolean()
    }.getOrDefault(false)

private fun parseEnumChoices(constraints: String?): List<String> {
    if (constraints.isNullOrBlank()) return emptyList()
    return runCatching {
        val element = constraintsJson.parseToJsonElement(constraints)
        val obj = element as? JsonObject ?: return@runCatching emptyList()
        val choices = obj["choices"] ?: obj["values"] ?: obj["options"]
        choices?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    }.getOrDefault(emptyList())
}
