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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import anystream.client.AnyStreamClient
import anystream.models.api.PluginBody
import anystream.models.api.PluginFeature
import anystream.models.api.PluginInfo
import anystream.models.api.PluginSettingInfo
import anystream.models.api.PluginSettingType
import anystream.models.api.PluginsResponse
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingValue
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

private const val GONE = "This plugin no longer exists."

/** Not the key of a setting, which have no slash. */
private const val ON = "/on"
private const val RELOAD = "reload"
private const val UNKNOWN_TYPE = "Update the app to change this"

private class LoadedPlugins(
    val response: PluginsResponse,
)

/** What extends the server, and what each of these can be set to. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.PLUGIN)
@SingleIn(AppScope::class)
@Inject
class PluginsPresenter(
    private val client: AnyStreamClient,
    private val forms: SettingFormPresenter,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) { LoadedPlugins(client.admin.getPlugins()) }
        val loaded = state.content?.response
        val plugin = loaded?.plugins?.find { it.id != null && it.id == props.openId }
        state.CloseWhenMissing(props, isKnown = plugin != null, GONE)
        return state.toModel(
            props = props,
            items = loaded?.plugins?.map { state.item(it) },
            emptyTitle = "No plugins",
            emptyText = "Put a plugin into the folder below, then look for new ones.",
            add = null,
            actions = listOf(state.lookForNew()),
            banner = (loaded?.problem ?: state.findProblem(RELOAD))?.let { ThingBanner(it) },
            open = plugin?.let {
                val form = produceForm(props, state, it)
                state.page(props, it, form)
            },
        )
    }

    private fun ThingsState<LoadedPlugins>.lookForNew() =
        ThingAction(RELOAD, "Look for new plugins", icon = "arrow-repeat", help = content?.response?.folder, isBusy = isBusy(RELOAD)) {
            run(RELOAD) {
                val before = content
                    ?.response
                    ?.plugins
                    ?.map { it.key }
                    ?.toSet()
                val found = client.admin.reloadPlugins()
                update { LoadedPlugins(found) }
                if (before != null && found.plugins.all { it.key in before }) tell("No new plugins")
            }
        }

    private fun ThingsState<LoadedPlugins>.item(plugin: PluginInfo) =
        ThingItem(
            id = plugin.key,
            title = plugin.name,
            text = plugin.warning ?: if (plugin.isEnabled) plugin.origin else "Off",
            state = when {
                plugin.warning != null -> ThingState.WARNING
                plugin.isEnabled -> ThingState.NORMAL
                else -> ThingState.OFF
            },
            icon = "puzzle",
            actions = listOfNotNull(turn(plugin)),
            canOpen = plugin.id != null,
            words = listOfNotNull(plugin.author, plugin.fileName),
        )

    private fun ThingsState<LoadedPlugins>.page(
        props: ThingsProps,
        plugin: PluginInfo,
        form: SettingFormModel?,
    ): ThingPage {
        val hint = plugin.missingText
        val settings = plugin.settings.map { setting ->
            when (setting.type) {
                PluginSettingType.SWITCH -> {
                    switchRow(setting.key, setting.title, setting.description.ifEmpty { null }, setting.value == "true") {
                        save(plugin, mapOf(setting.key to it.toString()))
                    }
                }

                null -> {
                    topicRow(setting.key, setting.title, setting.value, lockedBy = UNKNOWN_TYPE)
                }

                PluginSettingType.SECRET -> {
                    topicRow(setting.key, setting.title, if (setting.hasValue) "Saved" else "Not set")
                }

                else -> {
                    topicRow(setting.key, setting.title, setting.value.ifEmpty { "Not set" }, setting.description.ifEmpty { null })
                }
            }
        }
        val on = ThingRow.Switch(
            id = ON,
            title = "On",
            help = hint,
            isOn = plugin.isEnabled,
            // What is on can always be turned off.
            isEnabled = plugin.isEnabled || (plugin.isUsable && hint == null),
            isSaving = isBusy(ON),
            error = findProblem(ON),
            onChange = { turn(plugin, it) },
        )
        val groups = listOfNotNull(
            ThingGroup(null, plugin.description.ifEmpty { null }, listOf(on)),
            if (settings.isEmpty()) null else ThingGroup("Settings", null, settings),
        )
        return ThingPage(
            id = plugin.id.orEmpty(),
            title = plugin.name,
            text = listOfNotNull(
                plugin.origin,
                plugin.description.trimEnd('.').takeIf { props.isOneForm && it.isNotEmpty() },
                plugin.additions,
            ).joinToString(". "),
            icon = "puzzle",
            warning = plugin.warning,
            groups = if (props.isOneForm) emptyList() else groups,
            form = form,
            question = question,
            actions = listOfNotNull(turn(plugin)),
        )
    }

    /** For menus and the web. Null when it can't be used at all. */
    private fun ThingsState<LoadedPlugins>.turn(plugin: PluginInfo): ThingAction? {
        if (plugin.id == null || !(plugin.isEnabled || plugin.isUsable)) return null
        val hint = plugin.missingText
        return ThingAction(
            id = "turn",
            title = if (plugin.isEnabled) "Turn off" else "Turn on",
            icon = "power",
            help = hint,
            isBusy = isBusy(ON),
            isEnabled = plugin.isEnabled || hint == null,
        ) { turn(plugin, !plugin.isEnabled) }
    }

    private fun ThingsState<LoadedPlugins>.turn(
        plugin: PluginInfo,
        isOn: Boolean,
    ) {
        if (!isOn) return runExplained(ON) { save(plugin, isEnabled = false) }
        if (!plugin.isUsable || plugin.missingText != null) return
        ask(
            "Turn on ${plugin.name}?",
            "Plugins have full access to your server. They can read, change and delete your files, see all users and send data to the " +
                "internet. Only use plugins from people you trust.",
            "Turn on",
        ) { explained { save(plugin, isEnabled = true) } }
    }

    private suspend fun ThingsState<LoadedPlugins>.save(
        plugin: PluginInfo,
        settings: Map<String, String> = emptyMap(),
        isEnabled: Boolean = plugin.isEnabled,
    ) {
        val id = checkNotNull(plugin.id)
        val saved = client.admin.updatePlugin(id, PluginBody(isEnabled, settings))
        // It can need the answer for the next change.
        update { loaded ->
            val plugins = loaded.response.plugins.map { if (it.id == id) saved else it }
            LoadedPlugins(PluginsResponse(loaded.response.folder, plugins, loaded.response.problem))
        }
        if (isEnabled && !plugin.isEnabled) saved.problem?.let { tell(it, isError = true) }
    }

    @Composable
    private fun produceForm(
        props: ThingsProps,
        state: ThingsState<LoadedPlugins>,
        plugin: PluginInfo,
    ): SettingFormModel? {
        val topic = if (props.isOneForm) ON else state.topic
        val settings = plugin.settings.filter { props.isOneForm || it.key == topic }
        if (topic == null || settings.isEmpty()) return null
        val title = if (props.isOneForm) plugin.name else settings.single().title
        val values = settings.associate { it.key to it.present }
        return forms.thingForm(props, state, topic, title, settings.map { it.toField() }, values) { changes ->
            state.saveForm(GONE, changes.changedField) {
                // Without a value it gets its default.
                state.save(plugin, changes.associate { change: SettingChange -> change.id to change.value.orEmpty() })
                null
            }
        }
    }
}

