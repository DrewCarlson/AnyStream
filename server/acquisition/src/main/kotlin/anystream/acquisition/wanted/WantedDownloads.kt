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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.SecretStore
import anystream.acquisition.automation.AutomationState
import anystream.acquisition.automation.DownloadPlaces
import anystream.acquisition.automation.GENERAL_OBSTACLES
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.search.FOREIGN_TITLES
import anystream.acquisition.search.JudgingRound
import anystream.acquisition.search.LocatedRelease
import anystream.acquisition.search.ReleaseJudge
import anystream.acquisition.search.ReleaseJudges
import anystream.acquisition.search.ReleaseStarter
import anystream.acquisition.search.SearchedRelease
import anystream.acquisition.search.StartRequest
import anystream.acquisition.search.StartResult
import anystream.acquisition.search.merge
import anystream.acquisition.search.toLocation
import anystream.acquisition.search.toRows
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.tracking.Requester
import anystream.db.AutomationStateDao
import anystream.db.ReleaseSearchDao
import anystream.db.StoredReleaseDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.BlockedReleaseRow
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.RefusalReason
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchResultRow
import anystream.models.ReleaseSearchRow
import anystream.models.RequestPurpose
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedSearchResult
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A movie counts as new for that long after its release. */
internal val NEW_FOR = 30.days
private const val BAD_ATTEMPTS_UNTIL_SUGGESTIONS = 10
private val BAD_ATTEMPT_AGE = 30.days

/** Sites forget releases, and new ones appear. */
private val RESULT_AGE = 24.hours
internal val STORED_FOR = 14.days

/** For what nobody knows the end of, like a full disk. */
private val RETRY_WAIT = 10.minutes
private val NOT_LOADED_WAIT = 1.hours

/** Asking the sites for a release can take minutes, and nobody waits for that in front of a page. */
private val PERSON_WAIT = 10.seconds

/** Later ones come from a wrong clock. */
private val MAX_DECISION_WAIT = 31.days
private const val KEPT_RELEASES = 50

/** Only the release itself is gone or broken, the site has others. */
private val LOST_PROBLEMS = setOf(ProviderProblem.NOT_FOUND, ProviderProblem.UNEXPECTED_ANSWER)

