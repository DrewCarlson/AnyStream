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

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import anystream.client.SubtitlePreferences
import anystream.models.KNOWN_LANGUAGES
import anystream.models.SubtitleMode
import anystream.presentation.settings.SubtitleSettingsScreenModel

private val languages = listOf(null to "Same as audio") + KNOWN_LANGUAGES.toList()
private val modes = listOf(
    SubtitleMode.OFF to "Off",
    SubtitleMode.FORCED to "Foreign dialogue only",
    SubtitleMode.FOREIGN_AUDIO to "When audio is in another language",
    SubtitleMode.ALWAYS to "Always",
)

/** @param preferences how they look on this device. */
@Composable
internal fun SubtitleSettingsScreen(
    model: SubtitleSettingsScreenModel,
    preferences: SubtitlePreferences,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScreen("Subtitles", onBackClick, modifier) {
        SettingsGroup("Language", description = "On all your devices. Choices you make in the player are saved for each title.") {
            TrackRows(model.tracks, count = 3, isFirst = true) { loaded ->
                val tracks = loaded.preferences
                val isEnabled = !loaded.isSaving
                ChoiceRow(
                    label = "Show subtitles",
                    description = null,
                    options = modes,
                    selected = tracks.subtitleMode,
                    isEnabled = isEnabled,
                    onSelect = { loaded.onPreferencesChanged(tracks.copy(subtitleMode = it)) },
                    isFirst = true,
                )
                ChoiceRow(
                    label = "Subtitle language",
                    description = null,
                    options = languages,
                    selected = tracks.subtitleLanguages.firstOrNull(),
                    isEnabled = isEnabled,
                    onSelect = { loaded.onPreferencesChanged(tracks.copy(subtitleLanguages = listOfNotNull(it))) },
                )
                ToggleRow(
                    label = "Prefer SDH subtitles",
                    description = "Includes sound descriptions for viewers who are deaf or hard of hearing",
                    isChecked = tracks.prefersHearingImpaired,
                    isEnabled = isEnabled,
                    onCheckedChange = { loaded.onPreferencesChanged(tracks.copy(prefersHearingImpaired = it)) },
                )
            }
        }
        SubtitleStyleSettings(preferences)
    }
}
