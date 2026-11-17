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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.HomeResponse
import anystream.models.api.Notification
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter

data object HomeScreenProps

private const val REFETCH_DEBOUNCE_MS = 500L

@SingleIn(AppScope::class)
@Inject
class HomeScreenPresenter(
    private val client: AnyStreamClient,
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
        return key(retryTick) { produceHomeState(refetchTick, onRetry) }
    }

    @Composable
    private fun produceHomeState(
        refetchTick: Int,
        onRetry: () -> Unit,
    ): HomeScreenModel {
        val state by produceState<HomeScreenModel>(HomeScreenModel.Loading, refetchTick) {
            value = try {
                val homeData = client.library.getHomeData()
                val libraries = client.library.getLibraries()
                if (homeData.isEmpty()) {
                    HomeScreenModel.Empty
                } else {
                    HomeScreenModel.Loaded(
                        libraries = libraries,
                        currentlyWatching = homeData.currentlyWatching,
                        recentlyAdded = homeData.recentlyAdded,
                        popular = homeData.popular,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Outdated content is better than none.
                value.takeIf { it is HomeScreenModel.Loaded } ?: HomeScreenModel.LoadingFailed(onRetry)
            }
        }
        return state
    }

    private fun HomeResponse.isEmpty(): Boolean =
        currentlyWatching.playbackStates.isEmpty() &&
            recentlyAdded.movies.isEmpty() &&
            recentlyAdded.tvShows.isEmpty() &&
            popular.movies.isEmpty() &&
            popular.tvShows.isEmpty()
}
