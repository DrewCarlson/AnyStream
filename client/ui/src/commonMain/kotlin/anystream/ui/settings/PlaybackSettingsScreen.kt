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
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import anystream.models.KNOWN_LANGUAGES
import anystream.presentation.music.ListensRemoval
import anystream.presentation.music.MusicSettings
import anystream.presentation.player.CinemaSettings
import anystream.presentation.settings.PlaybackSettingsScreenModel
import anystream.ui.components.ScreenHeader
import anystream.ui.theme.Space
import anystream.ui.util.bottomInset
import anystream.ui.util.listWidth
import anystream.ui.util.scrollsVertically

private val audioLanguages = listOf(null to "File default") + KNOWN_LANGUAGES.toList()

/**
 * [deviceSettings] are stored on this device, so they don't depend on the server like the language. The others are the same on all
 * devices of the user. There are no [musicSettings] and [cinemaSettings] on older servers.
 */
@Composable
internal fun PlaybackSettingsScreen(
    model: PlaybackSettingsScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    musicSettings: MusicSettings? = null,
    listensRemoval: ListensRemoval? = null,
    deviceSettings: (@Composable ColumnScope.() -> Unit)? = null,
    cinemaSettings: CinemaSettings? = null,
) {
    SettingsScreen("Playback", onBackClick, modifier) {
        if (deviceSettings != null) SettingsGroup("On this device", content = deviceSettings)
        SettingsGroup("Audio", description = "Choices in the player are saved for each title.") {
            TrackRows(model, count = 1) { loaded ->
                ChoiceRow(
                    label = "Language",
                    description = null,
                    options = audioLanguages,
                    selected = loaded.preferences.audioLanguages.firstOrNull(),
                    isEnabled = !loaded.isSaving,
                    onSelect = { loaded.onPreferencesChanged(loaded.preferences.copy(audioLanguages = listOfNotNull(it))) },
                )
            }
        }
        cinemaSettings?.let { CinemaSettingsGroup(it) }
        musicSettings?.let { MusicSettingsGroup(it, listensRemoval) }
    }
}

/**
 * A page with groups of settings.
 *
 * @param actions next to the title, see [ScreenHeader].
 */
@Composable
internal fun SettingsScreen(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxSize()) {
        ScreenHeader(title = title, onBackClick = onBackClick, modifier = Modifier.listWidth(), actions = actions)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .scrollsVertically()
                .listWidth()
                .bottomInset()
                .padding(bottom = Space.l),
            content = content,
        )
    }
}

/**
 * [rows] about the languages, once they are loaded from the server.
 *
 * @param count how many rows there will be.
 * @param isFirst whether the focus starts here on its screen.
 */
@Composable
internal fun TrackRows(
    model: PlaybackSettingsScreenModel,
    count: Int,
    isFirst: Boolean = false,
    rows: @Composable (PlaybackSettingsScreenModel.Loaded) -> Unit,
) {
    when (model) {
        PlaybackSettingsScreenModel.Loading -> {
            LoadingRows(count)
        }

        is PlaybackSettingsScreenModel.LoadingFailed -> {
            RetryMessage("Couldn't load your languages.", model.onRetry, isFirst = isFirst)
        }

        is PlaybackSettingsScreenModel.Loaded -> {
            if (model.hasFailedToSave) SettingsMessage("Couldn't save your choice. Try again.", isError = true)
            rows(model)
        }
    }
}
