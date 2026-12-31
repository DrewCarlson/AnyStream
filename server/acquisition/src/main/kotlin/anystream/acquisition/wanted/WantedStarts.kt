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
package anystream.acquisition.wanted

import anystream.acquisition.automation.AutomationState
import anystream.acquisition.automation.DownloadPlaces
import anystream.acquisition.automation.GENERAL_OBSTACLES
import anystream.acquisition.automation.StartCost
import anystream.acquisition.decision.grading
import anystream.acquisition.search.LocatedRelease
import anystream.acquisition.search.ReleaseStarter
import anystream.acquisition.search.SearchedRelease
import anystream.acquisition.search.ShowCheck
import anystream.acquisition.search.StartRequest
import anystream.acquisition.search.StartResult
import anystream.acquisition.search.brings
import anystream.acquisition.search.isPack
import anystream.db.AutomationStateDao
import anystream.db.OLD_START_POINTS_MAX
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.ReleaseProviderId
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** A movie or episode counts as new for that long after its release. */
internal val NEW_FOR = 30.days
private const val BAD_ATTEMPTS_UNTIL_SUGGESTIONS = 10
private val BAD_ATTEMPT_AGE = 30.days

/** For what nobody knows the end of, like a full disk. */
internal val RETRY_WAIT = 10.minutes
internal val NOT_LOADED_WAIT = 1.hours

/** For old episodes and better files of one show, so that others have a place as well. */
private const val OLD_DOWNLOADS_OF_SHOW = 2

/** Only the release itself is gone or broken, the site has others. */
private val LOST_PROBLEMS = setOf(ProviderProblem.NOT_FOUND, ProviderProblem.UNEXPECTED_ANSWER)

