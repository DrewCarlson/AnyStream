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
package anystream.presentation.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaItem
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.CollectionBody
import anystream.models.api.CollectionFilter
import anystream.models.api.Notification
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.models.toMediaItems
import anystream.presentation.collection.canEditCollections
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.home.rememberHomePin
import anystream.presentation.home.rememberRandomPlayer
import anystream.presentation.media.CardFactory
import anystream.presentation.media.WatchedChanges
import anystream.presentation.media.applyTo
import anystream.presentation.media.changedIds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds

data class LibraryScreenProps(
    val libraryId: LibraryId,
    val changes: WatchedChanges,
    val session: LibrarySession? = null,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onPlay: (MediaLinkId) -> Unit = {},
)

private const val REFETCH_DEBOUNCE_MS = 500L

private const val PAGE_SIZE = 120

/** All titles are loaded again at once, which takes long after scrolling through many. A scan would cause it all the time. */
private const val MANY_ITEMS = 4 * PAGE_SIZE
private val MANY_ITEMS_REFETCH_PAUSE = 10.seconds

@SingleIn(AppScope::class)
@Inject
class LibraryScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<LibraryScreenProps, LibraryScreenModel> {
    @Composable
    override fun model(props: LibraryScreenProps): LibraryScreenModel {
        val libraries by client.library.libraries.collectAsState()
        val library = libraries.firstOrNull { it.id == props.libraryId }
        var retryTick by remember { mutableIntStateOf(0) }
        val onRetry = remember { { retryTick += 1 } }
        val session = props.session ?: remember(props.libraryId) { LibrarySession() }

        // Changing library or retrying starts over from Loading.
        return key(props.libraryId, library, retryTick) {
            if (library == null) {
                findLibrary(props.libraryId, onRetry)
            } else {
                loadItems(library, session, props.changes, props.lastLoaded, onRetry, props.onPlay)
            }
        }
    }

