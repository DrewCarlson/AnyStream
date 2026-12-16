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
package anystream.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.KNOWN_LANGUAGES
import anystream.models.SubtitleMode
import anystream.presentation.music.ListensRemoval
import anystream.presentation.music.MusicSettings
import anystream.presentation.settings.PlaybackSettingsScreenModel
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.util.listWidth

private val audioLanguages = listOf(null to "Default of the file") + KNOWN_LANGUAGES.toList()
private val subtitleLanguages = listOf(null to "Same as audio") + KNOWN_LANGUAGES.toList()
private val subtitleModes = listOf(
    SubtitleMode.OFF to "Off",
    SubtitleMode.FORCED to "Only forced",
    SubtitleMode.FOREIGN_AUDIO to "When the audio is in another language",
    SubtitleMode.ALWAYS to "Always",
)

/**
 * [deviceSettings] are stored on this device, so they don't depend on the server like the languages. There are no
 * [musicSettings] on older servers.
 */
@Composable
internal fun PlaybackSettingsScreen(
    model: PlaybackSettingsScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    musicSettings: MusicSettings? = null,
    listensRemoval: ListensRemoval? = null,
    deviceSettings: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(modifier = modifier.fillMaxSize()) {
        ScreenHeader(title = "Playback", onBackClick = onBackClick, modifier = Modifier.listWidth())
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .listWidth(),
        ) {
            if (deviceSettings != null) {
                SettingsHeading("This device")
                deviceSettings()
            }
            if (musicSettings != null) {
                MusicSettingsRows(musicSettings)
                listensRemoval?.let { ListensRemovalRow(it) }
            }
            SettingsHeading("Languages")
            when (model) {
                PlaybackSettingsScreenModel.Loading -> {
                    StatusScreen()
                }

                is PlaybackSettingsScreenModel.LoadingFailed -> {
                    StatusScreen(
                        message = "Couldn't load your languages.",
                        onRetry = model.onRetry,
                    )
                }

                is PlaybackSettingsScreenModel.Loaded -> {
                    LanguageSettings(model)
                }
            }
        }
    }
}

@Composable
private fun LanguageSettings(model: PlaybackSettingsScreenModel.Loaded) {
    val preferences = model.preferences
    val isEnabled = !model.isSaving
    Column {
        Text(
            text = "What you choose in the player is remembered for each movie and show.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        if (model.hasFailedToSave) {
            Text(
                text = "Your languages could not be saved.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        ChoiceRow(
            label = "Audio",
            description = "Used when a file has several languages",
            options = audioLanguages,
            selected = preferences.audioLanguages.firstOrNull(),
            isEnabled = isEnabled,
            onSelect = { model.onPreferencesChanged(preferences.copy(audioLanguages = listOfNotNull(it))) },
        )
        ChoiceRow(
            label = "Subtitles",
            description = "Forced subtitles only translate parts in another language",
            options = subtitleModes,
            selected = preferences.subtitleMode,
            isEnabled = isEnabled,
            onSelect = { model.onPreferencesChanged(preferences.copy(subtitleMode = it)) },
        )
        ChoiceRow(
            label = "Subtitle language",
            description = "Used for subtitles that translate everything",
            options = subtitleLanguages,
            selected = preferences.subtitleLanguages.firstOrNull(),
            isEnabled = isEnabled,
            onSelect = { model.onPreferencesChanged(preferences.copy(subtitleLanguages = listOfNotNull(it))) },
        )
        ToggleRow(
            label = "Prefer SDH",
            description = "Subtitles that also describe sounds, for people who are hard of hearing",
            isChecked = preferences.prefersHearingImpaired,
            isEnabled = isEnabled,
            onCheckedChange = { model.onPreferencesChanged(preferences.copy(prefersHearingImpaired = it)) },
        )
    }
}
