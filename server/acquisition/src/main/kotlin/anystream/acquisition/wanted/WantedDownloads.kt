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
import anystream.acquisition.automation.GENERAL_OBSTACLES
import anystream.acquisition.search.JudgingRound
import anystream.acquisition.search.LocatedRelease
import anystream.acquisition.search.ReleaseJudge
import anystream.acquisition.search.ReleaseJudges
import anystream.acquisition.search.SearchedRelease
import anystream.acquisition.tracking.Requester
import anystream.db.StoredReleaseDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.MetadataId
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchRow
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionInfo
import anystream.models.api.FoundRelease
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharedFlow
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

internal val STORED_FOR = 14.days

/** Between two questions to a client that something waits for. */
private val CLIENT_WAIT = 1.minutes

/** Later ones come from a wrong clock. */
private val MAX_DECISION_WAIT = 31.days
private val SUGGESTING_OBSTACLES = setOf(StartObstacle.SUGGESTS_ONLY, StartObstacle.MANAGED_ELSEWHERE)

/** What becomes of good releases of wanted movies and episodes: a download, a suggestion, or they wait. */
@SingleIn(ServerScope::class)
@Inject
class WantedDownloads(
    private val automation: AutomationState,
    private val judges: ReleaseJudges,
    private val judge: WantedJudge,
    private val stored: StoredReleases,
    private val starts: WantedStarts,
    private val episodes: EpisodeOffers,
    private val suggestions: WantedSuggestions,
    private val storedDao: StoredReleaseDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** The movies and shows whose stored releases have changed. */
    val changes: SharedFlow<MetadataId> get() = stored.changes

    /** See [WantedStarts.hasPlaceInShow]. */
    internal suspend fun hasPlaceInShow(showId: MetadataId): Boolean = starts.hasPlaceInShow(showId)

    /** See [WantedStarts.isOld]. */
    internal fun isOld(item: WantedItemRow): Boolean = starts.isOld(item)

    /** See [WantedSuggestions.find]. */
    suspend fun findSuggestion(
        id: ReleaseSearchId,
        requester: Requester,
    ): FoundRelease = suggestions.find(id, requester)

    /** See [WantedSuggestions.accept]. */
    suspend fun accept(
        id: ReleaseSearchId,
        requester: Requester,
        fileId: String? = null,
    ): AcquisitionInfo = suggestions.accept(id, requester, fileId)

    /** See [WantedSuggestions.reject]. */
    suspend fun reject(
        id: ReleaseSearchId,
        requester: Requester,
    ) = suggestions.reject(id, requester)

    /**
     * Starts the best release of a movie, or keeps them for later. A search without good releases counts as well, as it says that
     * those from before are gone.
     *
     * @param movie as it was when the [judge] was loaded.
     * @param releases judged by the [judge]. Only good ones are used.
     * @param isAwaited whether a person has just asked for this movie alone, which doesn't wait for a free place.
     */
    internal suspend fun offer(
        version: WantedVersionRow,
        movie: WantedItemRow,
        releases: List<SearchedRelease>,
        judge: ReleaseJudge,
        foundBy: AcquisitionStart,
        isAwaited: Boolean = false,
    ) = stored.locks.withLock(movie.metadataId) {
        val group = load(version, movie) ?: return@withLock
        // Somebody can have ended it while the sites were asked.
        val isRequested = foundBy == AcquisitionStart.PLANNED_SEARCH && movie.searchRequestedAt != null &&
            group.items.single().searchRequestedAt != null
        val now = clock.now()
        val present = group.stored
        val good = releases.filter { it.isGood }
        if (good.isEmpty()) {
            val isOver = foundBy == AcquisitionStart.PLANNED_SEARCH && present?.hasWaitedTooLong(now) == true
            // While everything is stopped, nothing is decided for the server.
            if (isOver && (isRequested || automation.findGeneralObstacle() == null)) stored.forget(group)
            return@withLock
        }

        suspend fun addPresent(search: ReleaseSearchRow): List<SearchedRelease> =
            judge.judgeAll(stored.addTo(good.flatMap { it.locations }, listOf(search))).filter { it.isGood }

        val foundAt = minOf(present?.findStart(judge.profile) ?: now, now)
        val isNew = foundBy == AcquisitionStart.FEED
        val added = present?.takeIf { isNew && it.isFresh(now) }
        // What a person asked for stays that way when a newer release appears.
        val requested = added?.takeIf { it.chosenBy == ChosenBy.SEARCH_NOW }
        val oldSuggestion = present?.takeIf { isNew && added == null && it.purpose == StoredSearchPurpose.SUGGESTED }
        val found = OfferedReleases(
            releases = if (added == null) good else addPresent(added),
            profile = judge.profile,
            chosenBy = if (isRequested || requested != null) ChosenBy.SEARCH_NOW else ChosenBy.SERVER,
            start = foundBy,
            userId = if (isRequested) movie.searchRequestedBy else requested?.userId,
            searchedAt = added?.searchedAt ?: now,
            foundAt = foundAt,
            needsPlace = !(isRequested && isAwaited),
            suggestion = oldSuggestion?.let {
                OfferedReleases(
                    releases = addPresent(it),
                    profile = judge.profile,
                    chosenBy = ChosenBy.SERVER,
                    start = foundBy,
                    userId = null,
                    searchedAt = it.searchedAt,
                    foundAt = foundAt,
                )
            },
        )
        starts.decide(group, found)
    }

    private suspend fun load(
        version: WantedVersionRow,
        movie: WantedItemRow,
    ): WantedGroup? {
        val presentVersion = wantedDao.findVersion(version.id) ?: return null
        val present = itemDao.find(version.id, movie.metadataId) ?: return null
        return WantedGroup(presentVersion, listOf(present), present.storedSearchId?.let { stored.find(it) })
    }

    /**
     * Like [offer] for episodes. What was found is divided into downloads, and each of them is started, suggested or waits.
     *
     * @param items all that are looked for, as they were before the sites were asked.
     */
    internal suspend fun offerEpisodes(
        version: WantedVersionRow,
        items: List<WantedItemRow>,
        locations: List<LocatedRelease>,
        foundBy: AcquisitionStart,
        isAwaited: Boolean = false,
        round: JudgingRound? = null,
    ): OfferedEpisodes =
        stored.locks.withLock(version.metadataId) {
            val offered = wantedDao.findVersion(version.id)?.let { present ->
                if (foundBy == AcquisitionStart.FEED) {
                    episodes.offerNew(present, items, locations, round)
                } else {
                    episodes.offerSearched(present, items, locations, isAwaited, round)
                }
            }
            offered ?: OfferedEpisodes(emptyList(), emptySet())
        }

    /** When to ask the clients again that didn't answer, null when nothing waits for them. */
    internal fun findNextCheck(): Instant? = if (starts.isWaitingForSpace) clock.now() + CLIENT_WAIT else null

    /** Whether the clients answer again that something has waited for. */
    private suspend fun areClientsBack(): Boolean {
        if (!starts.isWaitingForSpace || !judges.isFreeSpaceKnown()) return false
        starts.isWaitingForSpace = false
        return true
    }

    /** Decides again about releases that have waited long enough. The planner calls it, also after a download has ended. */
    suspend fun run() {
        val now = clock.now()
        val hasObstacle = automation.findGeneralObstacle() != null
        val obstacles = automation.openRound()
        val due = storedDao
            .findDue(if (areClientsBack()) now + RETRY_WAIT else now)
            .filter { !hasObstacle || it.chosenBy == ChosenBy.SEARCH_NOW }
            .mapNotNull { search -> stored.findGroup(search.id)?.let { search to it } }
            .filter { (search, group) -> search.chosenBy == ChosenBy.SEARCH_NOW || group.items.any { !obstacles.isOff(group, it) } }
            .sortedWith(compareBy({ (search, _) -> search.chosenBy != ChosenBy.SEARCH_NOW }, { (_, group) -> group.items.all(::isOld) }))
        if (due.isEmpty()) return
        val round = judges.openRound()
        for ((search, group) in due) {
            // Its releases would only get older while there is no room.
            val chosenBy = search.chosenBy ?: ChosenBy.SERVER
            val canStart = chosenBy == ChosenBy.SEARCH_NOW || group.items.any { it.suggestsBecause == null }
            if (canStart && !starts.hasPlace(group, chosenBy)) continue
            handle(search) { stored.locks.withLock(search.metadataId) { decideAgain(search.id, round) } }
        }
    }

    /** Nothing is decided for what isn't requested while automatic downloads are off. */
    private fun AutomationState.ObstacleRound.isOff(
        group: WantedGroup,
        item: WantedItemRow,
    ): Boolean = find(group.version, item) == StartObstacle.OFF

    /** After something was found out about the show that they have waited for. */
    suspend fun decideSoon(showId: MetadataId) =
        stored.locks.withLock(showId) {
            storedDao
                .findAll()
                .filter { it.metadataId == showId && it.purpose == StoredSearchPurpose.WAITING }
                .forEach { storedDao.setPurpose(it.id, StoredSearchPurpose.WAITING, clock.now()) }
        }

    /** One title must not keep all others from being looked at. */
    private suspend fun handle(
        search: ReleaseSearchRow,
        action: suspend () -> Unit,
    ) {
        try {
            action()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.error("Couldn't decide about the releases of the title {}", search.metadataId, e)
            if (search.purpose == StoredSearchPurpose.WAITING) {
                storedDao.setPurpose(search.id, StoredSearchPurpose.WAITING, clock.now() + NOT_LOADED_WAIT)
            }
        }
    }

    private suspend fun decideAgain(
        id: ReleaseSearchId,
        round: JudgingRound,
    ) {
        val waiting = stored.findGroup(id) ?: return
        val search = checkNotNull(waiting.stored)
        if (search.purpose != StoredSearchPurpose.WAITING) return
        val chosenBy = search.chosenBy ?: ChosenBy.SERVER
        val now = clock.now()
        val group = (if (waiting.isMovie) checkMovie(waiting, chosenBy) else checkEpisodes(waiting, chosenBy)) ?: return
        if (!search.isFresh(now)) {
            requestSearch(group, chosenBy, search)
            // Until then the search has replaced them, unless no site could be asked.
            return stored.changePurpose(group, StoredSearchPurpose.WAITING, now + NOT_LOADED_WAIT)
        }
        val locations = stored.load(search)
        if (!group.isMovie) return decideAboutEpisodes(group, search, chosenBy, locations, round)
        val judged = judge.judge(group, chosenBy, locations, round)
        val good = judged?.groups?.singleOrNull() ?: return stored.forget(group)
        starts.decide(
            group,
            OfferedReleases(
                releases = good.releases,
                profile = judged.profile,
                chosenBy = chosenBy,
                start = AcquisitionStart.PLANNED_SEARCH,
                userId = search.userId,
                searchedAt = search.searchedAt,
                foundAt = minOf(search.foundAt ?: now, now),
            ),
        )
    }

    /**
     * Whether something still can be started for the movie. What stops the server is looked at before its file, and why it's only
     * suggested from now on is stored, so that no new search is asked for then.
     *
     * @return null when its releases don't wait anymore, or nothing can be said now.
     */
    private suspend fun checkMovie(
        group: WantedGroup,
        chosenBy: ChosenBy,
    ): WantedGroup? {
        val obstacle = starts.findObstacle(group, chosenBy)
        when {
            obstacle in GENERAL_OBSTACLES -> return null
            obstacle == StartObstacle.NOT_MONITORED -> stored.forget(group)
            obstacle != null -> stored.changePurpose(group, StoredSearchPurpose.SUGGESTED, null)
            group.items.any { it.isGivenUp } -> stored.forget(group)
            else -> return group
        }
        return null
    }

    /**
     * Some episodes can be out of the question by now, and then the releases are looked at for the others alone. As for a movie, why
     * they are only suggested from now on is stored.
     *
     * @return those that are left, null when their releases don't wait anymore.
     */
    private suspend fun checkEpisodes(
        group: WantedGroup,
        chosenBy: ChosenBy,
    ): WantedGroup? {
        val obstacles = automation.openRound()

        suspend fun findObstacle(item: WantedItemRow): StartObstacle? {
            if (chosenBy != ChosenBy.SERVER) return null
            val reason = starts.addSuggestReason(item)
            return obstacles.find(group.version, if (reason == null) item else item.copy(suggestsBecause = reason))
        }
        val found = group.items.associateWith { findObstacle(it) }
        val looked = group.items.filter { found[it] != StartObstacle.OFF }
        val (left, kept) = looked.partition { found[it] == StartObstacle.NOT_MONITORED || it.isGivenUp }
        stored.leave(group.version, left)
        if (kept.isEmpty()) return null
        val others = WantedGroup(group.version, kept, group.stored)
        if (kept.all { found[it] in SUGGESTING_OBSTACLES }) {
            stored.changePurpose(others, StoredSearchPurpose.SUGGESTED, null)
            return null
        }
        return others
    }

    /** Somebody has deleted or restored the file since. */
    private val WantedItemRow.isGivenUp: Boolean get() = fileState == WantedFileState.GONE || keepsFile

    private suspend fun decideAboutEpisodes(
        group: WantedGroup,
        search: ReleaseSearchRow,
        chosenBy: ChosenBy,
        locations: List<LocatedRelease>,
        round: JudgingRound,
    ) {
        val itemIds = group.itemIds.toSet()
        val offered = episodes.decide(
            EpisodeOffer(
                version = group.version,
                locations = locations,
                itemIds = itemIds,
                requestedIds = if (chosenBy == ChosenBy.SEARCH_NOW) itemIds else emptySet(),
                start = AcquisitionStart.PLANNED_SEARCH,
                searchedAt = search.searchedAt,
                userId = search.userId,
                round = round,
            ),
        ) ?: return
        // They would come up again and again otherwise.
        stored.leave(group.version, stored.findItems(group.version, itemIds - offered.items).filter { it.storedSearchId == search.id })
    }

    private suspend fun requestSearch(
        group: WantedGroup,
        chosenBy: ChosenBy,
        search: ReleaseSearchRow,
    ) {
        val now = clock.now()
        // Otherwise it would go on forever, always with a new time.
        val requestedAt = minOf(search.foundAt ?: search.searchedAt, now)
        for (item in group.items) {
            itemDao.update(item.versionId, item.metadataId) {
                if (chosenBy == ChosenBy.SEARCH_NOW) {
                    it.copy(
                        searchRequestedAt = it.searchRequestedAt ?: requestedAt,
                        searchRequestedBy = it.searchRequestedBy ?: search.userId,
                    )
                } else {
                    it.copy(nextSearchAt = minOf(it.nextSearchAt ?: now, now))
                }
            }
        }
    }

    /**
     * Forgets suggestions that are old or that their movie or episodes don't need anymore.
     *
     * @param titleIds null for all of them.
     */
    suspend fun check(titleIds: Set<MetadataId>? = null) {
        val now = clock.now()
        val searches = storedDao.findAll().filter { titleIds == null || it.metadataId in titleIds }
        if (searches.isEmpty()) return
        val round = judges.openRound()
        for (search in searches) {
            handle(search) { stored.locks.withLock(search.metadataId) { checkStored(search.id, now, round) } }
        }
    }

    private suspend fun checkStored(
        id: ReleaseSearchId,
        now: Instant,
        round: JudgingRound,
    ) {
        val group = stored.findGroup(id) ?: return storedDao.delete(id)
        val search = checkNotNull(group.stored)
        val foundAt = search.foundAt ?: search.searchedAt
        // The clock was wrong when it was found.
        if (foundAt > now || now - foundAt >= STORED_FOR) return stored.forget(group)
        if (search.purpose == StoredSearchPurpose.WAITING) {
            val decideAt = search.decideAt
            if (decideAt == null || decideAt > now + MAX_DECISION_WAIT) stored.changePurpose(group, StoredSearchPurpose.WAITING, now)
            // A file can have come since, and then the releases don't have to wait until they are decided about.
            if (group.items.all { it.fileState == WantedFileState.NONE }) return
        }
        checkReleases(group, search, foundAt, round)
    }

    /** The movie or episodes that no stored release is good enough for anymore lose them. They stay for the other episodes. */
    private suspend fun checkReleases(
        group: WantedGroup,
        search: ReleaseSearchRow,
        foundAt: Instant,
        round: JudgingRound,
    ) {
        val isSuggested = search.purpose != StoredSearchPurpose.WAITING
        val chosenBy = search.chosenBy ?: ChosenBy.SERVER
        val locations = stored.load(search)
        // Their site is off, which can be only for a while.
        if (locations.isEmpty()) return
        val judged = judge.judge(group, chosenBy, locations, round, ignoresMissingDates = true) ?: return stored.forget(group)
        val neededIds = judged.groups.flatMap { it.items }.toSet()
        stored.leave(group.version, group.items.filter { it.metadataId !in neededIds })
        if (!isSuggested || judged.groups.isEmpty()) return
        // The first one is what people see, others are looked at when it's their turn.
        val first = locations.first()
        val isSame = judged.groups.singleOrNull()?.releases?.any { release ->
            release.locations.any { it.providerId == first.providerId && it.match.id == first.match.id }
        }
        if (isSame == true) return
        for (part in judged.groups) {
            val found = OfferedReleases(
                releases = part.releases,
                profile = judged.profile,
                chosenBy = ChosenBy.SERVER,
                start = AcquisitionStart.PLANNED_SEARCH,
                userId = search.userId,
                searchedAt = search.searchedAt,
                foundAt = foundAt,
            )
            val items = group.items.filter { it.metadataId in part.items }
            stored.save(WantedGroup(group.version, items, search), found, StoredSearchPurpose.SUGGESTED)
        }
    }
}
