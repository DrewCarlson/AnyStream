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
package anystream.presentation.media

import androidx.compose.runtime.Composable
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
import anystream.client.util.CommandAction
import anystream.client.util.CommandFeedback
import anystream.client.util.commandFeedback
import anystream.client.util.previewFeedback
import anystream.models.Descriptor
import anystream.models.Episode
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RefreshDepth
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.core.Presenter
import anystream.presentation.model.MenuOptionModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

data class MediaScreenProps(
    val mediaId: MetadataId,
)

@SingleIn(AppScope::class)
@Inject
class MediaScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<MediaScreenProps, MediaScreenModel> {
    private sealed class DataState {
        data object Loading : DataState()

        data class Loaded(
            val response: MediaLookupResponse,
        ) : DataState()

        data object LoadingFailed : DataState()
    }

    @Composable
    override fun model(props: MediaScreenProps): MediaScreenModel {
        var retryTick by remember { mutableIntStateOf(0) }
        val onRetry = remember { { retryTick += 1 } }
        // Changing title or retrying starts over from Loading.
        return key(props.mediaId, retryTick) { produceMediaState(props.mediaId, onRetry) }
    }

    @Composable
    private fun produceMediaState(
        mediaId: MetadataId,
        onRetry: () -> Unit,
    ): MediaScreenModel {
        val state by produceState<DataState>(DataState.Loading) {
            value = try {
                val response = client.library.lookupMedia(mediaId)
                DataState.Loaded(response)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                DataState.LoadingFailed
            }
        }

        return when (val state = state) {
            is DataState.Loaded -> produceLoadedState(state.response)
            DataState.Loading -> MediaScreenModel.Loading
            DataState.LoadingFailed -> MediaScreenModel.LoadingFailed(onRetry)
        }
    }

    @Composable
    fun produceLoadedState(response: MediaLookupResponse): MediaScreenModel.Loaded {
        val scope = rememberCoroutineScope()
        val permissions by remember { client.user.permissions.filterNotNull() }
            .collectAsState(emptySet())
        val hasManagePermission = remember(permissions) {
            client.user.hasPermission(Permission.ManageCollection)
        }
        var feedback by remember { mutableStateOf<CommandFeedback?>(null) }
        val menuOptions = if (hasManagePermission) {
            produceViewMenuOptions() + produceManageMenuOptions(response, client, scope) { feedback = it }
        } else {
            produceViewMenuOptions()
        }
        val neighbors = if (response is EpisodeResponse) produceNeighbors(response) else null
        return MediaScreenModel.Loaded(
            response = response,
            menuOptions = menuOptions,
            play = producePlayModel(response),
            seasons = remember(response) { (response as? TvShowResponse)?.seasons.orEmpty().inViewingOrder() },
            episodes = remember(response) { (response as? SeasonResponse)?.toEpisodeModels().orEmpty() },
            previousEpisode = neighbors?.previous,
            nextEpisode = neighbors?.next,
            feedback = feedback,
            onFeedbackShown = { feedback = null },
        )
    }

    @Composable
    private fun producePlayModel(response: MediaLookupResponse): PlayModel =
        when (response) {
            is MovieResponse -> remember(response) { response.findPlayTarget().toPlayModel() }
            is EpisodeResponse -> remember(response) { response.findPlayTarget().toPlayModel() }
            is SeasonResponse -> remember(response) { response.findPlayTarget().toPlayModel() }
            is TvShowResponse -> produceShowPlayModel(response)
        }

    @Composable
    private fun produceShowPlayModel(show: TvShowResponse): PlayModel {
        var retryTick by remember { mutableIntStateOf(0) }
        return key(retryTick) {
            val model by produceState<PlayModel>(PlayModel.Loading) {
                value = try {
                    findPlayTarget(show).toPlayModel()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    PlayModel.LoadingFailed(onRetry = { retryTick += 1 })
                }
            }
            model
        }
    }

    private fun PlayTarget?.toPlayModel(): PlayModel = this?.toModel() ?: PlayModel.Unavailable

