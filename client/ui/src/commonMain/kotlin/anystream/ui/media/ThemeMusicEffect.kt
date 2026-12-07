/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import anystream.client.AnyStreamClient
import anystream.models.MetadataId
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.MediaScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/** Of the volume of the device. */
internal const val THEME_VOLUME = 0.25f

/** Nothing is loaded for pages that the user only passes, and a closing player has time to release the sound. */
private val START_DELAY = 1.seconds

/** Plays the music of a movie or show, once and only while nothing else can be heard. */
internal interface ThemeMusicPlayer {
    /** Whether the user asked the system to save data in this network. */
    suspend fun isDataSaved(): Boolean

    /** Returns at the end, and stops when it is cancelled. */
    suspend fun play(music: ByteArray)
}

@Composable
internal expect fun rememberThemeMusicPlayer(): ThemeMusicPlayer

/**
 * Plays the music of the movie or show whose page is open, also while the user goes on to its seasons and episodes.
 *
 * @param hasMusic whether the user has chosen something to listen to, which can be paused.
 */
@Composable
internal fun ThemeMusicEffect(
    client: AnyStreamClient,
    screen: ScreenModel,
    hasMusic: Boolean,
    player: ThemeMusicPlayer = rememberThemeMusicPlayer(),
) {
    var lastTitleId by remember { mutableStateOf<MetadataId?>(null) }
    val titleId = when (screen) {
        is MediaScreenModel.Loaded -> screen.response.titleId
        is MediaScreenModel.Loading -> lastTitleId
        else -> null
    }
    SideEffect { lastTitleId = titleId }
    if (titleId == null || hasMusic || !client.playbackPreferences.playsThemeMusic) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(client, player, lifecycle, titleId) {
        val music = launch {
            delay(START_DELAY)
            if (player.isDataSaved()) return@launch
            val theme = client.themes.getTheme(titleId) ?: return@launch
            try {
                player.play(theme.data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Not every device plays every format.
                println("[theme] the music can't be played: $e")
            }
        }
        // It doesn't start again when the user comes back.
        lifecycle.currentStateFlow.first { !it.isAtLeast(Lifecycle.State.STARTED) }
        music.cancel()
    }
}

private val MediaLookupResponse.titleId: MetadataId
    get() = when (this) {
        is MovieResponse -> movie.id
        is TvShowResponse -> tvShow.id
        is SeasonResponse -> show.id
        is EpisodeResponse -> show.id
    }
