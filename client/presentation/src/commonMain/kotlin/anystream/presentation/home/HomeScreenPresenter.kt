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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import anystream.client.AnyStreamClient
import anystream.client.downloads.Downloads
import anystream.models.Library
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.Notification
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.media.WatchedChanges
import anystream.presentation.media.applyTo
import anystream.presentation.media.changedIds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf

data class HomeScreenProps(
    val changes: WatchedChanges,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onDownloadsClicked: () -> Unit = {},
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
        val booksRevision by client.books.revision.collectAsState()
        val request by rememberUpdatedState(Triple(refetchTick, booksRevision, changes.settledRevision))
        var isFirstLoad by remember { mutableStateOf(true) }
        val initial = remember { props.lastLoaded.content as? LoadState.Loaded ?: findStored() ?: LoadState.Loading }
        val state by produceState<LoadState>(initial) {
            // A change while it loads loads it once more afterwards, instead of starting over.
            snapshotFlow { request }.collect {
                val loaded = load(changes.revision)
                if (loaded is LoadState.Loaded || value !is LoadState.Loaded) {
                    value = loaded
                    isUpToDate = loaded is LoadState.Loaded
                    props.lastLoaded.content = loaded
                } else if (isRefreshing || !isUpToDate) {
                    message = "Couldn't refresh."
                }
                isRefreshing = false
                isFirstLoad = false
            }
        }

        return when (val state = state) {
            LoadState.Loading -> {
                HomeScreenModel.Loading
            }

            LoadState.Failed -> {
                val downloadCount by remember { downloads?.count ?: flowOf(0) }.collectAsState(0)
                HomeScreenModel.LoadingFailed(onRetry, props.onDownloadsClicked.takeIf { downloadCount > 0 })
            }

            is LoadState.Loaded -> {
                if (state.home.isEmpty()) return HomeScreenModel.Empty
                val pending = changes.since(state.revision)
                val changedIds = pending.changedIds
                val unlistedIds = changes.watchlistSince(state.revision).filterValues { !it }.keys
                val userStates = pending.applyTo(state.home.userStates)
                val home = remember(state, changedIds, unlistedIds) { state.home.without(changedIds, unlistedIds) }
                val sections = remember(home, userStates) { home.toSections(state.libraries, userStates) }
                HomeScreenModel.Loaded(
                    libraries = state.libraries,
                    recentlyAdded = home.recentlyAdded,
                    popular = home.popular,
                    watchlist = home.watchlist,
                    userStates = userStates,
                    sections = sections,
                    featured = remember(home, sections) { home.toFeatured(sections, userStates) },
                    rows = home.layout,
                    discovery = home.discovery,
                    isRefreshing = isRefreshing,
                    isStored = isFirstLoad,
                    onRefresh = {
                        isRefreshing = true
                        onRefetch()
                    },
                    onChange = changes::submit,
                    message = message ?: changes.message ?: changes.removal?.let { "Removed from Continue watching." },
                    onUndo = changes::undoRemoval.takeIf { message == null && changes.message == null && changes.removal != null },
                    onMessageShown = {
                        when {
                            message != null -> message = null
                            changes.message != null -> changes.message = null
                            else -> changes.removal = null
                        }
                    },
                )
            }
        }
    }

    /** What the user saw the last time, also before a restart. An empty one would only be in the way of the first titles. */
    private fun findStored(): LoadState.Loaded? =
        client.library.home.value
            ?.takeUnless { it.isEmpty() }
            ?.let { LoadState.Loaded(it, client.library.libraries.value, revision = 0) }

    private suspend fun load(revision: Int): LoadState =
        try {
            coroutineScope {
                val home = async { client.library.getHomeData() }
                val libraries = async { client.library.getLibraries() }
                LoadState.Loaded(home.await(), libraries.await(), revision)
            }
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
            recentAudiobooks.isEmpty() &&
            recentBooks.isEmpty() &&
            playedAlbums.isEmpty() &&
            popular.movies.isEmpty() &&
            popular.tvShows.isEmpty()
}
