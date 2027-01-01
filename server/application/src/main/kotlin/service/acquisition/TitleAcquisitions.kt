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
import anystream.models.api.AwaitedEpisode
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.SeasonWanted
import anystream.models.api.ShowWanted
import anystream.models.api.TitleAcquisition
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedCount
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/** Those that aren't monitored only count when there's no other version. */
private val STATE_ORDER = compareBy<WantedState> { it == WantedState.NOT_MONITORED }.thenBy { it }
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

    /**
     * @param canManage whether the user can open the download, and sees more than the state and the date of what is wanted.
     * @param awaited only for shows.
     */
    suspend fun addTo(
        page: MediaLookupResponse,
        access: ContentAccess,
        canManage: Boolean,
        awaited: AwaitedEpisode? = null,
    ): MediaLookupResponse {
        val ids = when (page) {
            is MovieResponse -> listOf(page.movie.id)
            is TvShowResponse -> listOf(page.tvShow.id)
            is SeasonResponse -> page.episodes.map { it.id }
            is EpisodeResponse -> listOf(page.episode.id)
        }
        val (wanted, found) = try {
            findWanted(page, access, canManage) to queue.findForTitles(ids, access, canManage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The page is of use without it.
            logger.warn("Couldn't find the downloads of a title", e)
            return if (page is TvShowResponse) page.with(null, null, awaited) else page
        }
        if (found.isEmpty() && wanted.isNothing && awaited == null) return page
        return when (page) {
            is MovieResponse -> page.with(found[page.movie.id], wanted.title)
            is TvShowResponse -> page.with(found[page.tvShow.id], wanted.show, awaited)
            is SeasonResponse -> page.with(found, wanted.season)
            is EpisodeResponse -> page.with(found[page.episode.id], wanted.title)
        }
    }

    /** Only what fits to the page is set. */
    private class Wanted(
        val title: WantedStatus? = null,
        val season: SeasonWanted? = null,
        val show: ShowWanted? = null,
    ) {
        val isNothing: Boolean get() = title == null && season == null && show == null
    }

    private suspend fun findWanted(
        page: MediaLookupResponse,
        access: ContentAccess,
        canManage: Boolean,
    ): Wanted =
        when (page) {
            is MovieResponse -> Wanted(title = findStatuses(page.movie.id, listOf(page.movie.id), access, canManage)[page.movie.id])
            is TvShowResponse -> Wanted(show = findShow(page.tvShow.id, access))
            is SeasonResponse -> Wanted(season = findSeason(page.show.id, page.episodes.map { it.id }, access, canManage))
            is EpisodeResponse -> Wanted(title = findStatuses(page.show.id, listOf(page.episode.id), access, canManage)[page.episode.id])
        }

    private suspend fun findShow(
        id: MetadataId,
        access: ContentAccess,
    ): ShowWanted? {
        val versions = wantedDao.find(id, access)?.versions ?: return null
        val counts = statuses
            .findEpisodeStates(versions, access)
            .entries
            .groupBy({ it.key.metadataId }, { it.value })
            .map { (_, states) -> states.minWith(STATE_ORDER) }
            .groupingBy { it }
            .eachCount()
            .toSortedMap()
        return ShowWanted(
            counts = counts.map { (state, count) -> WantedCount(state, count) },
            nextAirDate = statuses.findNextAirDate(versions),
        )
    }

    private suspend fun findSeason(
        showId: MetadataId,
        episodeIds: List<MetadataId>,
        access: ContentAccess,
        canManage: Boolean,
    ): SeasonWanted? {
        val episodes = findStatuses(showId, episodeIds, access, canManage)
        if (episodes.isEmpty()) return null
        return SeasonWanted(
            episodes = episodes,
            isMonitored = episodes.values
                .map { it.state != WantedState.NOT_MONITORED }
                .distinct()
                .singleOrNull(),
            // Only for those who can download them again.
            goneCount = if (canManage) episodes.values.count { it.state == WantedState.FILE_GONE } else 0,
        )
    }

    /** Of several versions the most important one. Without items that aren't wanted in any library that the user can see. */
    private suspend fun findStatuses(
        titleId: MetadataId,
        itemIds: List<MetadataId>,
        access: ContentAccess,
        canManage: Boolean,
    ): Map<MetadataId, WantedStatus> {
        val versions = wantedDao.find(titleId, access)?.versions ?: return emptyMap()
        val keys = itemIds.flatMap { id -> versions.map { WantedKey(it.id, id) } }
        return statuses
            .find(keys, access)
            .entries
            .groupBy({ it.key.metadataId }, { it.value })
            .mapValues { (_, found) ->
                val status = found.minWith(STATUS_ORDER)
                if (canManage) {
                    status
                } else {
                    WantedStatus(
                        state = status.state,
                        availableAt = status.availableAt,
                        basis = status.basis,
                        wasSearched = status.wasSearched,
                        isSearchPaused = status.isSearchPaused,
                    )
                }
            }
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
    averageRating = averageRating,
    hasLogo = hasLogo,
    collections = collections,
    acquisition = acquisition,
    wanted = wanted,
)

private fun TvShowResponse.with(
    acquisition: TitleAcquisition?,
    wanted: ShowWanted?,
    awaited: AwaitedEpisode?,
) = TvShowResponse(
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
    averageRating = averageRating,
    hasLogo = hasLogo,
    collections = collections,
    isFollowing = isFollowing,
    nextAirDate = nextAirDate,
    orderSources = orderSources,
    acquisition = acquisition,
    wanted = wanted,
    awaited = awaited,
)

private fun SeasonResponse.with(
    acquisitions: Map<MetadataId, TitleAcquisition>,
    wanted: SeasonWanted?,
) = SeasonResponse(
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
    wanted = wanted,
    libraryId = libraryId,
)

private fun EpisodeResponse.with(
    acquisition: TitleAcquisition?,
    wanted: WantedStatus?,
) = EpisodeResponse(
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
    wanted = wanted,
    libraryId = libraryId,
)
