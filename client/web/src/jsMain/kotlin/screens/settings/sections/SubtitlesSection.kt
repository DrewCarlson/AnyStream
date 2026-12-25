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
import anystream.models.KNOWN_LANGUAGES
import anystream.models.SubtitleMode
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsToggleRow

@Composable
fun SubtitlesSection() {
    val languages = rememberLanguageSettings()
    SettingsSection("Subtitles") {
        SettingsGroup("On all your devices", hint = "Choices you make in the player are saved for each title.") {
            LoadingState(languages.loaded, "Couldn't load your settings.")
            LanguageRows(languages) { preferences ->
                SelectRow(
                    label = "Show subtitles",
                    description = null,
                    options = listOf(
                        SubtitleMode.OFF to "Off",
                        SubtitleMode.FORCED to "Foreign dialogue only",
                        SubtitleMode.FOREIGN_AUDIO to "When audio is in another language",
                        SubtitleMode.ALWAYS to "Always",
                    ),
                    selected = preferences.subtitleMode,
                    isEnabled = !languages.isSaving,
                ) { languages.onSave(preferences.copy(subtitleMode = it)) }
                SelectRow(
                    label = "Language",
                    description = null,
                    options = listOf(null to "Same as audio") + KNOWN_LANGUAGES.toList(),
                    selected = preferences.subtitleLanguages.firstOrNull(),
                    isEnabled = !languages.isSaving,
                ) { languages.onSave(preferences.copy(subtitleLanguages = listOfNotNull(it))) }
                SettingsToggleRow(
                    label = "Prefer SDH subtitles",
                    description = "Includes sound descriptions for viewers who are deaf or hard of hearing",
                    checked = preferences.prefersHearingImpaired,
                    isEnabled = !languages.isSaving,
                    onCheckedChange = { languages.onSave(preferences.copy(prefersHearingImpaired = it)) },
                )
            }
        }
        SettingsGroup("On this device", hint = "Image-based subtitles from Blu-rays and DVDs can't be changed.") {
            SubtitleStyleRows()
        }
    }
}
