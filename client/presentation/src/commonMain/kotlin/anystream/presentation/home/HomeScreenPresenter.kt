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
package anystream.presentation.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import anystream.client.downloads.Downloads
import anystream.models.Library
import anystream.models.MediaLinkId
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.Notification
import anystream.models.api.PinnedRowId
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.media.WatchedChanges
import anystream.presentation.media.applyTo
import anystream.presentation.media.changedIds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class HomeScreenProps(
    val changes: WatchedChanges,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onDownloadsClicked: () -> Unit = {},
    val onPlay: (MediaLinkId) -> Unit = {},
)

private const val REFETCH_DEBOUNCE_MS = 500L

@SingleIn(AppScope::class)
@Inject
class HomeScreenPresenter(
    private val client: AnyStreamClient,
    private val downloads: Downloads? = null,
) : Presenter<HomeScreenProps, HomeScreenModel> {
    @Composable
    override fun model(props: HomeScreenProps): HomeScreenModel {
        var refetchTick by remember { mutableIntStateOf(0) }
        @OptIn(FlowPreview::class)
        LaunchedEffect(Unit) {
            client.notifications.notifications
                .filter { it is Notification.MediaChanged || it is Notification.SessionReady }
                .debounce(REFETCH_DEBOUNCE_MS)
                .collect { refetchTick += 1 }
        }
        var retryTick by remember { mutableIntStateOf(0) }
        val onRetry = remember { { retryTick += 1 } }
        // A retry starts over from Loading, a refetch keeps the current content.
        return key(retryTick) { produceHomeState(props, refetchTick, onRefetch = { refetchTick += 1 }, onRetry) }
    }

    private sealed interface LoadState {
        data object Loading : LoadState

        data class Loaded(
            val home: HomeResponse,
            val libraries: List<Library>,
            val revision: Int,
        ) : LoadState

        data object Failed : LoadState
    }

    @Composable
    private fun produceHomeState(
        props: HomeScreenProps,
        refetchTick: Int,
        onRefetch: () -> Unit,
        onRetry: () -> Unit,
    ): HomeScreenModel {
        val changes = props.changes
        var message by remember { mutableStateOf<String?>(null) }
        var isUpToDate by remember { mutableStateOf(false) }
        var isRefreshing by remember { mutableStateOf(false) }
        // Shown until the home screen that was loaded afterwards has it.
        var newRows by remember { mutableStateOf<List<HomeRow>?>(null) }
        var areRowsSaved by remember { mutableStateOf(false) }
        val saving = remember { Mutex() }
        val scope = rememberCoroutineScope()
        val randomPlayer = rememberRandomPlayer(client.library, props.onPlay, onMessage = { message = it })
        val booksRevision by client.books.revision.collectAsState()
        val state by produceState<LoadState>(
            props.lastLoaded.content as? LoadState.Loaded ?: LoadState.Loading,
            refetchTick + booksRevision,
            changes.settledRevision,
        ) {
            val loaded = load(changes.revision)
            if (loaded is LoadState.Loaded || !isUpToDate) {
                value = loaded
                isUpToDate = loaded is LoadState.Loaded
                props.lastLoaded.content = loaded
                if (loaded is LoadState.Loaded && areRowsSaved) newRows = null
            } else if (isRefreshing) {
                message = "Couldn't refresh."
            }
            isRefreshing = false
        }

        fun changeRows(rows: List<HomeRow>) {
            val shownRows = newRows ?: (state as? LoadState.Loaded)?.home?.layout.orEmpty()
            val keptIds = rows.map(HomeRow::id)
            val removedIds = shownRows.map(HomeRow::id).filterNot(keptIds::contains).mapNotNull { PinnedRowId.parse(it) }
            newRows = rows
            areRowsSaved = false
            scope.launch {
                try {
                    // One after the other, so that the last change also is the last for the server.
                    // Leaving the screen must not lose it.
                    withContext(NonCancellable) {
                        saving.withLock {
                            removedIds.forEach { client.library.setPinned(it, false) }
                            if (newRows === rows) client.library.saveHomeLayout(rows)
                        }
                    }
                    if (newRows === rows) {
                        areRowsSaved = true
                        onRefetch()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (newRows === rows) newRows = null
                    message = "Couldn't save the rows of your home screen."
                }
            }
        }

        return when (val state = state) {
            LoadState.Loading -> {
                HomeScreenModel.Loading
            }

            LoadState.Failed -> {
                val downloadedItems by remember { downloads?.items ?: flowOf(null) }.collectAsState(null)
                HomeScreenModel.LoadingFailed(onRetry, props.onDownloadsClicked.takeUnless { downloadedItems.isNullOrEmpty() })
            }

            is LoadState.Loaded -> {
                if (state.home.isEmpty()) return HomeScreenModel.Empty
                val pending = changes.since(state.revision)
                val changedIds = pending.changedIds
                val unlistedIds = changes.watchlistSince(state.revision).filterValues { !it }.keys
                val userStates = pending.applyTo(state.home.userStates)
                val home = remember(state, changedIds, unlistedIds, newRows) {
                    state.home.without(changedIds, unlistedIds).withLayout(newRows ?: state.home.layout)
                }
                HomeScreenModel.Loaded(
                    libraries = state.libraries,
                    recentlyAdded = home.recentlyAdded,
                    popular = home.popular,
                    watchlist = home.watchlist,
                    userStates = userStates,
                    sections = remember(home, userStates) { home.toSections(state.libraries, userStates) },
                    rows = home.layout,
                    discovery = home.discovery,
                    onRowsChange = ::changeRows,
                    onPlaySomething = { randomPlayer.play() }.takeIf { home.layout.isNotEmpty() },
                    isRefreshing = isRefreshing,
                    onRefresh = {
                        isRefreshing = true
                        onRefetch()
                    },
                    onChange = changes::submit,
                    message = message ?: changes.message,
                    onMessageShown = { if (message != null) message = null else changes.message = null },
                )
            }
        }
    }

    private suspend fun load(revision: Int): LoadState =
        try {
            LoadState.Loaded(client.library.getHomeData(), client.library.getLibraries(), revision)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            LoadState.Failed
        }

    private fun HomeResponse.isEmpty(): Boolean =
        layout.none(HomeRow::isHidden) &&
            discovery.isEmpty() &&
            currentlyWatching.playbackStates.isEmpty() &&
            nextUp.isEmpty() &&
            audiobooks.isEmpty() &&
            watchlist.isEmpty() &&
            recentlyAdded.movies.isEmpty() &&
            recentlyAdded.tvShows.isEmpty() &&
            recentAlbums.isEmpty() &&
            currentlyReading.isEmpty() &&
            recentBooks.isEmpty() &&
            popular.movies.isEmpty() &&
            popular.tvShows.isEmpty()
}
