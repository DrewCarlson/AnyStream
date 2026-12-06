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
package anystream.presentation.newepisodes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.NewEpisodesResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class NewEpisodesScreenProps(
    val lastLoaded: LastLoaded = LastLoaded(),
)

/** Opening the screen means that the user has seen the new episodes. */
@SingleIn(AppScope::class)
@Inject
class NewEpisodesScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<NewEpisodesScreenProps, NewEpisodesScreenModel> {
    @Composable
    override fun model(props: NewEpisodesScreenProps): NewEpisodesScreenModel {
        val scope = rememberCoroutineScope()
        var response by remember { mutableStateOf(props.lastLoaded.content as? NewEpisodesResponse) }
        var refreshes by remember { mutableIntStateOf(0) }
        var isLoading by remember { mutableStateOf(true) }
        var failure by remember { mutableStateOf<String?>(null) }
        var isChanging by remember { mutableStateOf(false) }
        var hasFailedToChange by remember { mutableStateOf(false) }

        LaunchedEffect(refreshes) {
            isLoading = true
            failure = null
            val loaded = load { failure = it }
            isLoading = false
            if (loaded == null) return@LaunchedEffect
            response = loaded
            props.lastLoaded.content = loaded
            markSeen(loaded)
        }

        fun setFollowsWatched(followsWatched: Boolean) {
            val before = response ?: return
            if (isChanging) return
            isChanging = true
            hasFailedToChange = false
            response = before.copy(followsWatched = followsWatched)
            scope.launch {
                try {
                    withContext(NonCancellable) { client.newEpisodes.setFollowsWatched(followsWatched) }
                    // Other shows are followed now.
                    refreshes += 1
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    response = before
                    hasFailedToChange = true
                } finally {
                    isChanging = false
                }
            }
        }

        return NewEpisodesScreenModel(
            episodes = response?.episodes,
            followsWatched = response?.followsWatched ?: true,
            isLoading = isLoading,
            failure = failure,
            hasFailedToChange = hasFailedToChange,
            onSetFollowsWatched = ::setFollowsWatched,
            onRetry = { refreshes += 1 },
        )
    }

    private suspend fun load(onFailure: (String) -> Unit): NewEpisodesResponse? =
        try {
            client.newEpisodes.get()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Older servers answer unknown paths with the web client.
            val isUnsupported = e is NoTransformationFoundException
            onFailure(if (isUnsupported) "This server doesn't know new episodes yet." else "Couldn't load the new episodes.")
            null
        }

    private suspend fun markSeen(response: NewEpisodesResponse) {
        val newest = response.episodes.firstOrNull { it.isNew } ?: return
        try {
            client.newEpisodes.markSeen(newest.arrivedAt)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // They stay new until the next time.
        }
    }
}