/** Files that aren't plugins don't have an id. */
private val PluginInfo.key: String get() = id ?: fileName ?: name

private val PluginSettingInfo.present: SettingValue
    get() = if (type == PluginSettingType.SECRET) secretValue(hasValue) else valueOf(value)

private fun PluginSettingInfo.toField(): FormField {
    val help = description.ifEmpty { null }
    val field = when (type) {
        PluginSettingType.TEXT -> SettingField(key, SettingFieldType.TEXT, title, help)
        PluginSettingType.SECRET -> SettingField(key, SettingFieldType.SECRET, title, help)
        PluginSettingType.NUMBER -> SettingField(key, SettingFieldType.NUMBER, title, help, isWhole = true)
        PluginSettingType.SWITCH -> SettingField(key, SettingFieldType.SWITCH, title, help)
        PluginSettingType.CHOICE -> SettingField(key, SettingFieldType.CHOICE, title, help, options = choices.map { SettingOption(it, it) })
        null -> SettingField(key, null, title, UNKNOWN_TYPE)
    }
    return FormField(field)
}

/** Like "Version 1.2 by Kim". */
private val PluginInfo.origin: String
    get() = listOfNotNull(version?.let { "Version $it" }, author?.let { "by $it" })
        .joinToString(" ")
        .replaceFirstChar(Char::uppercase)
        .ifEmpty { fileName.orEmpty() }

/** Like "Adds subtitles", null while nobody knows. */
private val PluginInfo.additions: String?
    get() = features.ifEmpty { null }?.joinToString(prefix = "Adds ") { feature ->
        when (feature) {
            PluginFeature.METADATA -> "metadata"
            PluginFeature.SUBTITLES -> "subtitles"
            PluginFeature.NOTIFICATIONS -> "notifications"
            PluginFeature.TASKS -> "scheduled tasks"
        }
    }

private val PluginInfo.warning: String?
    get() = problem ?: lastFailure?.let { "Something went wrong ${it.time.toDayAndTime()}. ${it.message}" }

/** What has to be entered first, null when it can be turned on. */
private val PluginInfo.missingText: String?
    get() {
        if (isEnabled) return null
        val title = settings.firstOrNull { it.isRequired && !it.hasValue }?.title ?: return null
        // "API key" stays as it is.
        val isWord = title.drop(1).none(Char::isUpperCase)
        return "Enter the ${if (isWord) title.replaceFirstChar(Char::lowercase) else title} before you turn it on."
    }
