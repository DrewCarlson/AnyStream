/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.presentation.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.models.api.Notification
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.library.Paging
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val PAGE_SIZE = 120

data class MusicLibraryScreenProps(
    val library: Library,
    val session: MusicLibrarySession,
    val lastLoaded: LastLoaded = LastLoaded(),
)

@SingleIn(AppScope::class)
@Inject
class MusicLibraryScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<MusicLibraryScreenProps, MusicLibraryScreenModel> {
    private data class Page(
        val albums: List<MusicAlbum>,
        val artists: List<MusicArtist>,
        val total: Int,
    ) {
        val size: Int get() = albums.size + artists.size

        /** Titles can move to the next page while others are added. */
        operator fun plus(next: Page) =
            Page(
                albums = (albums + next.albums).distinctBy(MusicAlbum::id),
                artists = (artists + next.artists).distinctBy(MusicArtist::id),
                total = next.total,
            )
    }

    private data class Content(
        val selection: MusicSelection,
        val refetchTick: Int,
        val page: Page,
        val filters: LibraryFilters,
    )

    @Composable
    override fun model(props: MusicLibraryScreenProps): MusicLibraryScreenModel {
        var retryTick by remember { mutableIntStateOf(0) }
        return key(props.library.id, retryTick) { loadItems(props, onRetry = { retryTick += 1 }) }
    }

    @Composable
    private fun loadItems(
        props: MusicLibraryScreenProps,
        onRetry: () -> Unit,
    ): MusicLibraryScreenModel {
        val library = props.library
        val session = props.session
        val scope = rememberCoroutineScope()
        var refetchTick by remember { mutableIntStateOf(0) }
        @OptIn(FlowPreview::class)
        LaunchedEffect(Unit) {
            client.notifications.notifications
                .filter { (it is Notification.MediaChanged && it.libraryId == library.id) || it is Notification.SessionReady }
                .debounce(REFETCH_DEBOUNCE)
                .collect { refetchTick += 1 }
        }

        // One at a time, a page has to continue the items it is added to.
        val requests = remember { Mutex() }
        var content by remember { mutableStateOf(props.lastLoaded.content as? Content) }
        var isUpToDate by remember { mutableStateOf(false) }
        var hasFailed by remember { mutableStateOf(false) }
        var isRefreshing by remember { mutableStateOf(false) }
        var isLoadingMore by remember { mutableStateOf(false) }
        var hasLoadingMoreFailed by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }

        val selection = session.selection
        LaunchedEffect(session, selection, refetchTick) {
            requests.withLock {
                val shown = content
                if (isUpToDate && shown?.selection == selection && shown.refetchTick == refetchTick) return@LaunchedEffect
                try {
                    val count = if (shown == null || shown.selection == selection) session.itemCount else 0
                    content = coroutineScope {
                        val filters = async { loadFilters(library.id) ?: shown?.filters ?: LibraryFilters() }
                        val page = loadPage(library.id, selection, offset = 0, limit = count.coerceAtLeast(PAGE_SIZE))
                        Content(selection, refetchTick, page, filters.await())
                    }
                    isUpToDate = true
                    hasLoadingMoreFailed = false
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (shown == null) {
                        hasFailed = true
                    } else {
                        if (shown.selection != selection || isRefreshing) message = "Couldn't update the library."
                        session.selection = shown.selection
                    }
                }
                isRefreshing = false
            }
        }
        SideEffect {
            props.lastLoaded.content = content
            content?.let { session.itemCount = it.page.size }
        }

        fun loadMore() {
            if (isLoadingMore) return
            isLoadingMore = true
            hasLoadingMoreFailed = false
            scope.launch {
                requests.withLock {
                    val shown = content ?: return@withLock
                    if (shown.selection != session.selection) return@withLock
                    try {
                        content = shown.copy(page = shown.page + loadPage(library.id, shown.selection, shown.page.size, PAGE_SIZE))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        hasLoadingMoreFailed = true
                    }
                }
                isLoadingMore = false
            }
        }

        val shown = content
            ?: return if (hasFailed) MusicLibraryScreenModel.LoadingFailed(onRetry) else MusicLibraryScreenModel.Loading
        return MusicLibraryScreenModel.Loaded(
            library = library,
            selection = selection,
            loadedSelection = shown.selection,
            onSelectionChange = { session.selection = it },
            albums = shown.page.albums,
            artists = shown.page.artists,
            total = shown.page.total,
            filters = shown.filters,
            paging = when {
                shown.page.size >= shown.page.total -> Paging.COMPLETE
                isLoadingMore -> Paging.LOADING
                hasLoadingMoreFailed -> Paging.FAILED
                else -> Paging.READY
            },
            onLoadMore = ::loadMore,
            isRefreshing = isRefreshing,
            onRefresh = {
                isRefreshing = true
                refetchTick += 1
            },
            message = message,
            onMessageShown = { message = null },
        )
    }

    /** The library can be shown without them. */
    private suspend fun loadFilters(libraryId: LibraryId): LibraryFilters? =
        try {
            client.library.getLibraryFilters(libraryId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    private suspend fun loadPage(
        libraryId: LibraryId,
        selection: MusicSelection,
        offset: Int,
        limit: Int,
    ): Page {
        val page = try {
            if (selection.showsArtists) {
                val response = client.music.getArtists(libraryId, offset, limit, selection.isArtistsDescending)
                Page(emptyList(), response.artists, response.total)
            } else {
                val response = client.music.getAlbums(libraryId, offset, limit, selection.query)
                Page(response.albums, emptyList(), response.total)
            }
        } catch (_: NoTransformationFoundException) {
            // Older servers find no music in their libraries.
            Page(emptyList(), emptyList(), total = 0)
        }
        // Without more items there would be no end of loading.
        return if (page.size == 0) page.copy(total = offset) else page
    }
}