    /** The known list may be out of date, so ask the server before giving up. */
    @Composable
    private fun findLibrary(
        libraryId: LibraryId,
        onRetry: () -> Unit,
    ): LibraryScreenModel {
        val state by produceState<LibraryScreenModel>(LibraryScreenModel.Loading) {
            value = try {
                if (client.library.getLibraries().any { it.id == libraryId }) {
                    LibraryScreenModel.Loading
                } else {
                    LibraryScreenModel.NotFound
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                LibraryScreenModel.LoadingFailed(onRetry)
            }
        }
        return state
    }

    private data class Content(
        val query: LibraryQuery,
        val refetchTick: Int,
        val revision: Int,
        val page: Page,
    )

    private data class Page(
        val items: List<MediaItem>,
        val userStates: Map<MetadataId, UserMediaState>,
        val total: Int,
    )

    @Composable
    private fun loadItems(
        library: Library,
        session: LibrarySession,
        changes: WatchedChanges,
        lastLoaded: LastLoaded,
        onRetry: () -> Unit,
        onPlay: (MediaLinkId) -> Unit,
    ): LibraryScreenModel {
        val scope = rememberCoroutineScope()
        var refetchTick by remember { mutableIntStateOf(0) }
        @OptIn(FlowPreview::class)
        LaunchedEffect(Unit) {
            client.notifications.notifications
                .filter { (it is Notification.MediaChanged && it.libraryId == library.id) || it is Notification.SessionReady }
                .debounce(REFETCH_DEBOUNCE_MS)
                .conflate()
                .collect {
                    refetchTick += 1
                    if (session.itemCount > MANY_ITEMS) delay(MANY_ITEMS_REFETCH_PAUSE)
                }
        }

        // One at a time, a page has to continue the items it is added to.
        val requests = remember { Mutex() }
        var content by remember { mutableStateOf(lastLoaded.content as? Content) }
        var filters by remember { mutableStateOf(lastLoaded.filters) }
        var isUpToDate by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        val randomPlayer = rememberRandomPlayer(client.library, onPlay, onMessage = { message = it })
        val homePin = rememberHomePin(client.library, PinnedRowId(PinnedRowType.LIBRARY, library.id.value), onFailure = { message = it })
        var hasFailed by remember { mutableStateOf(false) }
        var isRefreshing by remember { mutableStateOf(false) }
        var isLoadingMore by remember { mutableStateOf(false) }
        var hasLoadingMoreFailed by remember { mutableStateOf(false) }

        val query = session.query
        LaunchedEffect(session, query, refetchTick, changes.settledRevision) {
            requests.withLock {
                val shown = content
                val revision = changes.revision
                if (isUpToDate && shown?.query == query && shown.refetchTick == refetchTick && shown.revision == revision) {
                    return@LaunchedEffect
                }
                try {
                    val count = if (shown == null || shown.query == query) session.itemCount else 0
                    val page = loadPage(library, query, offset = 0, limit = count.coerceAtLeast(PAGE_SIZE))
                    content = Content(query, refetchTick, revision, page)
                    session.onLoaded(query)
                    isUpToDate = true
                    hasLoadingMoreFailed = false
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (shown == null || !isUpToDate) {
                        content = null
                        hasFailed = true
                    } else {
                        if (shown.query != query || isRefreshing) message = "Couldn't update the library."
                        session.query = shown.query
                    }
                }
                isRefreshing = false
            }
        }
        // The titles don't wait for them.
        LaunchedEffect(refetchTick, changes.settledRevision) { loadFilters(library)?.let { filters = it } }
        SideEffect {
            lastLoaded.content = content
            lastLoaded.filters = filters
            content?.let { session.itemCount = it.page.items.size }
        }

        /** @param end null for one more page. */
        fun loadMore(end: Int?) {
            isLoadingMore = true
            hasLoadingMoreFailed = false
            scope.launch {
                requests.withLock {
                    val shown = content ?: return@withLock
                    val count = shown.page.items.size
                    val limit = if (end == null) PAGE_SIZE else end - count
                    if (shown.query != session.query || limit <= 0) return@withLock
                    try {
                        val page = loadPage(library, shown.query, offset = count, limit = limit)
                        content = shown.copy(page = shown.page + page)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        hasLoadingMoreFailed = true
                    }
                }
                isLoadingMore = false
            }
        }

        fun saveAsCollection(
            name: String,
            query: LibraryQuery,
        ) {
            scope.launch {
                message = try {
                    client.collections.create(CollectionBody(name, filter = CollectionFilter(library.id, query)))
                    "$name was added to your collections."
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    "Couldn't create $name."
                }
            }
        }

        val canEditCollections = client.canEditCollections()
        val shown = content ?: return if (hasFailed) LibraryScreenModel.LoadingFailed(onRetry) else LibraryScreenModel.Loading
        val pending = changes.since(shown.revision)
        val changedIds = pending.changedIds
        val userStates = pending.applyTo(shown.page.userStates)
        val items = remember(shown, userStates) {
            shown.page.items.filterNot { item ->
                val isWatched = userStates[item.mediaId]?.isWatched == true
                item.mediaId in changedIds &&
                    when (shown.query.watchedFilter) {
                        null -> false
                        WatchedFilter.UNWATCHED, WatchedFilter.STARTED -> isWatched
                        WatchedFilter.WATCHED -> !isWatched
                    }
            }
        }
        return LibraryScreenModel.Loaded(
            library = library,
            mediaItems = items,
            userStates = userStates,
            cards = remember(items, userStates) { items.map(CardFactory(userStates)::libraryItem) },
            total = shown.page.total - (shown.page.items.size - items.size),
            filters = filters,
            query = query,
            loadedQuery = shown.query,
            onQueryChange = { session.query = it },
            paging = when {
                shown.page.items.size >= shown.page.total -> Paging.COMPLETE
                isLoadingMore -> Paging.LOADING
                hasLoadingMoreFailed -> Paging.FAILED
                else -> Paging.READY
            },
            onLoadMore = { if (!isLoadingMore) loadMore(end = null) },
            letters = client.loadLetters(library.id, shown.query, shown.page.total, shown.refetchTick to shown.revision),
            onJumpTo = { offset -> loadMore(end = offset + PAGE_SIZE) },
            onPlaySomething = { randomPlayer.play(library.id, query) },
            isRefreshing = isRefreshing,
            onRefresh = {
                isRefreshing = true
                refetchTick += 1
            },
            onChange = changes::submit,
            onSaveAsCollection = if (canEditCollections && filters?.hasCollections == true && query.filterCount > 0) {
                { name -> saveAsCollection(name, query) }
            } else {
                null
            },
            homePin = homePin,
            message = message ?: changes.message,
            onMessageShown = { if (message != null) message = null else changes.message = null },
        )
    }

    /** Older servers don't have them. */
    private suspend fun loadFilters(library: Library): LibraryFilters? {
        if (library.mediaKind == MediaKind.MUSIC) return null
        return try {
            client.library.getLibraryFilters(library.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun loadPage(
        library: Library,
        query: LibraryQuery,
        offset: Int,
        limit: Int,
    ): Page =
        when (library.mediaKind) {
            MediaKind.MOVIE -> {
                val response = client.library.getMovies(library.id, offset, limit, query)
                val items = response.toMediaItems()
                // Without more items there would be no end of loading.
                val total = if (items.isEmpty()) offset else response.total
                Page(items, response.userStates, total)
            }

            MediaKind.TV -> {
                val response = client.library.getTvShows(library.id, offset, limit, query)
                val items = response.toMediaItems()
                // Older servers don't have pages and send all shows at once.
                val total = if (items.isEmpty()) offset else response.total ?: items.size
                Page(items, response.userStates, total)
            }

            MediaKind.MUSIC -> {
                Page(emptyList(), emptyMap(), 0)
            }

            else -> {
                error("Unsupported library: ${library.mediaKind}")
            }
        }

    /** Titles can move to the next page while others are added. */
    private operator fun Page.plus(next: Page): Page =
        Page(
            items = (items + next.items).distinctBy(MediaItem::mediaId),
            userStates = userStates + next.userStates,
            total = next.total,
        )
}
