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
import anystream.client.AnyStreamClientException
import anystream.components.EmptyState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.Disclosure
import anystream.models.api.SettingView
import anystream.screens.settings.SettingRow
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsToggleRow
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

/** The names of the categories on the server, in the order they are shown. */
private val CATEGORIES = listOf(
    "libraries" to "Libraries",
    "metadata" to "Details of titles",
    "images" to "Pictures",
    "subtitles" to "Subtitles",
    "streaming" to "Streaming",
    "hardware" to "Graphics hardware",
    "dlna" to "TVs without an app (DLNA)",
    "network" to "Network",
    "scrobbling" to "Last.fm and Trakt",
    "backups" to "Backups",
    "performance" to "Performance",
)

/** They are stored, but nothing on the server uses them yet. */
private val UNUSED_SETTINGS = setOf(
    "libraries.scan_on_add",
    "libraries.show_unmatched",
    "metadata.preferred_language",
    "metadata.preferred_country",
    "metadata.refresh_enabled",
    "metadata.merge_policy",
    "images.refetch_enabled",
    "ui.recently_added_window",
    "workers.enrich",
    "rate_limits.wire_rps",
    "jobs.max_attempts",
    "parsers.movie",
    "parsers.tv",
    "provider_chains.movie",
    "provider_chains.tv",
)

private class SettingText(
    val title: String,
    val description: String,
)

/** The oldest settings are described for developers on the server. */
private val TEXTS = mapOf(
    "libraries.watch_filesystem" to SettingText("Notice new files", "Changes in your folders appear without a scan."),
    "watcher.debounce_ms" to SettingText("Wait before a changed file is read", "In milliseconds, so that files are copied completely."),
    "refresh.airing_lead_window" to SettingText("Before a new episode", "How early details are updated, like \"24h\"."),
    "refresh.airing_trail_window" to SettingText("After a new episode", "How long details are still updated."),
    "refresh.unreleased_far_cadence" to SettingText("More than 30 days before the release", "How often details are updated."),
    "refresh.unreleased_near_cadence" to SettingText("In the last 30 days before the release", "How often details are updated."),
    "refresh.unreleased_imminent_cadence" to SettingText("On the day before the release", "How often details are updated."),
    "refresh.released_recent_cadence" to SettingText("In the first 90 days after the release", "How often details are updated."),
    "refresh.released_old_cadence" to SettingText("Later than 90 days after the release", "How often details are updated."),
    "refresh.ended_cadence" to SettingText("Shows that have ended", "How often details are updated."),
    "images.refetch_active_cadence" to SettingText("Shows with new episodes", "How often pictures are updated."),
    "images.refetch_idle_cadence" to SettingText("Everything else", "How often pictures are updated."),
    "workers.discover" to SettingText("Folders read at once", ""),
    "workers.identify" to SettingText("Titles identified at once", ""),
    "workers.analyze" to SettingText("Files analyzed at once", ""),
    "workers.images" to SettingText("Pictures downloaded at once", ""),
    "jobs.retry_backoff" to SettingText("Wait before trying again", "One time for each attempt, separated by commas."),
    "jobs.scan_inflight_cap" to SettingText("Work of one scan at once", "So that a large scan doesn't hold up everything else."),
)

private val SettingView.label: String get() = TEXTS[key]?.title ?: title.ifBlank { key }

private val SettingView.hint: String? get() = (TEXTS[key]?.description ?: description).ifBlank { null }

/** Texts and times are stored as JSON with quotes, which nobody has to enter. */
private val SettingView.text: String get() = value.trim('"')

private fun SettingView.toValue(text: String): String =
    if (type != "enum" && defaultValue.startsWith('"')) "\"${text.trim()}\"" else text.trim()

private val constraintsJson = Json { ignoreUnknownKeys = true }

private fun SettingView.parseConstraints(): JsonObject? =
    constraints?.let { runCatching { constraintsJson.parseToJsonElement(it).jsonObject }.getOrNull() }

private val SettingView.isSecret: Boolean get() = parseConstraints()?.get("secret")?.jsonPrimitive?.content == "true"

private val SettingView.choices: List<String>
    get() {
        val constraints = parseConstraints() ?: return emptyList()
        return (constraints["members"] ?: constraints["values"])?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    }

internal class ServerSettings(
    val loaded: Loaded<List<SettingView>>,
    /** Rows are created again when a value could not be saved, as the browser keeps showing the choice. */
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
    val loaded = rememberLoaded { client.settings.list().filter { it.key !in UNUSED_SETTINGS } }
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
                // The server tells what is wrong with the value.
                val isExplained = (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.BadRequest
                toaster.show("${setting.label} could not be changed", ToastLevel.Error, e.message.takeIf { isExplained })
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
                    options = choices.map { it to if (it == "auto") "Automatic" else it.replaceFirstChar(Char::uppercase) },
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
                    label = "Restore the default of ${setting.label}",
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
        LoadingState(settings.loaded, "The settings could not be loaded.")
        ServerSettingsGroup(settings, "At home", "discovery.")
        ServerSettingsGroup(settings, "Outside the home", "streaming.remote_max_mbps", "streaming.local_networks")
    }
}

/** Every setting, also those that other pages show together with what they are for. */
@Composable
fun AllServerSettingsSection() {
    val settings = rememberServerSettings()
    var query by remember { mutableStateOf("") }
    SettingsSection("All server settings", "They apply to everybody who uses this server.") {
        LoadingState(settings.loaded, "The settings could not be loaded.")
        val all = settings.loaded.value ?: return@SettingsSection
        Input(InputType.Search) {
            classes("form-control", "as-settings-search")
            attr("aria-label", "Search server settings")
            placeholder("Search server settings")
            value(query)
            onInput { query = it.value }
        }
        val search = query.trim()
        val found = all.filter { setting ->
            listOfNotNull(setting.label, setting.hint, setting.key).any { it.contains(search, ignoreCase = true) }
        }
        if (found.isEmpty()) EmptyState("bi-search", "No setting matches \"$search\"")
        val groups = found.groupBy { it.category }
        val names = CATEGORIES.toMap()
        (CATEGORIES.map { it.first } + groups.keys).distinct().forEach { category ->
            val shown = groups[category] ?: return@forEach
            key(category) {
                SettingsGroup(names[category] ?: category.replaceFirstChar(Char::uppercase)) {
                    val (advanced, basic) = shown.partition { it.tier == "advanced" }
                    ServerSettingRows(settings, basic)
                    when {
                        advanced.isEmpty() -> Unit

                        // What was searched for must not be hidden.
                        search.isNotEmpty() -> ServerSettingRows(settings, advanced)

                        else -> Disclosure("Rarely needed") { Div { ServerSettingRows(settings, advanced) } }
                    }
                }
            }
        }
    }
}
