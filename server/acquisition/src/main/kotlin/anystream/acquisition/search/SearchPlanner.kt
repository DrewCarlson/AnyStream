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
package anystream.acquisition.search

import anystream.acquisition.AcquisitionException
import anystream.acquisition.AcquisitionStates
import anystream.acquisition.automation.AutomationState
import anystream.acquisition.automation.DownloadPlaces
import anystream.acquisition.automation.StartCost
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.importing.TitleLoader
import anystream.acquisition.provider.EnabledReleaseProvider
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.provider.areLimited
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.NEW_FOR
import anystream.acquisition.wanted.STORED_FOR
import anystream.acquisition.wanted.WantedDownloads
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.isRenumbered
import anystream.db.AutomationStateDao
import anystream.db.MetadataDao
import anystream.db.StoredReleaseDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.key
import anystream.di.ServerScope
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.RequestPurpose
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedSearchResult
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.LeftOutItem
import anystream.models.api.SearchNowResponse
import anystream.models.api.SearchedProviderState
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** The server has enough to do when it starts, and clients and sites may start at the same time. */
private val START_WAIT = 2.minutes
private val MAX_WAIT = 10.minutes

/** After a search that no site has answered, or that didn't work at all. */
private val RETRY_WAIT = 10.minutes
private val ERROR_WAIT = 1.hours

/** After a season was searched without success, its episodes are searched one by one. */
private val EPISODES_WAIT = 1.hours

/** After so many bad packs of a season, only single episodes are searched there. */
private const val MAX_FAILED_PACKS = 2
private val FAILED_PACK_AGE = 30.days

/** Shows that nothing was found for yet are checked in the background, which mustn't take the requests of other searches. */
private val CHECK_WAIT = 10.minutes

/** Searches by other names take more requests, so not every one does it. */
private const val OTHER_NAMES_EVERY = 3
private val OTHER_NAMES_TIMES = listOf(6.hours, 1.days, 3.days, 7.days, 14.days)

private const val TITLES_AT_ONCE = 500

/** Other titles that the site has found as well. */
private val OTHER_TITLE_REASONS = setOf(RefusalReason.NAME_NOT_UNDERSTOOD, RefusalReason.OTHER_TITLE, RefusalReason.OTHER_YEAR)

