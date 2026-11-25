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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.Playlist
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.PlaylistEdit
import anystream.presentation.media.WatchedChanges
import anystream.presentation.media.applyTo
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

data class PlaylistScreenProps(
    val playlistId: UserListId,
    val changes: WatchedChanges,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onDeleted: () -> Unit = {},
)

@SingleIn(AppScope::class)
@Inject
class PlaylistScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<PlaylistScreenProps, PlaylistScreenModel> {
    private sealed interface State {
        data class Loaded(
            val response: PlaylistResponse,
            val revision: Int,
        ) : State

        data object NotFound : State

        data class Failed(
            val message: String,
        ) : State
    }

    @Composable
    override fun model(props: PlaylistScreenProps): PlaylistScreenModel = key(props.playlistId) { producePlaylist(props) }

    @Composable
    private fun producePlaylist(props: PlaylistScreenProps): PlaylistScreenModel {
        val id = props.playlistId
        val changes = props.changes
        val scope = rememberCoroutineScope()
        val edits = remember { PlaylistEdits(scope) }
        var loads by remember { mutableIntStateOf(0) }
        var state by remember { mutableStateOf<State?>(props.lastLoaded.content as? State.Loaded) }
        LaunchedEffect(loads, edits.settled, changes.settledRevision) {
            if (state !is State.Loaded) state = null
            val revision = changes.revision
            val loaded = load(id, revision)
            // It is loaded again once they are saved.
            if (edits.isPending) return@LaunchedEffect
            // What is shown stays when only the connection is missing.
            if (loaded is State.Failed && state is State.Loaded) return@LaunchedEffect
            state = loaded
            edits.edited = null
            props.lastLoaded.content = loaded
        }

        return when (val current = state) {
            null -> {
                PlaylistScreenModel.Loading
            }

            State.NotFound -> {
                PlaylistScreenModel.NotFound
            }

            is State.Failed -> {
                PlaylistScreenModel.LoadingFailed(current.message, onRetry = { loads += 1 })
            }

            is State.Loaded -> {
                val response = edits.edited ?: current.response
                val pending = changes.since(current.revision)
                val cards = remember(response, pending) {
                    val factory = CardFactory(pending.applyTo(response.userStates))
                    response.items.mapIndexed { index, item -> factory.playlistItem(item, index, response.items.size) }
                }
                PlaylistScreenModel.Loaded(
                    id = id,
                    name = response.playlist.name,
                    cards = cards,
                    play = remember(cards) { cards.findPlay() },
                    onChange = changes::submit,
                    onEdit = { action -> edits.apply(action, edits.edited ?: current.response) },
                    onRename = { name ->
                        edits.submit((edits.edited ?: current.response).with(name = name)) { client.playlists.rename(id, name) }
                    },
                    onDelete = {
                        scope.launch {
                            try {
                                client.playlists.delete(id)
                                props.onDeleted()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                edits.message = "Couldn't delete the playlist."
                            }
                        }
                    },
                    onRefresh = { loads += 1 },
                    message = edits.message ?: changes.message,
                    onMessageShown = { if (edits.message != null) edits.message = null else changes.message = null },
                )
            }
        }
    }

    private suspend fun load(
        id: UserListId,
        revision: Int,
    ): State =
        try {
            State.Loaded(client.playlists.get(id), revision)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if ((e as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound) {
                State.NotFound
            } else {
                State.Failed(e.playlistFailure("Couldn't load this playlist."))
            }
        }

    private fun PlaylistEdits.apply(
        action: MediaCardAction.EditPlaylist,
        response: PlaylistResponse,
    ) {
        val playlistId = response.playlist.id
        val index = response.items.indexOfFirst { it.metadataId == action.metadataId }
        if (index == -1) return
        val item = response.items[index]
        val others = response.items - item
        val target = when (action.edit) {
            PlaylistEdit.MOVE_TO_TOP -> {
                0
            }

            PlaylistEdit.MOVE_UP -> {
                index - 1
            }

            PlaylistEdit.MOVE_DOWN -> {
                index + 1
            }

            PlaylistEdit.MOVE_TO_END -> {
                others.size
            }

            PlaylistEdit.REMOVE -> {
                submit(response.with(items = others)) { client.playlists.remove(playlistId, item.metadataId) }
                return
            }
        }
        // The menu can be older than the list.
        if (target !in 0..others.size) return
        val before: MetadataId? = others.getOrNull(target)?.metadataId
        submit(response.with(items = others.take(target) + item + others.drop(target))) {
            client.playlists.move(playlistId, item.metadataId, before)
        }
    }
}

/** Shows what the user changes about a playlist at once, and sends it in the same order. */
@Stable
private class PlaylistEdits(
    private val scope: CoroutineScope,
) {
    /** The playlist with the changes that weren't loaded yet. */
    var edited by mutableStateOf<PlaylistResponse?>(null)
    var message by mutableStateOf<String?>(null)

    /** Changes when everything was sent, a reason to load again. */
    var settled by mutableIntStateOf(0)
        private set

    private val requests = Mutex()

    @Volatile
    private var last: PlaylistResponse? = null

    val isPending: Boolean get() = last != null

    fun submit(
        result: PlaylistResponse,
        request: suspend () -> Unit,
    ) {
        edited = result
        last = result
        // Leaving the screen doesn't take it back.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                requests.withLock {
                    try {
                        request()
                    } catch (_: Throwable) {
                        edited = null
                        message = "Couldn't change the playlist."
                    }
                }
                if (last === result) {
                    last = null
                    settled += 1
                }
            }
        }
    }
}

private fun PlaylistResponse.with(
    name: String = playlist.name,
    items: List<PlaylistItem> = this.items,
) = PlaylistResponse(Playlist(playlist.id, name, items.size), items, userStates)

private fun List<MediaCardModel>.findPlay(): PlayModel? {
    val playable = filter { it.mediaLinkId != null }
    val card = playable.firstOrNull { it.state?.isWatched != true } ?: playable.firstOrNull() ?: return null
    val progress = card.state?.progress
    return PlayModel(card.mediaLinkId!!, if (progress == null) "Play" else "Resume", progress, remaining = null)
}
