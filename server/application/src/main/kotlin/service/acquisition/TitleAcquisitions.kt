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
package anystream.service.acquisition

import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.wanted.WantedStatuses
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.WantedState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TitleAcquisition
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedStatus
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/** Those that aren't monitored only count when there's no other version. */
private val STATUS_ORDER = compareBy<WantedStatus> { it.state == WantedState.NOT_MONITORED }.thenBy { it.state }

/** Adds what is downloaded at the moment, or will be, to the pages of titles. */
@SingleIn(ServerScope::class)
@Inject
class TitleAcquisitions(
    private val queue: AcquisitionQueue,
    private val wantedDao: WantedTitleDao,
    private val statuses: WantedStatuses,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** @param canManage whether the user can open the download, and sees more than the state and the date of a wanted movie. */
    suspend fun addTo(
        page: MediaLookupResponse,
        access: ContentAccess,
        canManage: Boolean,
    ): MediaLookupResponse {
        val ids = when (page) {
            is MovieResponse -> listOf(page.movie.id)
            is TvShowResponse -> listOf(page.tvShow.id)
            is SeasonResponse -> page.episodes.map { it.id }
            is EpisodeResponse -> listOf(page.episode.id)
        }
        var wanted: WantedStatus? = null
        val found = try {
            if (page is MovieResponse) wanted = findStatus(page.movie.id, access, canManage)
            queue.findForTitles(ids, access, canManage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The page is of use without it.
            logger.warn("Couldn't find the downloads of a title", e)
            return page
        }
        if (found.isEmpty() && wanted == null) return page
        if (page is SeasonResponse) return page.with(found)
        val acquisition = found[ids.single()]
        if (page is MovieResponse) return page.with(acquisition, wanted)
        if (acquisition == null) return page
        return when (page) {
            is TvShowResponse -> page.with(acquisition)
            is EpisodeResponse -> page.with(acquisition)
        }
    }

    /** Null when it isn't wanted, in any library that the user can see. */
    private suspend fun findStatus(
        id: MetadataId,
        access: ContentAccess,
        canManage: Boolean,
    ): WantedStatus? {
        val movie = wantedDao.find(id, access) ?: return null
        val status = statuses.find(listOf(movie), access).values.minWithOrNull(STATUS_ORDER) ?: return null
        return if (canManage) status else WantedStatus(status.state, status.availableAt, status.basis)
    }
}

private fun MovieResponse.with(
    acquisition: TitleAcquisition?,
    wanted: WantedStatus?,
) = MovieResponse(
    movie = movie,
    mediaLinks = mediaLinks,
    streamEncodings = streamEncodings,
    genres = genres,
    companies = companies,
    cast = cast,
    crew = crew,
    playbackState = playbackState,
    userStates = userStates,
    extras = extras,
    libraryId = libraryId,
    inWatchlist = inWatchlist,
    bonusFiles = bonusFiles,
    filePositions = filePositions,
    personalRating = personalRating,
    collections = collections,
    acquisition = acquisition,
    wanted = wanted,
)

private fun TvShowResponse.with(acquisition: TitleAcquisition) =
    TvShowResponse(
        tvShow = tvShow,
        seasons = seasons,
        mediaLinks = mediaLinks,
        streamEncodings = streamEncodings,
        genres = genres,
        companies = companies,
        cast = cast,
        crew = crew,
        playbackState = playbackState,
        upNext = upNext,
        userStates = userStates,
        extras = extras,
        libraryId = libraryId,
        inWatchlist = inWatchlist,
        bonusFiles = bonusFiles,
        personalRating = personalRating,
        collections = collections,
        isFollowing = isFollowing,
        nextAirDate = nextAirDate,
        orderSources = orderSources,
        acquisition = acquisition,
    )

private fun SeasonResponse.with(acquisitions: Map<MetadataId, TitleAcquisition>) =
    SeasonResponse(
        show = show,
        season = season,
        episodes = episodes,
        mediaLinkMap = mediaLinkMap,
        streamEncodings = streamEncodings,
        genres = genres,
        cast = cast,
        crew = crew,
        companies = companies,
        playbackState = playbackState,
        playbackStates = playbackStates,
        watchedEpisodeIds = watchedEpisodeIds,
        upNext = upNext,
        userStates = userStates,
        orderSources = orderSources,
        acquisitions = acquisitions,
    )

private fun EpisodeResponse.with(acquisition: TitleAcquisition) =
    EpisodeResponse(
        episode = episode,
        show = show,
        mediaLinks = mediaLinks,
        streamEncodings = streamEncodings,
        cast = cast,
        crew = crew,
        genres = genres,
        companies = companies,
        playbackState = playbackState,
        previousEpisode = previousEpisode,
        nextEpisode = nextEpisode,
        previousPlayable = previousPlayable,
        nextPlayable = nextPlayable,
        fileEpisodes = fileEpisodes,
        userStates = userStates,
        filePositions = filePositions,
        acquisition = acquisition,
    )