    /** A show has neither positions nor files, they come from the season watched last or the first one with a file. */
    private suspend fun findPlayTarget(show: TvShowResponse): PlayTarget? {
        if (show.seasons.isEmpty()) return null
        val watchedSeasonId = client.library
            .getHomeWatching()
            .tvShows.values
            .firstOrNull { (_, watchedShow) -> watchedShow.id == show.tvShow.id }
            ?.let { (episode, _) -> episode.seasonId }
        val seasonIds = listOfNotNull(watchedSeasonId) + show.seasons.inViewingOrder().map { it.id }
        return seasonIds.distinct().firstNotNullOfOrNull { lookupSeason(it).findPlayTarget() }
    }

    private suspend fun lookupSeason(seasonId: MetadataId): SeasonResponse = client.library.lookupMedia(seasonId) as SeasonResponse

    private data class Neighbors(
        val previous: Episode?,
        val next: Episode?,
    )

    @Composable
    private fun produceNeighbors(response: EpisodeResponse): Neighbors? {
        val neighbors by produceState<Neighbors?>(null) {
            value = try {
                findNeighbors(response)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The page is complete without them.
                null
            }
        }
        return neighbors
    }

    private suspend fun findNeighbors(response: EpisodeResponse): Neighbors {
        val episode = response.episode
        val season = lookupSeason(episode.seasonId)
        val previous = season.episodeBefore(episode)
        val next = season.episodeAfter(episode)
        if (previous != null && next != null) return Neighbors(previous, next)

        val seasons = (client.library.lookupMedia(response.show.id) as TvShowResponse).seasons
        return Neighbors(
            previous = previous ?: seasons.seasonBefore(episode.seasonNumber)?.let { lookupSeason(it.id).lastEpisode() },
            next = next ?: seasons.seasonAfter(episode.seasonNumber)?.let { lookupSeason(it.id).firstEpisode() },
        )
    }

    @Composable
    fun produceViewMenuOptions(): List<MenuOptionModel> {
        return emptyList()
    }

    @Composable
    fun produceManageMenuOptions(
        response: MediaLookupResponse,
        client: AnyStreamClient,
        scope: CoroutineScope,
        onFeedback: (CommandFeedback) -> Unit,
    ): List<MenuOptionModel> {
        return listOfNotNull(
            refreshMenuOption(response, client, scope, onFeedback),
            MenuOptionModel(
                label = "Generate Preview",
                onClick = {
                    scope.launch {
                        val videos = response.mediaLinks.filter { it.descriptor == Descriptor.VIDEO }
                        val started = videos.count { link ->
                            try {
                                client.library.generatePreview(link.id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                        }
                        onFeedback(previewFeedback(videos.size, started))
                    }
                },
            ),
        )
    }

    /**
     * "Refresh Metadata" menu entry. Maps the loaded response to the
     * appropriate `(mediaId, mediaType, depth)` tuple for the server route:
     *
     * - Movie → `MetadataTarget.Movie`, `SELF_ONLY`.
     * - TV show → `MetadataTarget.Show`, `SELF_AND_DESCENDANTS` (refreshes
     *   the show, every season, and every episode in one pass).
     * - Season → `MetadataTarget.Season`, `SELF_AND_DESCENDANTS` (season +
     *   its episodes).
     * - Episode → translated to a season refresh, since refreshing a single
     *   episode in isolation is rarely useful and the wire provider returns
     *   the whole show tree on every fetch anyway.
     */
    private fun refreshMenuOption(
        response: MediaLookupResponse,
        client: AnyStreamClient,
        scope: CoroutineScope,
        onFeedback: (CommandFeedback) -> Unit,
    ): MenuOptionModel? {
        val (mediaId, depth) = when (response) {
            is MovieResponse -> response.movie.id to RefreshDepth.SELF_ONLY

            is TvShowResponse -> response.tvShow.id to RefreshDepth.SELF_AND_DESCENDANTS

            is SeasonResponse -> response.season.id to RefreshDepth.SELF_AND_DESCENDANTS

            // Episode → refresh the parent season instead.
            is EpisodeResponse -> response.episode.seasonId to RefreshDepth.SELF_AND_DESCENDANTS
        }
        return MenuOptionModel(
            label = "Refresh Metadata",
            onClick = {
                scope.launch {
                    val result = try {
                        commandFeedback(CommandAction.RefreshMetadata, listOf(client.library.refreshMetadata(mediaId, depth)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        commandFeedback(CommandAction.RefreshMetadata, emptyList(), failedRequests = 1)
                    }
                    onFeedback(result)
                }
            },
        )
    }
}