/** Downloads the best release that was found for a movie or for episodes, or keeps them for later when it can't. */
@SingleIn(ServerScope::class)
@Inject
class WantedStarts(
    private val automation: AutomationState,
    private val automationDao: AutomationStateDao,
    private val places: DownloadPlaces,
    private val starter: ReleaseStarter,
    private val showCheck: ShowCheck,
    private val stored: StoredReleases,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Whether something waits since a client didn't tell its free space. Only in memory, then it waits a little longer. */
    @Volatile
    internal var isWaitingForSpace = false

    internal suspend fun decide(
        group: WantedGroup,
        offered: OfferedReleases,
    ) {
        val found = offered.copy(offered.releases.map { stored.leaveThankedToPerson(it) })
        val obstacle = findObstacle(group, found.chosenBy)
        val show = if (group.isMovie) null else wantedDao.find(group.titleId)?.title
        when {
            obstacle == StartObstacle.NOT_MONITORED || obstacle in GENERAL_OBSTACLES -> {
                return
            }

            // Also when somebody has asked for it, as the other program would load it as well.
            obstacle != null || found.releases.any { it.has(RefusalReason.MANAGED_ELSEWHERE) } -> {
                suggest(group, found)
            }

            // Neither time nor another try tells more about them.
            found.releases.all { it.isUpToPerson } -> {
                if (!hasOthersWaiting(group, found)) suggest(group, found)
            }

            found.releases.none { it.isAccepted } -> {
                if (found.releases.any { it.has(RefusalReason.SPACE_UNKNOWN) }) isWaitingForSpace = true
                stored.save(group, found, StoredSearchPurpose.WAITING, found.findDecisionTime(found.releases.first { !it.isUpToPerson }))
            }

            // They can be of another show, or have other episodes than their numbers say. The check decides about them again.
            show != null && !showCheck.isDone(show) -> {
                storeForRetry(group, found, clock.now() + NOT_LOADED_WAIT)
            }

            found.needsPlace -> {
                val cost = findCost(group, found.chosenBy, found.releases.first { it.isAccepted })
                val started = if (hasPlaceInShow(group, cost)) places.withPlace(cost, group.titleId) { start(group, found) } else null
                if (started == null) storeForRetry(group, found)
            }

            else -> {
                start(group, found)
            }
        }
    }

    /** What a person asked for needs no permission. */
    internal suspend fun findObstacle(
        group: WantedGroup,
        chosenBy: ChosenBy,
    ): StartObstacle? {
        if (chosenBy == ChosenBy.SEARCH_NOW) return null
        val obstacles = automation.openRound()
        return group.items.firstNotNullOfOrNull { item ->
            val reason = addSuggestReason(item)
            obstacles.find(group.version, if (reason == null) item else item.copy(suggestsBecause = reason))
        }
    }

    /** Stores why it's only suggested from now on, null when there is no new reason. An item gets only one. */
    internal suspend fun addSuggestReason(item: WantedItemRow): SuggestReason? {
        val reason = findNewSuggestReason(item) ?: return null
        itemDao.update(item.versionId, item.metadataId) { it.copy(suggestsBecause = reason) }
        return reason
    }

    /** From what was stored about the downloads, so nothing is forgotten when the server stops at the wrong moment. */
    private suspend fun findNewSuggestReason(item: WantedItemRow): SuggestReason? {
        val oldest = clock.now() - BAD_ATTEMPT_AGE
        return when {
            item.suggestsBecause != null -> {
                null
            }

            automationDao.hasCancelled(item, item.attemptsResetAt) -> {
                SuggestReason.CANCELLED
            }

            automationDao.countBadAttempts(item, maxOf(oldest, item.attemptsResetAt ?: oldest)) >= BAD_ATTEMPTS_UNTIL_SUGGESTIONS -> {
                SuggestReason.TOO_MANY_ATTEMPTS
            }

            else -> {
                null
            }
        }
    }

    /**
     * What a person has asked for only waits for a place.
     *
     * @param release null as long as nobody knows which one starts.
     */
    private fun findCost(
        group: WantedGroup,
        chosenBy: ChosenBy,
        release: SearchedRelease? = null,
    ): StartCost {
        // For a movie, only the state of its file counts.
        val replacesFiles = !group.isMovie && release?.replacesFiles == true
        val isWhole = group.isMovie || release?.isPack == true
        val episodeCount = release?.brings?.size ?: group.items.size
        return StartCost(
            isOld = chosenBy == ChosenBy.SERVER && (replacesFiles || group.items.all(::isOld)),
            points = if (isWhole) OLD_START_POINTS_MAX else episodeCount.coerceIn(1, OLD_START_POINTS_MAX),
        )
    }

    /** Whether one of the stored releases of the [group] could start now. */
    internal suspend fun hasPlace(
        group: WantedGroup,
        chosenBy: ChosenBy,
    ): Boolean {
        val cost = findCost(group, chosenBy)
        return places.isFree(cost, group.titleId) && hasPlaceInShow(group, cost)
    }

    /** Whether an old episode or a better file can start, as only a few of the same show do at once. Movies always can. */
    internal suspend fun hasPlaceInShow(showId: MetadataId): Boolean =
        automationDao.countOldDownloads(showId, clock.now() - NEW_FOR) < OLD_DOWNLOADS_OF_SHOW

    private suspend fun hasPlaceInShow(
        group: WantedGroup,
        cost: StartCost,
    ): Boolean = group.isMovie || !cost.isOld || hasPlaceInShow(group.titleId)

    /** Better files can wait as well. */
    internal fun isOld(item: WantedItemRow): Boolean {
        // Somebody waits for it.
        if (item.isRequested && item.fileState == WantedFileState.NONE) return false
        val availableAt = item.availableAt ?: return true
        return item.fileState != WantedFileState.NONE || availableAt < clock.now() - NEW_FOR
    }

    private suspend fun start(
        group: WantedGroup,
        found: OfferedReleases,
    ) {
        var left = found.releases
        val brokenSites = mutableSetOf<ReleaseProviderId>()
        val isRequested = found.chosenBy == ChosenBy.SERVER && group.items.any { it.isRequested }
        while (true) {
            // One that waits for something isn't started, but can be the next one.
            val release = left.find { release -> release.isAccepted && release.locations.none { it.providerId in brokenSites } } ?: break
            val thankedBefore = stored.findThanked(release)
            val result = starter.start(
                StartRequest(
                    release = release,
                    others = left - release,
                    target = group.target,
                    chosenBy = found.chosenBy,
                    start = if (isRequested) AcquisitionStart.REQUEST else found.start,
                    userId = found.userId,
                    storedSearchId = group.ownStoredId,
                    searchedAt = found.searchedAt,
                ),
            )
            when (result) {
                is StartResult.Started -> {
                    logger.info("The download {} was started for the title {}", result.id, group.titleId)
                    stored.reportChange(group.titleId)
                    // Nothing else is needed for them. What was stored stays for the other episodes.
                    if (!group.isMovie) {
                        stored.leave(group.version, stored.findItems(group.version, release.brings).filter { it.storedSearchId != null })
                    }
                    return
                }

                is StartResult.Obstacle -> {
                    if (result.obstacle != StartObstacle.NOT_MONITORED && result.obstacle !in GENERAL_OBSTACLES) {
                        suggest(group, found.copy(left))
                    }
                    return
                }

                // Only what a person picks can have it.
                is StartResult.NotWanted -> {
                    return
                }

                is StartResult.Refused -> {
                    if (result.release.isGood && result.release.isUpToPerson) {
                        left = left.map { if (it === release) result.release else it }
                        continue
                    }
                    // Something has changed meanwhile, which speaks against the others as well.
                    if (result.release.isGood) {
                        if (result.release.has(RefusalReason.SPACE_UNKNOWN)) isWaitingForSpace = true
                        return storeForRetry(group, found.copy(left))
                    }
                    left = left - release
                }

                // The server can't tell which one is wanted.
                is StartResult.SeveralFiles -> {
                    return stored.save(group, found.copy(listOf(release) + (left - release)), StoredSearchPurpose.SUGGESTED)
                }

                is StartResult.NotLoaded -> {
                    val thanked = stored.findThanked(release)
                    val isLost = result.problem in LOST_PROBLEMS
                    val isFinal = isLost || result.problem == ProviderProblem.THANKS_NEEDED
                    // Those that were asked, as they could get thanks for one release after the other otherwise.
                    if (!isFinal) brokenSites += (release.locations - thankedBefore.toSet()).map { it.providerId }
                    left = when {
                        isLost && thanked.isEmpty() -> {
                            left - release
                        }

                        // Another try gives the same or posts more thanks. Also when it's gone, as it could be found again.
                        isFinal || thanked.size == release.locations.size -> {
                            left.map { if (it === release) it.leaveToPerson(thanked) else it }
                        }

                        else -> {
                            left
                        }
                    }
                }
            }
        }
        when {
            left.all { it.isUpToPerson } && hasOthersWaiting(group, found) -> return
            left.isEmpty() -> stored.forget(group)
            left.all { it.isUpToPerson } -> suggest(group, found.copy(left))
            else -> storeForRetry(group, found.copy(left), clock.now() + NOT_LOADED_WAIT)
        }
    }

    /** With only the sites that a person can still get it from. The others don't have it anymore. */
    private fun SearchedRelease.leaveToPerson(thanked: List<LocatedRelease>): SearchedRelease =
        withRefusals(
            refusals = refusals + Refusal(RefusalReason.THANKS_NEEDED),
            locations = locations.filter { it.rules.needsThanks || it in thanked }.ifEmpty { locations },
        )

    /** Whether releases of an earlier search still have their turn, which this one can have missed as their site is paused. */
    private suspend fun hasOthersWaiting(
        group: WantedGroup,
        found: OfferedReleases,
    ): Boolean =
        group.items.mapNotNull { it.storedSearchId }.distinct().mapNotNull { stored.find(it) }.any {
            it.purpose == StoredSearchPurpose.WAITING && it.isFresh(clock.now()) && it.searchedAt < found.searchedAt
        }

    internal suspend fun suggest(
        group: WantedGroup,
        found: OfferedReleases,
    ) = stored.save(group, found.suggestion?.takeIf { it.releases.isNotEmpty() } ?: found, StoredSearchPurpose.SUGGESTED)

    private suspend fun storeForRetry(
        group: WantedGroup,
        found: OfferedReleases,
        decideAt: Instant = clock.now() + RETRY_WAIT,
    ) = stored.save(group, found, StoredSearchPurpose.WAITING, decideAt)

    private fun OfferedReleases.findDecisionTime(release: SearchedRelease): Instant {
        val retryAt = clock.now() + RETRY_WAIT
        val times = release.refusals.map {
            when (it.reason) {
                RefusalReason.WAITING_FOR_BETTER -> foundAt + profile.grading.waitTime
                RefusalReason.WAITING_FOR_PROTOCOL -> foundAt + profile.protocolWaitMinutes.minutes
                else -> retryAt
            }
        }
        return times.max().takeIf { it > clock.now() } ?: retryAt
    }
}