/** What becomes of good releases of wanted movies: a download, a suggestion, or they wait. */
@SingleIn(ServerScope::class)
@Inject
class WantedDownloads(
    private val automation: AutomationState,
    private val automationDao: AutomationStateDao,
    private val storedDao: StoredReleaseDao,
    private val searchDao: ReleaseSearchDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val places: DownloadPlaces,
    private val providers: ReleaseProviders,
    private val judges: ReleaseJudges,
    private val starter: ReleaseStarter,
    private val queue: AcquisitionQueue,
    private val secrets: SecretStore,
    private val clock: Clock,
) {
    private class Movie(
        val version: WantedVersionRow,
        val item: WantedItemRow,
        /** What was stored for it, null when nothing was. */
        val stored: ReleaseSearchRow?,
    ) {
        val target = AcquisitionTarget(item.metadataId, versionId = version.id)
    }

    /** Releases that were found for a movie, and for whom. */
    private class Found(
        /** The best one first, only good ones. */
        val releases: List<SearchedRelease>,
        val profile: QualityProfile,
        val chosenBy: ChosenBy,
        val start: AcquisitionStart,
        val userId: UserId?,
        val searchedAt: Instant,
        /** When the first good release was found, for the waiting times. */
        val foundAt: Instant,
        /** False when a person has just asked for this movie alone. */
        val needsPlace: Boolean = true,
        /** The same with those of an old suggestion. They aren't fresh enough to be downloaded, but still can be the best. */
        val suggestion: Found? = null,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val locks = TitleLocks()
    private val changeFlow = MutableSharedFlow<MetadataId>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The movies whose stored releases have changed. */
    val changes: SharedFlow<MetadataId> = changeFlow.asSharedFlow()

    /**
     * Starts the best release, or keeps them for later. A search without good releases counts as well, as it says that those from
     * before are gone.
     *
     * @param item as it was when the [judge] was loaded.
     * @param releases judged by the [judge]. Only good ones are used.
     * @param isAwaited whether a person has just asked for this movie alone, which doesn't wait for a free place.
     */
    internal suspend fun offer(
        version: WantedVersionRow,
        item: WantedItemRow,
        releases: List<SearchedRelease>,
        judge: ReleaseJudge,
        foundBy: AcquisitionStart,
        isAwaited: Boolean = false,
    ) = locks.withLock(item.metadataId) {
        val movie = load(version, item) ?: return@withLock
        // Somebody can have ended it while the sites were asked.
        val isRequested = foundBy == AcquisitionStart.PLANNED_SEARCH && item.searchRequestedAt != null &&
            movie.item.searchRequestedAt != null
        val now = clock.now()
        val stored = movie.stored
        val isStoredFresh = stored != null && stored.age(now) < RESULT_AGE
        val good = releases.filter { it.isGood }
        if (good.isEmpty()) {
            // Suggestions stay, one of the sites may not have answered.
            val isOutdated = stored?.purpose == StoredSearchPurpose.WAITING && !isStoredFresh
            if (foundBy == AcquisitionStart.PLANNED_SEARCH && isOutdated) forget(movie)
            return@withLock
        }
        val addsToStored = foundBy == AcquisitionStart.FEED && stored != null && isStoredFresh
        // What a person asked for stays that way when a newer release appears.
        val wasRequested = addsToStored && stored.chosenBy == ChosenBy.SEARCH_NOW
        val profile = checkNotNull(judge.subject).profile
        val isOldSuggestion = foundBy == AcquisitionStart.FEED && !addsToStored && stored?.purpose == StoredSearchPurpose.SUGGESTED
        val suggestion = if (!isOldSuggestion) {
            null
        } else {
            Found(
                releases = judge.addStored(good, stored),
                profile = profile,
                chosenBy = ChosenBy.SERVER,
                start = foundBy,
                userId = null,
                searchedAt = stored.searchedAt,
                foundAt = minOf(stored.foundAt ?: now, now),
            )
        }
        decide(
            movie,
            Found(
                releases = if (addsToStored) judge.addStored(good, stored) else good,
                profile = profile,
                chosenBy = if (isRequested || wasRequested) ChosenBy.SEARCH_NOW else ChosenBy.SERVER,
                start = foundBy,
                userId = if (isRequested) item.searchRequestedBy else stored?.userId.takeIf { wasRequested },
                searchedAt = if (addsToStored) stored.searchedAt else now,
                foundAt = minOf(stored?.foundAt ?: now, now),
                needsPlace = !(isRequested && isAwaited),
                suggestion = suggestion,
            ),
        )
    }

    private suspend fun load(
        version: WantedVersionRow,
        item: WantedItemRow,
    ): Movie? {
        val presentVersion = wantedDao.findVersion(version.id) ?: return null
        val present = itemDao.find(version.id, item.metadataId) ?: return null
        return Movie(presentVersion, present, present.storedSearchId?.let { searchDao.find(it) })
    }

    private suspend fun ReleaseJudge.addStored(
        releases: List<SearchedRelease>,
        stored: ReleaseSearchRow,
    ): List<SearchedRelease> {
        val present = releases.flatMap { it.locations }.map { it.providerId to it.match.id }.toSet()
        // The newer one knows the present number of seeders.
        val others = loadStored(stored).filter { (it.providerId to it.match.id) !in present }
        return judgeAll(releases.flatMap { it.locations } + others)
    }

    private fun ReleaseJudge.judgeAll(locations: List<LocatedRelease>): List<SearchedRelease> =
        sort(locations.merge().values.map(::judge)).filter { it.isGood }

    /** Without those of sites that are off. */
    private suspend fun loadStored(
        stored: ReleaseSearchRow,
        purpose: RequestPurpose = RequestPurpose.PLANNED,
    ): List<LocatedRelease> {
        val rows = searchDao.findResults(stored.id)
        val sites = rows
            .map { it.providerId }
            .distinct()
            .mapNotNull { providers.find(it, purpose) }
            .associateBy { it.id }
        return rows.mapNotNull { row -> sites[row.providerId]?.let { row.toLocation(it, secrets) } }
    }

    private suspend fun decide(
        movie: Movie,
        found: Found,
    ) {
        val obstacle = findObstacle(movie, found.chosenBy)
        when {
            obstacle == StartObstacle.NOT_MONITORED || obstacle in GENERAL_OBSTACLES -> {
                return
            }

            // Also when somebody has asked for it, as the other program would load it as well.
            obstacle != null || found.releases.any { it.has(RefusalReason.MANAGED_ELSEWHERE) } -> {
                suggest(movie, found)
            }

            found.releases.none { it.isAccepted } -> {
                store(movie, found, StoredSearchPurpose.WAITING, found.findDecisionTime(found.releases.first()))
            }

            found.needsPlace -> {
                places.withPlace(isOldStart(movie.item, found.chosenBy)) { start(movie, found) } ?: storeForRetry(movie, found)
            }

            else -> {
                start(movie, found)
            }
        }
    }

    /** What a person asked for needs no permission. */
    private suspend fun findObstacle(
        movie: Movie,
        chosenBy: ChosenBy,
    ): StartObstacle? {
        if (chosenBy == ChosenBy.SEARCH_NOW) return null
        val reason = findNewSuggestReason(movie.item)
        if (reason != null) itemDao.update(movie.version.id, movie.item.metadataId) { it.copy(suggestsBecause = reason) }
        return automation.findObstacle(movie.version, if (reason == null) movie.item else movie.item.copy(suggestsBecause = reason))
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

    /** What a person has asked for only waits for a place. */
    private fun isOldStart(
        item: WantedItemRow,
        chosenBy: ChosenBy,
    ): Boolean = chosenBy == ChosenBy.SERVER && isOld(item)

    /** Better files can wait as well. */
    internal fun isOld(item: WantedItemRow): Boolean {
        val availableAt = item.availableAt ?: return true
        return item.fileState != WantedFileState.NONE || availableAt < clock.now() - NEW_FOR
    }

    private suspend fun start(
        movie: Movie,
        found: Found,
    ) {
        var left = found.releases
        val brokenSites = mutableSetOf<ReleaseProviderId>()
        while (true) {
            // One that waits for something isn't started, but can be the next one.
            val release = left.find { release -> release.isAccepted && release.locations.none { it.providerId in brokenSites } } ?: break
            val result = starter.start(
                StartRequest(
                    release = release,
                    others = left - release,
                    target = movie.target,
                    chosenBy = found.chosenBy,
                    start = found.start,
                    userId = found.userId,
                    storedSearchId = movie.item.storedSearchId,
                    searchedAt = found.searchedAt,
                ),
            )
            when (result) {
                is StartResult.Started -> {
                    logger.info("The download {} was started for the movie {}", result.id, movie.item.metadataId)
                    changeFlow.tryEmit(movie.item.metadataId)
                    return
                }

                is StartResult.Obstacle -> {
                    if (result.obstacle != StartObstacle.NOT_MONITORED && result.obstacle !in GENERAL_OBSTACLES) {
                        suggest(movie, found.copy(left))
                    }
                    return
                }

                is StartResult.Refused -> {
                    // Something has changed meanwhile, which speaks against the others as well.
                    if (result.release.isGood) return storeForRetry(movie, found.copy(left))
                    left = left - release
                }

                is StartResult.NotLoaded -> {
                    if (result.problem in LOST_PROBLEMS) {
                        left = left - release
                    } else {
                        brokenSites += release.locations.map { it.providerId }
                    }
                }
            }
        }
        if (left.isEmpty()) forget(movie) else storeForRetry(movie, found.copy(left), clock.now() + NOT_LOADED_WAIT)
    }

    /** With only these of its [releases][Found.releases], the others can't be used. */
    private fun Found.copy(left: List<SearchedRelease>): Found {
        val lost = (releases - left.toSet()).map { it.key }.toSet()
        return Found(
            releases = left,
            profile = profile,
            chosenBy = chosenBy,
            start = start,
            userId = userId,
            searchedAt = searchedAt,
            foundAt = foundAt,
            needsPlace = needsPlace,
            suggestion = suggestion?.run { copy(releases.filter { it.key !in lost }) },
        )
    }

    private suspend fun suggest(
        movie: Movie,
        found: Found,
    ) = store(movie, found.suggestion?.takeIf { it.releases.isNotEmpty() } ?: found, StoredSearchPurpose.SUGGESTED)

    private suspend fun storeForRetry(
        movie: Movie,
        found: Found,
        decideAt: Instant = clock.now() + RETRY_WAIT,
    ) = store(movie, found, StoredSearchPurpose.WAITING, decideAt)

    private fun Found.findDecisionTime(release: SearchedRelease): Instant {
        val retryAt = clock.now() + RETRY_WAIT
        val times = release.refusals.map {
            when (it.reason) {
                RefusalReason.WAITING_FOR_BETTER -> foundAt + profile.waitMinutes.minutes
                RefusalReason.WAITING_FOR_PROTOCOL -> foundAt + profile.protocolWaitMinutes.minutes
                else -> retryAt
            }
        }
        return times.max().takeIf { it > clock.now() } ?: retryAt
    }

    /** People see the first release and decide about the search, so it only keeps its id as long as that's the same one. */
    private suspend fun store(
        movie: Movie,
        found: Found,
        purpose: StoredSearchPurpose,
        decideAt: Instant? = null,
    ) {
        val releases = found.releases.take(KEPT_RELEASES)
        val stored = movie.stored
        val first = releases.first().locations.map { it.providerId to it.match.id }
        val oldFirst = stored?.let { searchDao.findResults(it.id).firstOrNull() }
        val isSame = oldFirst != null && (oldFirst.providerId to oldFirst.releaseKey) in first
        val search = ReleaseSearchRow(
            id = stored?.id?.takeIf { isSame } ?: ReleaseSearchId(ObjectId.next()),
            metadataId = movie.item.metadataId,
            libraryId = movie.version.libraryId,
            versionId = movie.version.id,
            itemIds = listOf(movie.item.metadataId),
            keepsOthers = false,
            userId = found.userId,
            searchedAt = found.searchedAt,
            purpose = purpose,
            chosenBy = found.chosenBy,
            foundAt = found.foundAt,
            decideAt = decideAt,
        )
        storedDao.save(movie.item, search, releases.toRows(search.id, secrets).take(KEPT_RELEASES))
        if (purpose == StoredSearchPurpose.WAITING && releases.first().has(RefusalReason.UNKNOWN_FILE)) {
            // Somebody has to do something about it, so it's told.
            itemDao.update(movie.version.id, movie.item.metadataId) {
                it.copy(lastResult = WantedSearchResult(it.lastResult?.seenCount ?: releases.size, RefusalReason.UNKNOWN_FILE))
            }
        }
        changeFlow.tryEmit(movie.item.metadataId)
    }

    private suspend fun forget(movie: Movie) {
        storedDao.delete(movie.stored?.id ?: return)
        changeFlow.tryEmit(movie.item.metadataId)
    }

    /** Decides again about releases that have waited long enough. The planner calls it, also after a download has ended. */
    suspend fun run() {
        val now = clock.now()
        val hasObstacle = automation.findGeneralObstacle() != null
        val due = storedDao
            .findDue(now)
            .filter { !hasObstacle || it.chosenBy == ChosenBy.SEARCH_NOW }
            .mapNotNull { search -> itemDao.findByStoredSearch(search.id)?.let { search to it } }
            .sortedWith(compareBy({ (search, _) -> search.chosenBy != ChosenBy.SEARCH_NOW }, { (_, item) -> isOld(item) }))
        if (due.isEmpty()) return
        val round = judges.openRound()
        for ((search, item) in due) {
            // Its releases would only get older while there is no room.
            val chosenBy = search.chosenBy ?: ChosenBy.SERVER
            val canStart = chosenBy == ChosenBy.SEARCH_NOW || item.suggestsBecause == null
            if (canStart && !places.isFree(isOldStart(item, chosenBy))) continue
            handle(search) { locks.withLock(search.metadataId) { decideAgain(search.id, round) } }
        }
    }

    /** One movie must not keep all others from being looked at. */
    private suspend fun handle(
        search: ReleaseSearchRow,
        action: suspend () -> Unit,
    ) {
        try {
            action()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.error("Couldn't decide about the releases of the movie {}", search.metadataId, e)
            if (search.purpose == StoredSearchPurpose.WAITING) {
                storedDao.setPurpose(search.id, StoredSearchPurpose.WAITING, clock.now() + NOT_LOADED_WAIT)
            }
        }
    }

    private suspend fun decideAgain(
        id: ReleaseSearchId,
        round: JudgingRound,
    ) {
        val movie = findMovie(id)?.takeIf { it.stored?.purpose == StoredSearchPurpose.WAITING } ?: return
        val stored = checkNotNull(movie.stored)
        val chosenBy = stored.chosenBy ?: ChosenBy.SERVER
        val now = clock.now()
        if (chosenBy == ChosenBy.SERVER) {
            val obstacle = findObstacle(movie, chosenBy)
            when {
                obstacle in GENERAL_OBSTACLES -> return
                obstacle == StartObstacle.NOT_MONITORED -> return forget(movie)
                obstacle != null -> return changePurpose(movie, StoredSearchPurpose.SUGGESTED, null)
            }
        }
        // Somebody has deleted or restored the file since.
        if (movie.item.fileState == WantedFileState.GONE || movie.item.keepsFile) return forget(movie)
        if (stored.age(now) >= RESULT_AGE) {
            requestSearch(movie, chosenBy, stored)
            // Until then the search has replaced them, unless no site could be asked.
            return changePurpose(movie, StoredSearchPurpose.WAITING, now + NOT_LOADED_WAIT)
        }
        val judge = loadJudge(movie, chosenBy, round) ?: return forget(movie)
        val releases = judge.judgeAll(loadStored(stored))
        if (releases.isEmpty()) return forget(movie)
        decide(
            movie,
            Found(
                releases = releases,
                profile = checkNotNull(judge.subject).profile,
                chosenBy = chosenBy,
                start = AcquisitionStart.PLANNED_SEARCH,
                userId = stored.userId,
                searchedAt = stored.searchedAt,
                foundAt = minOf(stored.foundAt ?: now, now),
            ),
        )
    }

    private suspend fun requestSearch(
        movie: Movie,
        chosenBy: ChosenBy,
        stored: ReleaseSearchRow,
    ) {
        val now = clock.now()
        // Otherwise it would go on forever, always with a new time.
        val requestedAt = minOf(stored.foundAt ?: stored.searchedAt, now)
        itemDao.update(movie.version.id, movie.item.metadataId) {
            if (chosenBy == ChosenBy.SEARCH_NOW) {
                it.copy(
                    searchRequestedAt = it.searchRequestedAt ?: requestedAt,
                    searchRequestedBy = it.searchRequestedBy ?: stored.userId,
                )
            } else {
                it.copy(nextSearchAt = minOf(it.nextSearchAt ?: now, now))
            }
        }
    }

    private suspend fun changePurpose(
        movie: Movie,
        purpose: StoredSearchPurpose,
        decideAt: Instant?,
    ) {
        storedDao.setPurpose(checkNotNull(movie.stored).id, purpose, decideAt)
        changeFlow.tryEmit(movie.item.metadataId)
    }

    private suspend fun findMovie(id: ReleaseSearchId): Movie? {
        val item = itemDao.findByStoredSearch(id) ?: return null
        val version = wantedDao.findVersion(item.versionId) ?: return null
        return Movie(version, item, searchDao.find(id) ?: return null)
    }

    /** Null when nothing can be downloaded for the movie anymore. */
    private suspend fun loadJudge(
        movie: Movie,
        chosenBy: ChosenBy,
        round: JudgingRound,
    ): ReleaseJudge? =
        try {
            judges.load(movie.target, ContentAccess.All, chosenBy, round = round)
        } catch (e: AcquisitionException) {
            if (e.problem != AcquisitionProblem.TITLE_NOT_FOUND && e.problem != AcquisitionProblem.LIBRARY_NOT_ALLOWED) throw e
            null
        }

    /**
     * Forgets suggestions that are old or that the movie doesn't need anymore.
     *
     * @param titleIds null for all of them.
     */
    suspend fun check(titleIds: Set<MetadataId>? = null) {
        val now = clock.now()
        val stored = storedDao.findAll().filter { titleIds == null || it.metadataId in titleIds }
        if (stored.isEmpty()) return
        val round = judges.openRound()
        for (search in stored) {
            handle(search) { locks.withLock(search.metadataId) { checkStored(search.id, now, round) } }
        }
    }

    private suspend fun checkStored(
        id: ReleaseSearchId,
        now: Instant,
        round: JudgingRound,
    ) {
        val movie = findMovie(id) ?: return storedDao.delete(id)
        val stored = checkNotNull(movie.stored)
        val foundAt = stored.foundAt ?: stored.searchedAt
        val decideAt = stored.decideAt
        when {
            // The clock was wrong when it was found.
            foundAt > now || now - foundAt >= STORED_FOR -> {
                forget(movie)
            }

            stored.purpose == StoredSearchPurpose.WAITING -> {
                if (decideAt == null || decideAt > now + MAX_DECISION_WAIT) changePurpose(movie, StoredSearchPurpose.WAITING, now)
                if (movie.item.fileState != WantedFileState.NONE) checkWaiting(movie, stored, round)
            }

            else -> {
                checkSuggestion(movie, stored, round)
            }
        }
    }

    /** Its file can have come since, and then the releases don't have to wait until they are decided about. */
    private suspend fun checkWaiting(
        movie: Movie,
        stored: ReleaseSearchRow,
        round: JudgingRound,
    ) {
        val judge = loadJudge(movie, stored.chosenBy ?: ChosenBy.SERVER, round) ?: return forget(movie)
        val locations = loadStored(stored)
        if (locations.isNotEmpty() && judge.judgeAll(locations).isEmpty()) forget(movie)
    }

    private suspend fun checkSuggestion(
        movie: Movie,
        stored: ReleaseSearchRow,
        round: JudgingRound,
    ) {
        val judge = loadJudge(movie, ChosenBy.SERVER, round) ?: return forget(movie)
        val locations = loadStored(stored)
        // Their site is off, which can be only for a while.
        if (locations.isEmpty()) return
        val judged = judge.judgeAll(locations)
        if (judged.isEmpty()) return forget(movie)
        // The first one is what people see, others are looked at when it's their turn.
        val first = locations.first()
        if (judged.any { release -> release.locations.any { it.providerId == first.providerId && it.match.id == first.match.id } }) return
        val found = Found(
            releases = judged,
            profile = checkNotNull(judge.subject).profile,
            chosenBy = ChosenBy.SERVER,
            start = AcquisitionStart.PLANNED_SEARCH,
            userId = stored.userId,
            searchedAt = stored.searchedAt,
            foundAt = stored.foundAt ?: stored.searchedAt,
        )
        store(movie, found, StoredSearchPurpose.SUGGESTED)
    }

    /**
     * Downloads the release that is shown for a movie, and never another one.
     *
     * Throws an [AcquisitionException] with the refusal when something speaks against it by now.
     */
    suspend fun accept(
        id: ReleaseSearchId,
        requester: Requester,
    ): AcquisitionInfo {
        val metadataId = findVisible(id, requester.access).item.metadataId
        val startedId = withTitle(metadataId) {
            val movie = findVisible(id, requester.access)
            val stored = checkNotNull(movie.stored)
            val locations = loadStored(stored, RequestPurpose.PERSON).merge().values.toList()
            val firstKey = searchDao.findResults(id).firstOrNull()?.let { it.providerId to it.releaseKey }
            val shown = locations.find { group -> group.any { (it.providerId to it.match.id) == firstKey } }
                ?: throw notLoaded(ProviderProblem.NOT_FOUND)
            val judge = judges.load(movie.target, requester.access, ChosenBy.SEARCH_NOW)
            val release = judge.judge(shown)
            if (!release.isAccepted) {
                // Nothing is wrong with the release when the client doesn't answer, which is told instead.
                if (release.has(RefusalReason.SPACE_UNKNOWN)) judges.checkClient(shown.first().protocol)
                throw refused(release, requester.access)
            }
            val others = judge.sort((locations - listOf(shown)).map(judge::judge)).filter { it.isGood }
            val result = starter.start(
                StartRequest(
                    release = release,
                    others = others,
                    target = movie.target,
                    chosenBy = ChosenBy.SEARCH_NOW,
                    start = AcquisitionStart.PLANNED_SEARCH,
                    userId = requester.userId,
                    storedSearchId = id,
                    searchedAt = stored.searchedAt,
                ),
            )
            when (result) {
                is StartResult.Started -> result.id

                is StartResult.Refused -> throw refused(result.release, requester.access)

                is StartResult.NotLoaded -> throw notLoaded(result.problem)

                // Only the server has obstacles.
                is StartResult.Obstacle -> throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
            }
        }
        changeFlow.tryEmit(metadataId)
        return queue.find(startedId, requester.access) ?: throw AcquisitionException(AcquisitionProblem.DOWNLOAD_NOT_FOUND)
    }

    private suspend fun <T : Any> withTitle(
        metadataId: MetadataId,
        action: suspend () -> T,
    ): T = locks.withLockWithin(metadataId, PERSON_WAIT, action) ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)

    private fun refused(
        release: SearchedRelease,
        access: ContentAccess,
    ) = AcquisitionException(
        problem = AcquisitionProblem.RELEASE_REFUSED,
        refusal = release.refusals.firstOrNull { !access.isLimited || it.reason !in FOREIGN_TITLES },
    )

    private fun notLoaded(problem: ProviderProblem) = AcquisitionException(AcquisitionProblem.RELEASE_NOT_LOADED, providerProblem = problem)

    /** The release that is shown isn't downloaded for the movie anymore, the next one takes its place. */
    suspend fun reject(
        id: ReleaseSearchId,
        requester: Requester,
    ) {
        val metadataId = findVisible(id, requester.access).item.metadataId
        withTitle(metadataId) {
            val movie = findVisible(id, requester.access)
            val stored = checkNotNull(movie.stored)
            val rows = searchDao.findResults(id)
            val rejected = rows.firstOrNull()
            if (rejected == null) {
                forget(movie)
                return@withTitle
            }
            val blocked = BlockedReleaseRow(
                metadataId = metadataId,
                libraryId = movie.version.libraryId,
                protocol = rejected.protocol,
                infoHash = rejected.infoHash,
                releaseTitle = rejected.releaseTitle,
                providerId = rejected.providerId,
                releaseKey = rejected.releaseKey,
                sizeBytes = rejected.sizeBytes,
                publishedAt = rejected.publishedAt,
                reason = AcquisitionReason.BY_USER,
                blockedAt = clock.now(),
                userId = requester.userId,
            )
            val search = stored.copy(id = ReleaseSearchId(ObjectId.next()))
            val others = rows
                .filterNot { it.isSameRelease(rejected) }
                .mapIndexed { index, row -> row.copy(searchId = search.id, position = index + 1) }
            storedDao.save(movie.item, search, others, blocked)
        }
        changeFlow.tryEmit(metadataId)
    }

    private fun ReleaseSearchResultRow.isSameRelease(other: ReleaseSearchResultRow): Boolean =
        protocol == other.protocol &&
            (
                releaseTitle.equals(other.releaseTitle, ignoreCase = true) ||
                    (infoHash != null && infoHash.equals(other.infoHash, ignoreCase = true))
            )

    /** Somebody else can have decided about it meanwhile, or a newer search has taken its place. */
    private suspend fun findVisible(
        id: ReleaseSearchId,
        access: ContentAccess,
    ): Movie {
        val movie = findMovie(id) ?: throw AcquisitionException(AcquisitionProblem.SEARCH_NOT_FOUND)
        val isVisible = wantedDao
            .find(movie.item.metadataId, access)
            ?.versions
            .orEmpty()
            .any { it.id == movie.version.id }
        if (!isVisible) throw AcquisitionException(AcquisitionProblem.SEARCH_NOT_FOUND)
        return movie
    }

    /** Not when the clock was wrong before, as nobody knows how old it is then. */
    private fun ReleaseSearchRow.age(now: Instant) = (now - searchedAt).takeIf { !it.isNegative() } ?: RESULT_AGE

    private fun SearchedRelease.has(reason: RefusalReason): Boolean = refusals.any { it.reason == reason }
}
