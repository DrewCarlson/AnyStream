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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.LoudnessMode
import anystream.presentation.music.CROSSFADE_OPTIONS
import anystream.presentation.music.MusicSettings
import anystream.presentation.music.crossfadeLabel

private val loudnessModes = LoudnessMode.entries.map { it to it.label }
private val crossfades = CROSSFADE_OPTIONS.map { it to it.crossfadeLabel }

/** They apply to every device of the user. */
@Composable
internal fun MusicSettingsRows(settings: MusicSettings) {
    val preferences = settings.preferences
    Column {
        SettingsHeading("Music")
        if (settings.hasFailedToSave) {
            Text(
                text = "Your music settings could not be saved.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        ChoiceRow(
            label = "Same loudness",
            description = "Louder tracks are played quieter",
            options = loudnessModes,
            selected = preferences.loudness,
            isEnabled = !settings.isSaving,
            onSelect = { settings.onPreferencesChanged(preferences.copy(loudness = it)) },
        )
        ChoiceRow(
            label = "Crossfade between tracks",
            description = "Tracks of an album always follow each other without a gap",
            options = crossfades,
            selected = preferences.crossfade,
            isEnabled = !settings.isSaving,
            onSelect = { settings.onPreferencesChanged(preferences.copy(crossfade = it)) },
        )
    }
}
