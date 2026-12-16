/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AUTOMATIC_QUALITY_DESCRIPTION
import anystream.client.SkipMode
import anystream.client.maxQualityOptions
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.KNOWN_LANGUAGES
import anystream.models.LoudnessMode
import anystream.models.SubtitleMode
import anystream.models.TrackPreferences
import anystream.presentation.music.CROSSFADE_OPTIONS
import anystream.presentation.music.crossfadeLabel
import anystream.presentation.music.rememberMusicSettings
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsToggleRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

/** The quality for this device, and the languages that are used until a user chooses other tracks for a movie or show. */
@Composable
fun PlaybackSection() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<TrackPreferences?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    var failures by remember { mutableStateOf(0) }
    val hasFailed by produceState(false) {
        try {
            saved = client.user.getTrackPreferences()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            value = true
        }
    }
    val save = { preferences: TrackPreferences ->
        isSaving = true
        scope.launch {
            try {
                saved = client.user.updateTrackPreferences(preferences)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                failures += 1
                toaster.show("Your languages could not be saved", ToastLevel.Error)
            } finally {
                isSaving = false
            }
        }
        Unit
    }
    SettingsSection(
        title = "Playback",
        subtitle = "The player remembers the languages you choose for each movie and show, and the quality for this device.",
    ) {
        MaxQualityRow()
        AutomaticQualityRow()
        SkipModeRow()
        StillWatchingRow()
        ThemeMusicRow()
        SubtitleStyleRows()
        MusicRows()
        val preferences = saved
        if (preferences == null) {
            Div({ classes("mt-3") }) { Text(if (hasFailed) "Your settings could not be loaded." else "Loading…") }
            return@SettingsSection
        }
        // The browser keeps showing the choice that could not be saved.
        key(failures) {
            SelectRow(
                label = "Audio",
                description = "Used when a file has several languages",
                options = listOf(null to "Default of the file") + KNOWN_LANGUAGES.toList(),
                selected = preferences.audioLanguages.firstOrNull(),
                isEnabled = !isSaving,
            ) { save(preferences.copy(audioLanguages = listOfNotNull(it))) }
            SelectRow(
                label = "Subtitles",
                description = "Forced subtitles only translate parts in another language",
                options = listOf(
                    SubtitleMode.OFF to "Off",
                    SubtitleMode.FORCED to "Only forced",
                    SubtitleMode.FOREIGN_AUDIO to "When the audio is in another language",
                    SubtitleMode.ALWAYS to "Always",
                ),
                selected = preferences.subtitleMode,
                isEnabled = !isSaving,
            ) { save(preferences.copy(subtitleMode = it)) }
            SelectRow(
                label = "Subtitle language",
                description = "Used for subtitles that translate everything",
                options = listOf(null to "Same as audio") + KNOWN_LANGUAGES.toList(),
                selected = preferences.subtitleLanguages.firstOrNull(),
                isEnabled = !isSaving,
            ) { save(preferences.copy(subtitleLanguages = listOfNotNull(it))) }
        }
        SettingsToggleRow(
            label = "Prefer SDH",
            description = "Subtitles that also describe sounds, for people who are hard of hearing",
            checked = preferences.prefersHearingImpaired,
            isEnabled = !isSaving,
            onCheckedChange = { save(preferences.copy(prefersHearingImpaired = it)) },
        )
    }
}

@Composable
private fun MaxQualityRow() {
    val preferences = LocalAnyStreamClient.current.playbackPreferences
    var maxQuality by remember { mutableStateOf(preferences.maxQuality) }
    SelectRow(
        label = "Maximum quality on this device",
        description = "Uses less data on slow or metered connections",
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
        label = "Automatic quality on this device",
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
        label = "Intros, recaps and credits on this device",
        description = "What happens when the server knows where they are",
        options = remember { SkipMode.entries.map { it to it.label } },
        selected = skipMode,
        isEnabled = true,
    ) {
        preferences.skipMode = it
        skipMode = it
    }
}

/** They apply to every device, like the languages. */
@Composable
private fun MusicRows() {
    val settings = rememberMusicSettings(LocalAnyStreamClient.current.music) ?: return
    val preferences = settings.preferences
    val toaster = LocalToaster.current
    LaunchedEffect(settings.hasFailedToSave) {
        if (settings.hasFailedToSave) toaster.show("Your music settings could not be saved", ToastLevel.Error)
    }
    // The browser keeps showing the choice that could not be saved.
    key(settings.hasFailedToSave) {
        SelectRow(
            label = "Same loudness for music",
            description = "Louder tracks are played quieter, on all your devices",
            options = remember { LoudnessMode.entries.map { it to it.label } },
            selected = preferences.loudness,
            isEnabled = !settings.isSaving,
        ) { settings.onPreferencesChanged(preferences.copy(loudness = it)) }
        SelectRow(
            label = "Crossfade between tracks",
            description = "Tracks of an album always follow each other without a gap",
            options = remember { CROSSFADE_OPTIONS.map { it to it.crossfadeLabel } },
            selected = preferences.crossfade,
            isEnabled = !settings.isSaving,
        ) { settings.onPreferencesChanged(preferences.copy(crossfade = it)) }
    }
    ListensRemovalRow()
}

@Composable
private fun ThemeMusicRow() {
    val preferences = LocalAnyStreamClient.current.playbackPreferences
    var isOn by remember { mutableStateOf(preferences.playsThemeMusic) }
    SettingsToggleRow(
        label = "Theme music on this device",
        description = "Quietly plays the music of a movie or show on its page",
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
    description: String,
    options: List<Pair<T, String>>,
    selected: T,
    isEnabled: Boolean,
    onSelect: (T) -> Unit,
) {
    Label(attrs = {
        classes("as-toggle-row", "d-flex", "align-items-center", "border-bottom")
        style { gap(16.px) }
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
        Select({
            classes("form-select", "w-auto")
            if (!isEnabled) disabled()
            onChange { event -> event.value?.toIntOrNull()?.let { onSelect(options[it].first) } }
        }) {
            options.forEachIndexed { index, (value, name) ->
                Option(index.toString(), { if (value == selected) selected() }) { Text(name) }
            }
        }
    }
}
