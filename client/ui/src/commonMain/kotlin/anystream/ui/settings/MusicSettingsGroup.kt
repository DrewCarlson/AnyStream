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
import anystream.models.LoudnessMode
import anystream.presentation.music.CROSSFADE_OPTIONS
import anystream.presentation.music.ListensRemoval
import anystream.presentation.music.MusicSettings
import anystream.presentation.music.crossfadeLabel

private val loudnessModes = LoudnessMode.entries.map { it to it.label }
private val crossfades = CROSSFADE_OPTIONS.map { it to it.crossfadeLabel }

@Composable
internal fun MusicSettingsGroup(
    settings: MusicSettings,
    listensRemoval: ListensRemoval? = null,
) {
    val preferences = settings.preferences
    SettingsGroup("Music", description = "On all your devices") {
        if (settings.hasFailedToSave) SettingsMessage("Couldn't save your music settings. Try again.", isError = true)
        ChoiceRow(
            label = "Normalize volume",
            description = null,
            options = loudnessModes,
            selected = preferences.loudness,
            isEnabled = !settings.isSaving,
            onSelect = { settings.onPreferencesChanged(preferences.copy(loudness = it)) },
        )
        ChoiceRow(
            label = "Crossfade",
            description = "Albums always play without gaps",
            options = crossfades,
            selected = preferences.crossfade,
            isEnabled = !settings.isSaving,
            onSelect = { settings.onPreferencesChanged(preferences.copy(crossfade = it)) },
        )
        listensRemoval?.let { ListensRemovalRow(it) }
    }
}
