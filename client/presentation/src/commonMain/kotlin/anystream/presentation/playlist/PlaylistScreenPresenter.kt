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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.UserListId
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.home.rememberHomePin
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.WatchedChanges
import anystream.presentation.media.applyTo
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
        val edits = remember { ListEdits<PlaylistResponse>(scope, "Couldn't update the playlist.") }
        val homePin = rememberHomePin(client.library, PinnedRowId(PinnedRowType.PLAYLIST, id.value), onFailure = { edits.message = it })
        var loads by remember { mutableIntStateOf(0) }
        var state by remember { mutableStateOf<State?>(props.lastLoaded.content as? State.Loaded) }
        PlaylistChangesEffect(client, id) { loads += 1 }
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
                    val all = response.items.mapIndexed { index, item -> factory.playlistItem(item, index, response.items.size) }
                    if (response.playlist.canEdit) all else all.map(MediaCardModel::withoutEdits)
                }
                PlaylistScreenModel.Loaded(
                    id = id,
                    name = response.playlist.name,
                    cards = cards,
                    play = remember(cards) { cards.findPlay() },
                    onChange = changes::submit,
                    onEdit = { action ->
                        val shown = edits.edited ?: current.response
                        edits.edit(client.playlists, id, shown.items, action.metadataId, action.edit, PlaylistItem::metadataId) {
                            shown.with(items = it)
                        }
                    },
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
                    sharing = producePlaylistSharing(
                        client = client,
                        playlist = response.playlist,
                        onLeft = props.onDeleted,
                        onFailure = { edits.message = it },
                    ),
                    homePin = homePin,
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
}

private fun PlaylistResponse.with(
    name: String = playlist.name,
    items: List<PlaylistItem> = this.items,
) = PlaylistResponse(playlist.with(name, items.size), items, userStates)

/** For playlists that the user may only see. */
private fun MediaCardModel.withoutEdits() = copy(actions = actions.filterNot { it is MediaCardAction.EditPlaylist })

private fun List<MediaCardModel>.findPlay(): PlayModel? {
    val playable = filter { it.mediaLinkId != null }
    val card = playable.firstOrNull { it.state?.isWatched != true } ?: playable.firstOrNull() ?: return null
    val progress = card.state?.progress
    return PlayModel(card.mediaLinkId!!, if (progress == null) "Play" else "Resume", progress, remaining = null)
}
