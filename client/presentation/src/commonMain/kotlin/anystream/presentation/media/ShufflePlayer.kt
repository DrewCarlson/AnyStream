/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import anystream.client.api.PlaylistsApiClient
import anystream.client.api.ShuffledShow
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import io.ktor.client.call.NoTransformationFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Plays the episodes of a show by chance. */
class ShufflePlayer internal constructor(
    private val playlists: PlaylistsApiClient,
    private val scope: CoroutineScope,
    private val onPlay: (MediaLinkId, UserListId?) -> Unit,
    private val onMessage: (String) -> Unit,
) {
    private var job: Job? = null

    /** Continues with the episode that follows in the show. */
    fun playOne(showId: MetadataId) = play(showId, isShuffled = false)

    /** Continues with another random episode, until all were played. */
    fun playAll(showId: MetadataId) = play(showId, isShuffled = true)

    private fun play(
        showId: MetadataId,
        isShuffled: Boolean,
    ) {
        if (job?.isActive == true) return
        val show = ShuffledShow(showId)
        job = scope.launch {
            try {
                val file = playlists.getEpisodes(show).firstNotNullOfOrNull { it.mediaLinkId }
                if (file == null) onMessage("There are no episodes to play") else onPlay(file, show.listId.takeIf { isShuffled })
            } catch (e: CancellationException) {
                throw e
            } catch (_: NoTransformationFoundException) {
                // Older servers answer unknown paths with the web client.
                onMessage("Update your server to shuffle episodes")
            } catch (_: Throwable) {
                onMessage("Couldn't pick an episode. Check your connection and try again")
            }
        }
    }
}

@Composable
fun rememberShufflePlayer(
    playlists: PlaylistsApiClient,
    onPlay: (MediaLinkId, UserListId?) -> Unit,
    onMessage: (String) -> Unit,
): ShufflePlayer {
    val scope = rememberCoroutineScope()
    val currentOnPlay by rememberUpdatedState(onPlay)
    val currentOnMessage by rememberUpdatedState(onMessage)
    return remember(playlists, scope) {
        ShufflePlayer(playlists, scope, { file, listId -> currentOnPlay(file, listId) }, { currentOnMessage(it) })
    }
}
