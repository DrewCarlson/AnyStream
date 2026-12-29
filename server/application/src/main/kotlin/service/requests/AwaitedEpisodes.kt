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
package anystream.service.requests

import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.wanted.WantedStatuses
import anystream.data.MetadataDbQueries
import anystream.data.NextUnseen
import anystream.db.MediaRequestDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.Episode
import anystream.models.MetadataId
import anystream.models.OtherReleaseState
import anystream.models.RequestState
import anystream.models.StartObstacle
import anystream.models.UserId
import anystream.models.WantedState
import anystream.models.api.AwaitedEpisode
import anystream.models.api.AwaitedState
import anystream.models.api.TitleAcquisition
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/** These don't bring a file, or have brought it already. */
private val NOT_EXPECTED = setOf(WantedState.NOT_MONITORED, WantedState.MANAGED_ELSEWHERE, WantedState.FILE_GONE, WantedState.FILE_UNCLEAR)

/** Finds the episode that a user wants to see next, also when it's only on its way. */
@SingleIn(ServerScope::class)
@Inject
class AwaitedEpisodes(
    private val queries: MetadataDbQueries,
    private val requestDao: MediaRequestDao,
    private val requests: RequestStatuses,
    private val wantedDao: WantedTitleDao,
    private val wanted: WantedStatuses,
    private val queue: AcquisitionQueue,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * @param showId of a show that the user can see.
     * @return null when the user has seen everything, or nothing comes of a show that they have never watched.
     */
    suspend fun find(
        showId: MetadataId,
        userId: UserId,
        access: ContentAccess,
        canManage: Boolean,
    ): AwaitedEpisode? =
        try {
            var own: List<RequestSituation>? = null

            suspend fun findOwn() = own ?: findRequests(showId, userId, access).also { own = it }
            queries
                .findNextUnseen(userId, access, showId) { episodes -> findExpected(showId, episodes, findOwn(), access, canManage) }
                ?.let { next ->
                    if (next.mediaLinkId == null) {
                        describe(showId, next, findOwn(), access, canManage)
                    } else {
                        AwaitedEpisode(next.episode, next.mediaLinkId)
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The page is of use without it.
            logger.warn("Couldn't find the next episode of a show", e)
            null
        }

    private suspend fun findRequests(
        showId: MetadataId,
        userId: UserId,
        access: ContentAccess,
    ): List<RequestSituation> = requests.load(requestDao.findActive(listOf(showId)).filter { it.userId == userId }, access)

    /** What the user has requested. Without a request, everything that is downloaded or looked for. */
    private suspend fun findExpected(
        showId: MetadataId,
        episodes: List<Episode>,
        own: List<RequestSituation>,
        access: ContentAccess,
        canManage: Boolean,
    ): Set<MetadataId> {
        if (own.isNotEmpty()) return own.flatMap { it.items }.map { it.id }.toSet()
        val versions = wantedDao.find(showId, access)?.versions.orEmpty()
        val states = if (versions.isEmpty()) emptyMap() else wanted.findEpisodeStates(versions, access)
        val lookedFor = states.filterValues { it !in NOT_EXPECTED }.keys.map { it.metadataId }
        return lookedFor.toSet() + queue.findForTitles(episodes.map { it.id }, access, canManage).keys
    }

    private suspend fun describe(
        showId: MetadataId,
        next: NextUnseen,
        own: List<RequestSituation>,
        access: ContentAccess,
        canManage: Boolean,
    ): AwaitedEpisode {
        val id = next.episode.id
        val acquisition = queue.findForTitles(listOf(id), access, canManage)[id]
        val request = own
            .filter { situation -> situation.items.any { it.id == id } }
            .minByOrNull { it.request.state == RequestState.OPEN }
        val status = findStatus(showId, id, access)
        return AwaitedEpisode(
            episode = next.episode,
            state = when {
                acquisition != null -> acquisition.toAwaitedState()
                request != null -> request.findState(id, status)
                else -> status.toAwaitedState()
            },
            acquisition = acquisition,
            availableAt = status?.availableAt ?: request?.items?.find { it.id == id }?.availableAt,
        )
    }

    /** Of several versions the one that is the most likely to bring it. */
    private suspend fun findStatus(
        showId: MetadataId,
        id: MetadataId,
        access: ContentAccess,
    ): WantedStatus? {
        val versions = wantedDao.find(showId, access)?.versions.orEmpty()
        if (versions.isEmpty()) return null
        return wanted.find(versions.map { WantedKey(it.id, id) }, access).values.minByOrNull { it.toAwaitedState().chance }
    }
}

private fun TitleAcquisition.toAwaitedState(): AwaitedState {
    val isStuck = state == AcquisitionState.NEEDS_ATTENTION || state == AcquisitionState.FAILED || isSuperseded
    return when {
        otherRelease == OtherReleaseState.SEARCHING -> AwaitedState.SEARCHING
        isStuck -> AwaitedState.PROBLEM
        else -> AwaitedState.LOADING
    }
}

private fun RequestSituation.findState(
    id: MetadataId,
    status: WantedStatus?,
): AwaitedState {
    val item = items.first { it.id == id }
    val isReleased = item.availableAt?.let { it <= now } == true
    return when {
        request.state == RequestState.OPEN -> AwaitedState.WAITING_FOR_APPROVAL

        wasJustImported(setOf(id)) -> AwaitedState.LOADING

        // It was chosen by hand, and is about to be added.
        !isGranted && request.state == RequestState.STARTING -> AwaitedState.LOADING

        !isGranted -> status.toAwaitedState()

        !isReleased -> AwaitedState.NOT_RELEASED

        request.issue?.needsPerson == true -> AwaitedState.PROBLEM

        arePaused -> AwaitedState.PAUSED

        wereSearched(listOf(item)) -> AwaitedState.NOT_FOUND_YET

        else -> AwaitedState.SEARCHING
    }
}

private fun WantedStatus?.toAwaitedState(): AwaitedState =
    when (this?.state) {
        null, in NOT_EXPECTED -> {
            AwaitedState.NOT_WANTED
        }

        WantedState.NO_DATE, WantedState.NOT_RELEASED -> {
            AwaitedState.NOT_RELEASED
        }

        WantedState.NEEDS_ATTENTION, WantedState.SUGGESTED -> {
            AwaitedState.PROBLEM
        }

        WantedState.WAITING -> {
            AwaitedState.SEARCHING
        }

        WantedState.MISSING -> {
            when {
                obstacle == StartObstacle.PAUSED -> AwaitedState.PAUSED
                obstacle != null || suggestsBecause != null -> AwaitedState.PROBLEM
                lastSearchAt == null || isSearching || isUnanswered -> AwaitedState.SEARCHING
                else -> AwaitedState.NOT_FOUND_YET
            }
        }

        // The library shows a new file a moment later.
        else -> {
            AwaitedState.LOADING
        }
    }

private val AwaitedState.chance: Int
    get() = when (this) {
        AwaitedState.LOADING -> 0
        AwaitedState.SEARCHING -> 1
        AwaitedState.NOT_FOUND_YET -> 2
        AwaitedState.PAUSED -> 3
        AwaitedState.NOT_RELEASED -> 4
        AwaitedState.PROBLEM -> 5
        AwaitedState.WAITING_FOR_APPROVAL, AwaitedState.NOT_WANTED -> 6
    }
