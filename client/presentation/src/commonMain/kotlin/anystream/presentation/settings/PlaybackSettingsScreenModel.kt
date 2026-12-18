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
package anystream.presentation.settings

import anystream.models.TrackPreferences
import anystream.presentation.core.ScreenModel

sealed interface PlaybackSettingsScreenModel : ScreenModel {
    data object Loading : PlaybackSettingsScreenModel

    data class Loaded(
        /** What the server has stored, so a choice that can't be saved is never shown. */
        val preferences: TrackPreferences,
        val isSaving: Boolean,
        val hasFailedToSave: Boolean,
        val onPreferencesChanged: (TrackPreferences) -> Unit,
    ) : PlaybackSettingsScreenModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : PlaybackSettingsScreenModel
}

/** Subtitles are saved together with the language of the audio. */
data class SubtitleSettingsScreenModel(
    val tracks: PlaybackSettingsScreenModel,
) : ScreenModel
