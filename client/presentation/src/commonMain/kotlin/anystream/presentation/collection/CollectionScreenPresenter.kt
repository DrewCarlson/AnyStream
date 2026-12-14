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
package anystream.presentation.collection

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
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.MediaCollection
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.UserMediaState
import anystream.models.api.CollectionItem
import anystream.models.api.CollectionResponse
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.home.rememberHomePin
import anystream.presentation.library.Paging
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.PlaylistEdit
import anystream.presentation.media.WatchedChanges
import anystream.presentation.media.applyTo
import anystream.presentation.media.targetOf
import anystream.presentation.playlist.ListEdits
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class CollectionScreenProps(
    val collectionId: CollectionId,
    val changes: WatchedChanges,
    val lastLoaded: LastLoaded = LastLoaded(),
    /** The rest of the collection follows as a playlist. */
    val onPlay: (MediaLinkId, UserListId) -> Unit = { _, _ -> },
    val onDeleted: () -> Unit = {},
)

private const val PAGE_SIZE = 120

@SingleIn(AppScope::class)
@Inject
class CollectionScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<CollectionScreenProps, CollectionScreenModel> {
    private sealed interface State {
        data class Loaded(
            val content: Content,
            val revision: Int,
        ) : State

        data object NotFound : State

        data class Failed(
            val message: String,
        ) : State
    }

    private data class Content(
        val collection: MediaCollection,
        val items: List<CollectionItem>,
        val total: Int,
        val userStates: Map<MetadataId, UserMediaState>,
    )

    @Composable
    override fun model(props: CollectionScreenProps): CollectionScreenModel = key(props.collectionId) { produceCollection(props) }

