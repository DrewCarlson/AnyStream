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
package anystream.presentation.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.UserPlaylistsApiClient
import anystream.models.api.Playlist
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class PlaylistsScreenProps(
    val lastLoaded: LastLoaded = LastLoaded(),
)

@SingleIn(AppScope::class)
@Inject
class PlaylistsScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<PlaylistsScreenProps, PlaylistsScreenModel> {
    @Composable
    override fun model(props: PlaylistsScreenProps): PlaylistsScreenModel = producePlaylists(client, client.playlists, props.lastLoaded)
}

private class LoadedPlaylists(
    val playlists: List<Playlist>,
)

@Composable
internal fun producePlaylists(
    client: AnyStreamClient,
    api: UserPlaylistsApiClient,
    lastLoaded: LastLoaded,
): PlaylistsScreenModel {
    val scope = rememberCoroutineScope()
    var loads by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var playlists by remember { mutableStateOf((lastLoaded.content as? LoadedPlaylists)?.playlists) }
    PlaylistChangesEffect(client) { loads += 1 }
    LaunchedEffect(loads) {
        failure = null
        try {
            val loaded = api.list()
            playlists = loaded
            lastLoaded.content = LoadedPlaylists(loaded)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failure = e.playlistFailure("Couldn't load your playlists.")
        }
    }

    val loaded = playlists
    val currentFailure = failure
    return when {
        loaded != null -> PlaylistsScreenModel.Loaded(
            playlists = loaded,
            onCreate = { name ->
                scope.launch {
                    try {
                        playlists = playlists.orEmpty() + api.create(name)
                        loads += 1
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        message = "Couldn't create $name."
                    }
                }
            },
            message = message ?: failure,
            onMessageShown = { if (message != null) message = null else failure = null },
        )

        currentFailure != null -> PlaylistsScreenModel.LoadingFailed(currentFailure, onRetry = { loads += 1 })

        else -> PlaylistsScreenModel.Loading
    }
}
