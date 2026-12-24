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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AUTOMATIC_QUALITY_DESCRIPTION
import anystream.client.SkipMode
import anystream.client.maxQualityOptions
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.KNOWN_LANGUAGES
import anystream.models.LoudnessMode
import anystream.presentation.music.CROSSFADE_OPTIONS
import anystream.presentation.music.crossfadeLabel
import anystream.presentation.music.rememberMusicSettings
import anystream.screens.settings.SettingRow
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsToggleRow
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.*

@Composable
fun PlaybackSection() {
    val languages = rememberLanguageSettings()
    SettingsSection("Playback") {
        SettingsGroup("On this device") {
            MaxQualityRow()
            AutomaticQualityRow()
            SkipModeRow()
            StillWatchingRow()
            ThemeMusicRow()
            GoogleCastRow()
        }
        SettingsGroup("Language", hint = "On all your devices. What you choose for a movie or show while you watch is remembered for it.") {
            LoadingState(languages.loaded, "Your language couldn't be loaded.")
            LanguageRows(languages) { preferences ->
                SelectRow(
                    label = "Audio",
                    description = null,
                    options = listOf(null to "Default of the file") + KNOWN_LANGUAGES.toList(),
                    selected = preferences.audioLanguages.firstOrNull(),
                    isEnabled = !languages.isSaving,
                ) { languages.onSave(preferences.copy(audioLanguages = listOfNotNull(it))) }
            }
        }
        CinemaGroup()
        MusicGroup()
    }
}

@Composable
private fun MaxQualityRow() {
    val preferences = LocalAnyStreamClient.current.playbackPreferences
    var maxQuality by remember { mutableStateOf(preferences.maxQuality) }
    SelectRow(
        label = "Maximum quality",
        description = "A lower one uses less data",
        options = remember { maxQualityOptions(maxQuality) },
        selected = maxQuality,
        isEnabled = true,
    ) {
        preferences.maxQuality = it
        maxQuality = it
    }
}

@Composable
private fun AutomaticQualityRow() {
    val preferences = LocalAnyStreamClient.current.playbackPreferences
    var isAutomatic by remember { mutableStateOf(preferences.isQualityAutomatic) }
    SettingsToggleRow(
        label = "Automatic quality",
        description = AUTOMATIC_QUALITY_DESCRIPTION,
        checked = isAutomatic,
        isEnabled = true,
        onCheckedChange = {
            preferences.isQualityAutomatic = it
            isAutomatic = it
        },
    )
}

@Composable
private fun SkipModeRow() {
    val preferences = LocalAnyStreamClient.current.playbackPreferences
    var skipMode by remember { mutableStateOf(preferences.skipMode) }
    SelectRow(
        label = "Intros, recaps and credits",
        description = null,
        options = remember { SkipMode.entries.map { it to it.label } },
        selected = skipMode,
        isEnabled = true,
    ) {
        preferences.skipMode = it
        skipMode = it
    }
}

@Composable
private fun MusicGroup() {
    val settings = rememberMusicSettings(LocalAnyStreamClient.current.music) ?: return
    val preferences = settings.preferences
    val toaster = LocalToaster.current
    LaunchedEffect(settings.hasFailedToSave) {
        if (settings.hasFailedToSave) toaster.show("Your music settings couldn't be saved", ToastLevel.Error)
    }
    SettingsGroup("Music", hint = "On all your devices.") {
        // The browser keeps showing the choice that couldn't be saved.
        key(settings.hasFailedToSave) {
            SelectRow(
                label = "Same loudness",
                description = "Plays louder tracks quieter",
                options = remember { LoudnessMode.entries.map { it to it.label } },
                selected = preferences.loudness,
                isEnabled = !settings.isSaving,
            ) { settings.onPreferencesChanged(preferences.copy(loudness = it)) }
            SelectRow(
                label = "Crossfade",
                description = "Tracks of the same album never overlap",
                options = remember { CROSSFADE_OPTIONS.map { it to it.crossfadeLabel } },
                selected = preferences.crossfade,
                isEnabled = !settings.isSaving,
            ) { settings.onPreferencesChanged(preferences.copy(crossfade = it)) }
        }
    }
    ListensRemovalRow()
}

@Composable
private fun ThemeMusicRow() {
    val preferences = LocalAnyStreamClient.current.playbackPreferences
    var isOn by remember { mutableStateOf(preferences.playsThemeMusic) }
    SettingsToggleRow(
        label = "Theme music",
        description = "Plays quietly on the page of a movie or show",
        checked = isOn,
        onCheckedChange = {
            preferences.playsThemeMusic = it
            isOn = it
        },
    )
}

@Composable
internal fun <T> SelectRow(
    label: String,
    description: String?,
    options: List<Pair<T, String>>,
    selected: T,
    isEnabled: Boolean,
    onSelect: (T) -> Unit,
) {
    SettingRow(label, description) {
        Select({
            classes("form-select", "w-auto")
            if (!isEnabled) disabled()
            onChange { event -> event.value?.toIntOrNull()?.let { onSelect(options[it].first) } }
        }) {
            options.forEachIndexed { index, (value, name) ->
                Option(index.toString(), { if (value == selected) selected() }) { Text(name) }
            }
            // The browser ignores the selected attribute once the user has chosen, also when that couldn't be saved.
            val selectedIndex = options.indexOfFirst { it.first == selected }
            DisposableEffect(selectedIndex, options, isEnabled) {
                if (isEnabled) scopeElement.selectedIndex = selectedIndex
                onDispose { }
            }
        }
    }
}