/** Searches wanted movies and episodes, one after the other, when it's their time. */
@SingleIn(ServerScope::class)
@Inject
class SearchPlanner(
    private val search: ReleaseSearch,
    private val providers: ReleaseProviders,
    private val clients: DownloadClients,
    private val judges: ReleaseJudges,
    private val automation: AutomationState,
    private val places: DownloadPlaces,
    private val downloads: WantedDownloads,
    private val items: WantedItems,
    private val states: AcquisitionStates,
    private val titles: TitleLoader,
    private val showCheck: ShowCheck,
    private val automationDao: AutomationStateDao,
    private val statistics: GroupStatistics,
    private val storedDao: StoredReleaseDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val metadataDao: MetadataDao,
    private val scope: CoroutineScope,
    private val clock: Clock,
) {
    /** What one search is for: a movie, or episodes of a show. */
    private class Searched(
        val version: WantedVersionRow,
        val items: List<WantedItemRow>,
    ) {
        /** Of the movie or the show. */
        val titleId = version.metadataId
        val itemIds = items.map { it.metadataId }.toSet()
        val isMovie = itemIds == setOf(titleId)

        /** Single episodes are searched by their number. */
        val isSeason = items.size > 1
        val keys = items.map { it.key }
        val isRequested = items.all { it.searchRequestedAt != null }
        val target = AcquisitionTarget(titleId, episodeIds = if (isMovie) emptySet() else itemIds, versionId = version.id)
    }

    /** What there is room for at the moment. */
    private class FreePlaces(
        val hasAny: Boolean,
        val hasOld: Boolean,
        val hasOldEpisode: Boolean,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val rounds = Mutex()
    private val calls = Channel<Unit>(Channel.CONFLATED)

    /** What is searched at the moment, also outside of the plan. */
    private val searching = ConcurrentHashMap.newKeySet<WantedKey>()

    private val _searched = MutableSharedFlow<MetadataId>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The movie or show of each search that has ended, also when nothing was found. Slow collectors miss the oldest. */
    val searched: SharedFlow<MetadataId> = _searched.asSharedFlow()

    /** Those that couldn't be searched. Only in memory, as a new start of the server is another reason to try it. */
    private val retryAt = ConcurrentHashMap<WantedKey, Instant>()

    /** When each show was searched last, so that they take turns. */
    private val turns = ConcurrentHashMap<WantedVersionId, Instant>()

    @Volatile
    private var checkedAt: Instant? = null

    fun start(scope: CoroutineScope) {
        val changes = merge(items.changes, automation.changes, states.changes).map { }
        scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { changes.collect { calls.trySend(Unit) } }
        scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            items.changes.collect { ids -> guard { downloads.check(ids) } }
        }
        scope.launch(Dispatchers.Default) {
            delay(START_WAIT)
            while (true) {
                val hasMore = guard { run() } ?: false
                if (hasMore) continue
                val next = guard { findNextTime() }
                val wait = next?.let { it - clock.now() }?.takeIf { it.isPositive() } ?: MAX_WAIT
                withTimeoutOrNull(minOf(wait, MAX_WAIT)) { calls.receive() }
            }
        }
    }

    private suspend fun <T> guard(action: suspend () -> T): T? =
        try {
            action()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.error("The planned searches had a problem", e)
            null
        }

    /** The next time in the future at which there is something to do, null when nothing is planned. */
    suspend fun findNextTime(): Instant? {
        val now = clock.now()
        val times =
            listOf(itemDao.findNextSearchTime(), storedDao.findNextDecision(), automation.find().resumeAt, downloads.findNextCheck()) +
                retryAt.values
        return times.filterNotNull().filter { it > now }.minOrNull()
    }

    /**
     * Downloads what has waited long enough, and searches the movie or episodes that are the most urgent.
     *
     * @return whether something was searched, so that there can be more.
     */
    suspend fun run(): Boolean =
        rounds.withLock {
            items.refreshImproved()
            downloads.run()
            val now = clock.now()
            retryAt.values.removeIf { it <= now || it > now + ERROR_WAIT }
            if (clients.findEnabled().isEmpty() || !canSearch(providers.findEnabled(RequestPurpose.PLANNED), now)) return@withLock false
            // Releases of these were found already.
            val waiting = findWaitingShow()
            if (waiting != null) {
                checkShow(waiting)
                return@withLock true
            }
            val next = findNext()
            if (next != null) searchOnce(next, RequestPurpose.PLANNED)
            next != null || checkNextShow()
        }

    private suspend fun findWaitingShow(): MetadataId? {
        if (automation.findGeneralObstacle() != null) return null
        val only = automation.findOnlyVersions()
        return storedDao
            .findAll()
            .filter { it.purpose == StoredSearchPurpose.WAITING && it.itemIds != listOf(it.metadataId) }
            .map { it.metadataId }
            .distinct()
            .firstOrNull { id -> wantedDao.find(id)?.let { it.hasAny(only) && showCheck.isDue(it) } == true }
    }

    /** Before something is found for it, so that nothing has to wait then. */
    private suspend fun checkNextShow(): Boolean {
        val now = clock.now()
        val last = checkedAt
        if (last != null && last <= now && now - last < CHECK_WAIT) return false
        if (automation.findGeneralObstacle() != null) return false
        val showId = showCheck.findNext(automation.findOnlyVersions()) ?: return false
        checkedAt = now
        checkShow(showId)
        return true
    }

    private suspend fun checkShow(showId: MetadataId) {
        try {
            if (showCheck.check(showId)) downloads.decideSoon(showId)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // It's tried again later, and nothing of the show starts until then.
            logger.warn("Couldn't find out how sites name and number the show {}", showId, e)
        }
    }

    private suspend fun findNext(): Searched? {
        val now = clock.now()
        val (expired, due) = itemDao.findDue(now).partition { it.hasExpired(now) }
        expired.forEach { item ->
            itemDao.update(item.versionId, item.metadataId) { it.copy(searchRequestedAt = null, searchRequestedBy = null) }
        }
        if (due.isEmpty()) return null
        val isStopped = automation.findGeneralObstacle() != null
        val loading = automationDao.findLoadingItems()
        val versions = wantedDao.findVersions(due.map { it.versionId }.distinct()).associateBy { it.id }
        // The same for every title.
        val anyTitleId = versions.values.firstOrNull()?.metadataId ?: return null
        val free = FreePlaces(
            hasAny = places.isFree(StartCost(isOld = false), anyTitleId),
            hasOld = places.isFree(StartCost(isOld = true), anyTitleId),
            hasOldEpisode = places.isFree(StartCost(isOld = true, points = 1), anyTitleId),
        )
        val obstacles = automation.openRound()
        return due
            .filter { !isStopped || it.searchRequestedAt != null }
            .filter { it.key !in loading && it.key !in searching && !retryAt.containsKey(it.key) }
            .mapNotNull { item -> versions[item.versionId]?.let { it to item } }
            // What was requested is searched as well while everything else is off.
            .filter { (version, item) -> item.searchRequestedAt != null || obstacles.find(version, item) != StartObstacle.OFF }
            // What a person wants isn't searched together with anything else, as fewer limits count for it.
            .groupBy { (version, item) ->
                Triple(version.id, item.metadataId.takeIf { it == version.metadataId }, item.searchRequestedAt != null)
            }.values
            .map { found -> Searched(found.first().first, found.map { it.second }) }
            .sortedWith(
                compareBy(
                    { candidate -> candidate.items.minOf { it.group } },
                    { candidate -> candidate.items.mapNotNull { it.searchRequestedAt }.minOrNull() },
                    { candidate -> turns[candidate.version.id].takeUnless { candidate.isMovie } },
                ),
            ).firstNotNullOfOrNull { candidate ->
                val searches = if (candidate.isMovie) listOf(candidate) else divide(candidate, now)
                searches.firstOrNull { !it.hasToWait(free, obstacles) }
            }
    }

    /** The searches for episodes of a show that are due, the most urgent first. */
    private suspend fun divide(
        due: Searched,
        now: Instant,
    ): List<Searched> {
        val title = titles.load(due.titleId) ?: return emptyList()
        val numbering = wantedDao.find(due.titleId)?.title?.numbering
        val failedPacks = automationDao
            .findFailedPacks(now - FAILED_PACK_AGE)
            .filter { pack -> pack.all { it.versionId == due.version.id } }
            .flatMap { pack -> pack.mapNotNull { title.findEpisode(it.metadataId)?.season }.distinct() }
            .groupingBy { it }
            .eachCount()
        val searches = SearchGroups.plan(
            rows = itemDao.findByVersions(listOf(due.version.id)),
            due = due.itemIds,
            title = title,
            numbering = numbering,
            singleSeasons = failedPacks.filterValues { it >= MAX_FAILED_PACKS }.keys,
            now = now,
        )
        return searches
            .map { ids -> Searched(due.version, due.items.filter { it.metadataId in ids }) }
            .sortedBy { searched -> searched.items.minOf { it.group } }
    }

    /** What it finds would only get older without a place. */
    private suspend fun Searched.hasToWait(
        free: FreePlaces,
        obstacles: AutomationState.ObstacleRound,
    ): Boolean {
        if (isRequested) return !free.hasAny
        if (!items.all(downloads::isOld)) return false
        val hasPlace = if (isMovie || isSeason) free.hasOld else free.hasOldEpisode
        if (hasPlace && (isMovie || downloads.hasPlaceInShow(titleId))) return false
        return items.any { obstacles.find(version, it) == null }
    }

    /** After such a time nobody expects a download anymore. One from the future comes from a wrong clock. */
    private fun WantedItemRow.hasExpired(now: Instant): Boolean = searchRequestedAt?.let { it > now || now - it >= STORED_FOR } == true

    private fun canSearch(
        sites: List<EnabledReleaseProvider>,
        now: Instant,
    ): Boolean = !sites.areLimited(now) && sites.any { it.problem == null }

    /** The lowest one comes first. */
    private val WantedItemRow.group: Int
        get() = when {
            searchRequestedAt != null -> 0
            !downloads.isOld(this) -> 1
            fileState == WantedFileState.NONE -> 2
            else -> 3
        }

    private suspend fun searchOnce(
        searched: Searched,
        purpose: RequestPurpose,
    ) {
        val added = searched.keys.filter(searching::add)
        try {
            if (added.size == searched.keys.size) search(searched, purpose)
        } catch (e: AcquisitionException) {
            // The title is gone, or its library.
            logger.warn("The title {} can't be searched: {}", searched.titleId, e.problem)
            searched.retryAt(clock.now() + ERROR_WAIT)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.error("The search for the title {} didn't work", searched.titleId, e)
            searched.retryAt(clock.now() + ERROR_WAIT)
        } finally {
            searching -= added.toSet()
            _searched.tryEmit(searched.titleId)
        }
    }

    private fun Searched.retryAt(time: Instant) = keys.forEach { retryAt[it] = time }

    private suspend fun search(
        searched: Searched,
        purpose: RequestPurpose,
    ) {
        val version = searched.version
        if (!searched.isMovie) {
            turns[version.id] = clock.now()
            if (wantedDao.find(searched.titleId)?.let { showCheck.isDue(it) } == true) checkShow(searched.titleId)
        }
        val searchedAt = clock.now()
        val chosenBy = if (searched.isRequested) ChosenBy.SEARCH_NOW else ChosenBy.SERVER
        val request = ReleaseSearchRequest(
            target = searched.target,
            chosenBy = chosenBy,
            purpose = purpose,
            usesOtherNames = searched.isRequested || usesOtherNames(searched, searchedAt),
        )
        val result = search.search(request).last()
        val hasAnswer = result.providers.any { it.state == SearchedProviderState.DONE }
        if (!hasAnswer && result.providers.any { it.problem != null }) {
            // It doesn't count as a search.
            searched.retryAt(
                result.providers
                    .mapNotNull { it.pausedUntil }
                    .filter { it > searchedAt }
                    .minOrNull()
                    ?.coerceAtMost(searchedAt + ERROR_WAIT)
                    ?: (searchedAt + RETRY_WAIT),
            )
            searched.update { it.copy(lastResult = it.lastResult.withAnswer(isMissing = true)) }
            return
        }
        val isAwaited = purpose == RequestPurpose.PERSON
        var releases = result.releases
        // Of a season, whose other episodes were found.
        var missingIds = emptySet<MetadataId>()
        if (searched.isMovie) {
            val judge = judges.load(searched.target, ContentAccess.All, chosenBy)
            downloads.offer(version, searched.items.single(), releases, judge, AcquisitionStart.PLANNED_SEARCH, isAwaited)
        } else {
            val locations = releases.flatMap { it.locations }
            val offered = downloads.offerEpisodes(version, searched.items, locations, AcquisitionStart.PLANNED_SEARCH, isAwaited)
            releases = offered.releases.ifEmpty { releases }
            if (searched.isSeason) missingIds = searched.itemIds - offered.items
            statistics.addDelays(releases, searched.items.associate { it.metadataId to it.availableAt })
        }
        releases.forEach { release -> release.name?.let(statistics::add) }
        statistics.save()
        val requestedAt = searched.items.associate { it.metadataId to it.searchRequestedAt }
        searched.update { present ->
            val isMissing = present.metadataId in missingIds
            // Somebody can have asked for another one meanwhile. What a season search hasn't found is searched one by one.
            val isDone = present.searchRequestedAt == requestedAt[present.metadataId] && !isMissing
            present.copy(
                lastSearchAt = searchedAt,
                lastResult = releases.describe(isSeason = isMissing),
                // Is planned below. Without a new time it would be searched again at once if that fails.
                nextSearchAt = null,
                searchRequestedAt = present.searchRequestedAt.takeIf { !isDone },
                searchRequestedBy = present.searchRequestedBy.takeIf { !isDone },
            )
        }
        items.refresh(listOf(searched.titleId))
        if (missingIds.isEmpty()) return
        val nextAt = searchedAt + EPISODES_WAIT
        searched.update { item ->
            val isPlanned = item.metadataId in missingIds && item.nextSearchAt?.let { it > nextAt } == true
            if (isPlanned) item.copy(nextSearchAt = nextAt) else item
        }
    }

    /** All of them at once, so that nobody sees a season that was only searched in part. */
    private suspend fun Searched.update(change: (WantedItemRow) -> WantedItemRow) =
        itemDao.updateAll(version.id) { if (it.metadataId in itemIds) change(it) else it }

    private fun usesOtherNames(
        searched: Searched,
        now: Instant,
    ): Boolean {
        val item = searched.items.first()
        val grantedAt = item.requestGrantedAt
        val start = listOfNotNull(item.availableAt, grantedAt ?: searched.version.monitoredAt).maxOrNull()
        val last = item.lastSearchAt
        if (last == null || start == null || (grantedAt != null && last < grantedAt)) return true
        // Which one of the planned searches it is, as good as that can be told from the time.
        val age = now - start
        val later = ((age - OTHER_NAMES_TIMES.last()).inWholeDays / NEW_FOR.inWholeDays).coerceAtLeast(0)
        return (OTHER_NAMES_TIMES.count { it <= age } + later) % OTHER_NAMES_EVERY == 0L
    }

    private fun List<SearchedRelease>.describe(isSeason: Boolean): WantedSearchResult {
        val ofTitle = filter { release -> release.refusals.none { it.reason in OTHER_TITLE_REASONS } }
        val reasons = ofTitle.mapNotNull { it.refusals.firstOrNull()?.reason }.groupingBy { it }.eachCount()
        return WantedSearchResult(ofTitle.size, reasons.maxByOrNull { it.value }?.key, isSeason = isSeason)
    }

    /**
     * Searches movies and episodes because a person wants it, also when nothing starts by itself. Several are searched one after the other,
     * before all that are planned.
     *
     * @param items movies or episodes, never whole shows or seasons.
     * @param ignoresDate whether those are searched as well that aren't available yet.
     * @param isNamed whether a person wants exactly this movie or episode. It's searched at once then, and what was decided about its
     * file before doesn't count anymore. Without it, a deleted or chosen file is left alone, also when only one item is left, and so is that of an
     * episode with another number by now.
     * @return those that aren't searched.
     */
    suspend fun searchNow(
        items: List<WantedKey>,
        requester: Requester,
        ignoresDate: Boolean,
        isNamed: Boolean,
    ): SearchNowResponse {
        val found = findItems(items.distinct(), requester)
        val isSingle = isNamed && found.size == 1
        val loading = automationDao.findLoadingItems()
        val names = found
            .map { (_, item) -> item.metadataId }
            .chunked(TITLES_AT_ONCE)
            .flatMap { metadataDao.findAllByIds(it) }
            .associate { it.id to it.title.orEmpty() }
        val now = clock.now()
        val (searched, leftOut) = found
            .map { (version, item) ->
                val reason = when {
                    version.managedBy != null -> RefusalReason.MANAGED_ELSEWHERE

                    item.key in loading -> RefusalReason.ALREADY_DOWNLOADING

                    !ignoresDate && !item.isAvailable(now) -> RefusalReason.NOT_AVAILABLE_YET

                    isSingle -> null

                    // Whoever wants many of them hasn't looked at each one.
                    item.fileState == WantedFileState.GONE -> RefusalReason.FILE_GONE

                    item.keepsFile -> RefusalReason.FILE_KEPT

                    item.isRenumbered && item.fileState != WantedFileState.NONE -> RefusalReason.EPISODE_RENUMBERED

                    else -> null
                }
                item to reason
            }.partition { (_, reason) -> reason == null }
        val versions = found.map { (version, _) -> version }.associateBy { it.id }
        val requested = searched.map { (item, _) -> item }.groupBy({ it.versionId }, { it.metadataId }).map { (versionId, ids) ->
            val idSet = ids.toSet()
            itemDao.updateAll(versionId) { if (it.metadataId in idSet) it.request(requester, now, isSingle) else it }
            Searched(versions.getValue(versionId), itemDao.findByVersions(listOf(versionId)).filter { it.metadataId in idSet })
        }
        requested.flatMap { it.keys }.forEach { retryAt -= it }
        if (isSingle) {
            requested.filter { it.items.isNotEmpty() }.forEach { one ->
                scope.launch(Dispatchers.Default) { searchOnce(one, RequestPurpose.PERSON) }
            }
        } else {
            calls.trySend(Unit)
        }
        return SearchNowResponse(
            leftOut.map { (item, reason) ->
                val availableAt = item.availableAt.takeIf { reason == RefusalReason.NOT_AVAILABLE_YET }
                val basis = item.availabilityBasis.takeIf { availableAt != null }
                LeftOutItem(item.key, names[item.metadataId].orEmpty(), reason, availableAt, basis)
            },
        )
    }

    private suspend fun findItems(
        keys: List<WantedKey>,
        requester: Requester,
    ): List<Pair<WantedVersionRow, WantedItemRow>> {
        val titleIds = wantedDao.findVersions(keys.map { it.versionId }.distinct()).map { it.metadataId }.distinct()
        val versions = wantedDao.findAll(titleIds, requester.access).flatMap { it.versions }.associateBy { it.id }
        if (keys.any { it.versionId !in versions }) throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
        val present = findRows(keys)
        // One that was just added may not have been looked at.
        val missing = keys.filter { it !in present }.map { versions.getValue(it.versionId).metadataId }.distinct()
        if (missing.isNotEmpty()) items.refresh(missing)
        val all = if (missing.isEmpty()) present else findRows(keys)
        return keys.map { key ->
            versions.getValue(key.versionId) to (all[key] ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND))
        }
    }

    private suspend fun findRows(keys: List<WantedKey>): Map<WantedKey, WantedItemRow> =
        itemDao.findAll(keys.map { it.metadataId }).associateBy { it.key }

    private fun WantedItemRow.isAvailable(now: Instant): Boolean = availableAt?.let { it <= now } == true

    /** What happened before doesn't count anymore, as a person wants it now. */
    private fun WantedItemRow.request(
        requester: Requester,
        now: Instant,
        isSingle: Boolean,
    ) = copy(
        searchRequestedAt = now,
        searchRequestedBy = requester.userId,
        suggestsBecause = null,
        attemptsResetAt = now,
        lastResult = lastResult?.withAnswer(isMissing = false),
        fileState = if (isSingle && fileState == WantedFileState.GONE) WantedFileState.NONE else fileState,
        keepsFile = keepsFile && !isSingle,
    )
}

private fun WantedSearchResult?.withAnswer(isMissing: Boolean) =
    WantedSearchResult(this?.seenCount ?: 0, this?.topReason, isUnanswered = isMissing, isSeason = this?.isSeason == true)