    @Composable
    private fun produceCollection(props: CollectionScreenProps): CollectionScreenModel {
        val id = props.collectionId
        val changes = props.changes
        val scope = rememberCoroutineScope()
        val canEdit = client.canEditCollections()
        val edits = remember { ListEdits<Content>(scope, "Couldn't change the collection.") }
        val homePin = rememberHomePin(
            library = client.library,
            id = PinnedRowId(PinnedRowType.COLLECTION, id.value),
            onFailure = { edits.message = it },
        )
        var loads by remember { mutableIntStateOf(0) }
        var state by remember { mutableStateOf<State?>(props.lastLoaded.content as? State.Loaded) }
        var isLoadingMore by remember { mutableStateOf(false) }
        var hasLoadingMoreFailed by remember { mutableStateOf(false) }
        var isStartingPlayback by remember { mutableStateOf(false) }
        LaunchedEffect(loads, edits.settled, changes.settledRevision) {
            if (state !is State.Loaded) state = null
            val revision = changes.revision
            // Everything that is shown is loaded again, the place would be lost without it.
            val count = (state as? State.Loaded)?.content?.items?.size ?: 0
            val loaded = load(id, revision, count.coerceAtLeast(PAGE_SIZE))
            // It is loaded again once they are saved.
            if (edits.isPending) return@LaunchedEffect
            // What is shown stays when only the connection is missing.
            if (loaded is State.Failed && state is State.Loaded) {
                hasLoadingMoreFailed = true
                return@LaunchedEffect
            }
            state = loaded
            hasLoadingMoreFailed = false
            edits.edited = null
            props.lastLoaded.content = loaded
        }

        fun loadMore(shown: State.Loaded) {
            if (isLoadingMore) return
            hasLoadingMoreFailed = false
            if (edits.edited != null) {
                // It isn't known what follows the changed titles.
                loads += 1
                return
            }
            isLoadingMore = true
            scope.launch {
                try {
                    val next = client.collections.get(id, offset = shown.content.items.size, limit = PAGE_SIZE)
                    // Something newer was loaded in the meantime, or changed.
                    if (state === shown && edits.edited == null) {
                        state = shown.copy(content = shown.content + next).also { props.lastLoaded.content = it }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    hasLoadingMoreFailed = true
                } finally {
                    isLoadingMore = false
                }
            }
        }

        fun play() {
            if (isStartingPlayback) return
            isStartingPlayback = true
            scope.launch {
                try {
                    val listId = UserListId(id.value)
                    val item = client.playlists.get(listId).findPlay()
                    if (item == null) edits.message = "There is nothing to play." else props.onPlay(item, listId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    edits.message = "Couldn't play the collection."
                } finally {
                    isStartingPlayback = false
                }
            }
        }

        fun delete() {
            scope.launch {
                try {
                    client.collections.delete(id)
                    state = State.NotFound
                    props.lastLoaded.content = null
                    props.onDeleted()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    edits.message = "Couldn't delete the collection."
                }
            }
        }

        return when (val current = state) {
            null -> {
                CollectionScreenModel.Loading
            }

            State.NotFound -> {
                CollectionScreenModel.NotFound
            }

            is State.Failed -> {
                CollectionScreenModel.LoadingFailed(current.message, onRetry = { loads += 1 })
            }

            is State.Loaded -> {
                val content = edits.edited ?: current.content
                val collection = content.collection
                val pending = changes.since(current.revision)
                val canOrder = canEdit && collection.type == CollectionType.CUSTOM
                val cards = remember(content, pending, canOrder) {
                    val factory = CardFactory(pending.applyTo(content.userStates))
                    content.items.mapIndexedNotNull { index, item ->
                        factory.collectionItem(
                            item = item,
                            index = index,
                            size = content.items.size,
                            canMoveToEnd = index < content.total - 2,
                            canEdit = canOrder,
                        )
                    }
                }
                CollectionScreenModel.Loaded(
                    collection = collection,
                    cards = cards,
                    total = content.total,
                    paging = when {
                        content.items.size >= content.total -> Paging.COMPLETE
                        hasLoadingMoreFailed -> Paging.FAILED
                        isLoadingMore || edits.edited != null -> Paging.LOADING
                        else -> Paging.READY
                    },
                    onLoadMore = { loadMore(current) },
                    onPlay = ::play,
                    isStartingPlayback = isStartingPlayback,
                    canEdit = canEdit && collection.type != CollectionType.AUTOMATIC,
                    onChange = changes::submit,
                    onEdit = { action -> edits.apply(action, edits.edited ?: current.content) },
                    onRename = { name, description ->
                        val latest = edits.edited ?: current.content
                        val text = description.trim().ifEmpty { null }
                        edits.submit(latest.copy(collection = latest.collection.copy(name = name, description = text))) {
                            client.collections.change(id, name, text)
                        }
                    },
                    onDelete = ::delete,
                    // The server doesn't show an empty one to anybody.
                    homePin = homePin?.takeIf { it.isPinned || content.total > 0 },
                    onRefresh = { loads += 1 },
                    message = edits.message ?: changes.message,
                    onMessageShown = { if (edits.message != null) edits.message = null else changes.message = null },
                )
            }
        }
    }

    private suspend fun load(
        id: CollectionId,
        revision: Int,
        limit: Int,
    ): State =
        try {
            val response = client.collections.get(id, offset = 0, limit = limit)
            State.Loaded(Content(response.collection, response.items, response.total, response.userStates), revision)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if ((e as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound) {
                State.NotFound
            } else {
                State.Failed(e.collectionFailure("Couldn't load this collection."))
            }
        }

    /** Titles can move to the next page while others are added. */
    private operator fun Content.plus(next: CollectionResponse) =
        Content(
            collection = next.collection,
            items = (items + next.items).distinctBy { it.id },
            // Without more items there would be no end of loading.
            total = if (next.items.isEmpty()) items.size else next.total,
            userStates = userStates + next.userStates,
        )

    private fun ListEdits<Content>.apply(
        action: MediaCardAction.EditPlaylist,
        content: Content,
    ) {
        val collectionId = content.collection.id
        val titleId = action.metadataId
        val index = content.items.indexOfFirst { it.id == titleId }
        if (index == -1) return
        val item = content.items[index]
        val others = content.items - item
        when (action.edit) {
            PlaylistEdit.REMOVE -> {
                submit(content.copy(items = others, total = content.total - 1)) { client.collections.remove(collectionId, titleId) }
            }

            PlaylistEdit.MOVE_TO_END -> {
                submit(content.copy(items = others + item)) { client.collections.move(collectionId, titleId, before = null) }
            }

            else -> {
                val target = action.edit.targetOf(index, content.items.size) ?: return
                val before = others.getOrNull(target)?.id
                // Only the server knows what follows the titles that were loaded.
                if (before == null && content.items.size < content.total) return
                submit(content.copy(items = others.take(target) + item + others.drop(target))) {
                    client.collections.move(collectionId, titleId, before)
                }
            }
        }
    }
}

private val CollectionItem.id: MetadataId? get() = movie?.id ?: tvShow?.id

private fun PlaylistResponse.findPlay(): MediaLinkId? {
    val playable = items.filter { it.mediaLinkId != null }
    val item: PlaylistItem? = playable.firstOrNull { userStates[it.metadataId]?.isWatched != true } ?: playable.firstOrNull()
    return item?.mediaLinkId
}
