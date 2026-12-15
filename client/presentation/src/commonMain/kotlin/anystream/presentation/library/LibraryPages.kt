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
package anystream.presentation.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.api.Notification
import anystream.presentation.core.LastLoaded
import anystream.presentation.music.REFETCH_DEBOUNCE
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

/** How the user browses a library, kept while other screens are open. [S] is what they chose to be listed. */
@Stable
abstract class PagedSession<S>(
    selection: S,
    /** Called with what could be listed. */
    internal val onLoaded: (S) -> Unit,
) {
    internal var selection by mutableStateOf(selection)

    /** Coming back needs all of them to find the place where the user left. */
    internal var itemCount = 0
}

internal data class LibraryPage<out T>(
    val items: List<T>,
    val total: Int,
)

internal sealed interface LibraryPages<out S, out T> {
    data object Loading : LibraryPages<Nothing, Nothing>

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : LibraryPages<Nothing, Nothing>

    data class Loaded<out S, out T>(
        /** What the user chose. */
        val selection: S,
        /** What is listed, follows [selection]. */
        val loadedSelection: S,
        val items: List<T>,
        val total: Int,
        val filters: LibraryFilters,
        val paging: Paging,
        val onLoadMore: () -> Unit,
        /** Where each letter starts, empty when there is no use for it. */
        val letters: Map<String, Int>,
        /** Loads everything up to the item at this place. */
        val onJumpTo: (offset: Int) -> Unit,
        val isRefreshing: Boolean,
        val onRefresh: () -> Unit,
        val message: String?,
        val onMessageShown: () -> Unit,
    ) : LibraryPages<S, T>
}

private data class PagesContent<S, T>(
    val selection: S,
    val version: Int,
    val page: LibraryPage<T>,
    val filters: LibraryFilters,
)

/**
 * Lists a library page by page, and follows its changes without going back to a spinner.
 *
 * @param id tells the items apart.
 * @param revision loads what is listed again when it changes.
 * @param queryOf null when the selection doesn't list titles.
 */
@Composable
internal fun <S, T> AnyStreamClient.loadPages(
    libraryId: LibraryId,
    session: PagedSession<S>,
    lastLoaded: LastLoaded,
    id: (T) -> Any,
    queryOf: (S) -> LibraryQuery?,
    revision: Int = 0,
    loadPage: suspend (selection: S, offset: Int, limit: Int) -> LibraryPage<T>,
): LibraryPages<S, T> {
    var retryTick by remember { mutableIntStateOf(0) }
    return key(libraryId, retryTick) {
        loadPages(libraryId, session, lastLoaded, id, revision, queryOf, onRetry = { retryTick += 1 }, loadPage)
    }
}

@Composable
private fun <S, T> AnyStreamClient.loadPages(
    libraryId: LibraryId,
    session: PagedSession<S>,
    lastLoaded: LastLoaded,
    id: (T) -> Any,
    revision: Int,
    queryOf: (S) -> LibraryQuery?,
    onRetry: () -> Unit,
    loadPage: suspend (selection: S, offset: Int, limit: Int) -> LibraryPage<T>,
): LibraryPages<S, T> {
    val scope = rememberCoroutineScope()
    var refetchTick by remember { mutableIntStateOf(0) }
    @OptIn(FlowPreview::class)
    LaunchedEffect(Unit) {
        notifications.notifications
            .filter { (it is Notification.MediaChanged && it.libraryId == libraryId) || it is Notification.SessionReady }
            .debounce(REFETCH_DEBOUNCE)
            .collect { refetchTick += 1 }
    }
    val version = refetchTick + revision

    // One at a time, a page has to continue the items it is added to.
    val requests = remember { Mutex() }

    @Suppress("UNCHECKED_CAST")
    var content by remember { mutableStateOf(lastLoaded.content as? PagesContent<S, T>) }
    var isUpToDate by remember { mutableStateOf(false) }
    var hasFailed by remember { mutableStateOf(false) }
    var isRefreshing by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var hasLoadingMoreFailed by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun load(
        selection: S,
        offset: Int,
        limit: Int,
    ): LibraryPage<T> {
        val page = try {
            loadPage(selection, offset, limit)
        } catch (_: NoTransformationFoundException) {
            // Older servers know nothing about this kind of library.
            LibraryPage(emptyList(), total = 0)
        }
        // Without more items there would be no end of loading.
        return if (page.items.isEmpty()) page.copy(total = offset) else page
    }

    val selection = session.selection
    LaunchedEffect(session, selection, version) {
        requests.withLock {
            val shown = content
            if (isUpToDate && shown?.selection == selection && shown?.version == version) return@LaunchedEffect
            try {
                val count = if (shown == null || shown.selection == selection) session.itemCount else 0
                content = coroutineScope {
                    val filters = async { loadFilters(libraryId) ?: shown?.filters ?: LibraryFilters() }
                    val page = load(selection, offset = 0, limit = count.coerceAtLeast(PAGE_SIZE))
                    PagesContent(selection, version, page, filters.await())
                }
                session.onLoaded(selection)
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
        lastLoaded.content = content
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
                if (shown.selection != session.selection || limit <= 0) return@withLock
                try {
                    val next = load(shown.selection, count, limit)
                    // Titles can move to the next page while others are added.
                    content = shown.copy(page = LibraryPage((shown.page.items + next.items).distinctBy(id), next.total))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    hasLoadingMoreFailed = true
                }
            }
            isLoadingMore = false
        }
    }

    val shown = content ?: return if (hasFailed) LibraryPages.LoadingFailed(onRetry) else LibraryPages.Loading
    return LibraryPages.Loaded(
        selection = selection,
        loadedSelection = shown.selection,
        items = shown.page.items,
        total = shown.page.total,
        filters = shown.filters,
        paging = when {
            shown.page.items.size >= shown.page.total -> Paging.COMPLETE
            isLoadingMore -> Paging.LOADING
            hasLoadingMoreFailed -> Paging.FAILED
            else -> Paging.READY
        },
        onLoadMore = { if (!isLoadingMore) loadMore(end = null) },
        letters = loadLetters(libraryId, queryOf(shown.selection), shown.page.total, shown.version),
        onJumpTo = { offset -> loadMore(end = offset + PAGE_SIZE) },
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
private suspend fun AnyStreamClient.loadFilters(libraryId: LibraryId): LibraryFilters? =
    try {
        library.getLibraryFilters(libraryId)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
