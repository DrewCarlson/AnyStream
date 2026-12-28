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
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.provider.EnabledReleaseProvider
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.NEW_FOR
import anystream.acquisition.wanted.STORED_FOR
import anystream.acquisition.wanted.WantedDownloads
import anystream.acquisition.wanted.WantedItems
import anystream.db.AutomationStateDao
import anystream.db.MetadataDao
import anystream.db.StoredReleaseDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.ProviderProblem
import anystream.models.RefusalReason
import anystream.models.RequestPurpose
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

/** When a site has too many requests for the moment, a search waits for it instead of leaving it out. */
private val LIMIT_WAIT = 1.hours

/** Searches by other names take more requests, so not every one does it. */
private const val OTHER_NAMES_EVERY = 3
private val OTHER_NAMES_TIMES = listOf(6.hours, 1.days, 3.days, 7.days, 14.days)

/** Other titles that the site has found as well. */
private val OTHER_TITLE_REASONS = setOf(RefusalReason.NAME_NOT_UNDERSTOOD, RefusalReason.OTHER_TITLE, RefusalReason.OTHER_YEAR)

/** Searches wanted movies, one after the other, when it's their time. */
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
    private val automationDao: AutomationStateDao,
    private val storedDao: StoredReleaseDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val metadataDao: MetadataDao,
    private val scope: CoroutineScope,
    private val clock: Clock,
) {
    private class Movie(
        val version: WantedVersionRow,
        val item: WantedItemRow,
    ) {
        val key = WantedKey(version.id, item.metadataId)
        val isRequested = item.searchRequestedAt != null
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val rounds = Mutex()
    private val calls = Channel<Unit>(Channel.CONFLATED)

    /** What is searched at the moment, also outside of the plan. */
    private val searching = ConcurrentHashMap.newKeySet<WantedKey>()

    /** Those that couldn't be searched. Only in memory, as a new start of the server is another reason to try it. */
    private val retryAt = ConcurrentHashMap<WantedKey, Instant>()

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
        val times = listOf(itemDao.findNextSearchTime(), storedDao.findNextDecision(), automation.find().resumeAt) + retryAt.values
        return times.filterNotNull().filter { it > now }.minOrNull()
    }

    /**
     * Downloads what has waited long enough, and searches the movie that is the most urgent.
     *
     * @return whether a movie was searched, so that there can be another one.
     */
    suspend fun run(): Boolean =
        rounds.withLock {
            downloads.run()
            val movie = findNext() ?: return@withLock false
            searchOnce(movie, RequestPurpose.PLANNED)
            true
        }

    private suspend fun findNext(): Movie? {
        val now = clock.now()
        retryAt.values.removeIf { it <= now || it > now + ERROR_WAIT }
        val (expired, due) = itemDao.findDue(now).partition { it.hasExpired(now) }
        expired.forEach { item ->
            itemDao.update(item.versionId, item.metadataId) { it.copy(searchRequestedAt = null, searchRequestedBy = null) }
        }
        if (due.isEmpty()) return null
        if (clients.findEnabled().isEmpty() || !canSearch(providers.findEnabled(RequestPurpose.PLANNED), now)) return null
        val isStopped = automation.findGeneralObstacle() != null
        val loading = automationDao.findLoadingVersions()
        val canStart = places.isFree(isOld = false)
        val canStartOld = places.isFree(isOld = true)
        val versions = wantedDao.findVersions(due.map { it.versionId }).associateBy { it.id }
        val obstacles = automation.openRound()
        return due
            .filter { !isStopped || it.searchRequestedAt != null }
            .filter { it.versionId !in loading }
            .sortedWith(compareBy({ it.group }, { it.searchRequestedAt }))
            .firstNotNullOfOrNull { item ->
                val movie = Movie(versions[item.versionId] ?: return@firstNotNullOfOrNull null, item)
                // What it finds would only get older without a place.
                val hasToWait = when {
                    movie.isRequested -> !canStart
                    canStartOld || !downloads.isOld(item) -> false
                    else -> obstacles.find(movie.version, item) == null
                }
                movie.takeIf { !hasToWait && it.key !in searching && !retryAt.containsKey(it.key) }
            }
    }

    /** After such a time nobody expects a download anymore. One from the future comes from a wrong clock. */
    private fun WantedItemRow.hasExpired(now: Instant): Boolean = searchRequestedAt?.let { it > now || now - it >= STORED_FOR } == true

    private fun canSearch(
        sites: List<EnabledReleaseProvider>,
        now: Instant,
    ): Boolean {
        val isLimited = sites.any { site ->
            val until = site.pausedUntil
            site.problem == ProviderProblem.LIMIT_REACHED && until != null && until > now && until - now <= LIMIT_WAIT
        }
        return !isLimited && sites.any { it.problem == null }
    }

    /** The lowest one comes first. */
    private val WantedItemRow.group: Int
        get() = when {
            searchRequestedAt != null -> 0
            !downloads.isOld(this) -> 1
            fileState == WantedFileState.NONE -> 2
            else -> 3
        }

    private suspend fun searchOnce(
        movie: Movie,
        purpose: RequestPurpose,
    ) {
        if (!searching.add(movie.key)) return
        try {
            search(movie, purpose)
        } catch (e: AcquisitionException) {
            // The title is gone, or its library.
            logger.warn("The movie {} can't be searched: {}", movie.item.metadataId, e.problem)
            retryAt[movie.key] = clock.now() + ERROR_WAIT
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.error("The search for the movie {} didn't work", movie.item.metadataId, e)
            retryAt[movie.key] = clock.now() + ERROR_WAIT
        } finally {
            searching -= movie.key
        }
    }

    private suspend fun search(
        movie: Movie,
        purpose: RequestPurpose,
    ) {
        val searchedAt = clock.now()
        val (version, item) = movie.version to movie.item
        val target = AcquisitionTarget(item.metadataId, versionId = version.id)
        val chosenBy = if (movie.isRequested) ChosenBy.SEARCH_NOW else ChosenBy.SERVER
        val request = ReleaseSearchRequest(
            target = target,
            chosenBy = chosenBy,
            purpose = purpose,
            usesOtherNames = movie.isRequested || usesOtherNames(movie, searchedAt),
        )
        val result = search.search(request).last()
        val hasAnswer = result.providers.any { it.state == SearchedProviderState.DONE }
        if (!hasAnswer && result.providers.any { it.problem != null }) {
            // It doesn't count as a search.
            retryAt[movie.key] = result.providers
                .mapNotNull { it.pausedUntil }
                .filter { it > searchedAt }
                .minOrNull()
                ?.coerceAtMost(searchedAt + ERROR_WAIT)
                ?: (searchedAt + RETRY_WAIT)
            itemDao.update(version.id, item.metadataId) { it.copy(lastResult = it.lastResult.withAnswer(isMissing = true)) }
            return
        }
        val judge = judges.load(target, ContentAccess.All, chosenBy)
        downloads.offer(
            version = version,
            item = item,
            releases = result.releases,
            judge = judge,
            foundBy = AcquisitionStart.PLANNED_SEARCH,
            isAwaited = purpose == RequestPurpose.PERSON,
        )
        itemDao.update(version.id, item.metadataId) { present ->
            // Somebody can have asked for another one meanwhile.
            val isDone = present.searchRequestedAt == item.searchRequestedAt
            present.copy(
                lastSearchAt = searchedAt,
                lastResult = result.releases.describe(),
                // Is planned below. Without a new time it would be searched again at once if that fails.
                nextSearchAt = null,
                searchRequestedAt = present.searchRequestedAt.takeIf { !isDone },
                searchRequestedBy = present.searchRequestedBy.takeIf { !isDone },
            )
        }
        items.refresh(listOf(item.metadataId))
    }

    private fun usesOtherNames(
        movie: Movie,
        now: Instant,
    ): Boolean {
        val start = listOfNotNull(movie.item.availableAt, movie.version.monitoredAt).maxOrNull()
        if (movie.item.lastSearchAt == null || start == null) return true
        // Which one of the planned searches it is, as good as that can be told from the time.
        val age = now - start
        val later = ((age - OTHER_NAMES_TIMES.last()).inWholeDays / NEW_FOR.inWholeDays).coerceAtLeast(0)
        return (OTHER_NAMES_TIMES.count { it <= age } + later) % OTHER_NAMES_EVERY == 0L
    }

    private fun List<SearchedRelease>.describe(): WantedSearchResult {
        val ofTitle = filter { release -> release.refusals.none { it.reason in OTHER_TITLE_REASONS } }
        val reasons = ofTitle.mapNotNull { it.refusals.firstOrNull()?.reason }.groupingBy { it }.eachCount()
        return WantedSearchResult(ofTitle.size, reasons.maxByOrNull { it.value }?.key)
    }

    /**
     * Searches movies because a person wants it, also when nothing starts by itself. A single one is searched at once, several
     * are searched one after the other, before all that are planned.
     *
     * @param ignoresDate whether those are searched as well that aren't available yet.
     * @return those that aren't searched.
     */
    suspend fun searchNow(
        items: List<WantedKey>,
        requester: Requester,
        ignoresDate: Boolean,
    ): SearchNowResponse {
        val movies = findMovies(items.distinct(), requester)
        val isSingle = movies.size == 1
        val loading = automationDao.findLoadingVersions()
        val titles = metadataDao.findAllByIds(movies.map { it.item.metadataId }).associate { it.id to it.title.orEmpty() }
        val now = clock.now()
        val (searched, leftOut) = movies
            .map { movie ->
                val reason = when {
                    movie.version.managedBy != null -> RefusalReason.MANAGED_ELSEWHERE

                    movie.version.id in loading -> RefusalReason.ALREADY_DOWNLOADING

                    !ignoresDate && !movie.item.isAvailable(now) -> RefusalReason.NOT_AVAILABLE_YET

                    isSingle -> null

                    // Whoever wants many movies hasn't looked at each of them.
                    movie.item.fileState == WantedFileState.GONE -> RefusalReason.FILE_GONE

                    movie.item.keepsFile -> RefusalReason.FILE_KEPT

                    else -> null
                }
                movie to reason
            }.partition { (_, reason) -> reason == null }
        val requested = searched.mapNotNull { (movie, _) ->
            val item = itemDao.update(movie.version.id, movie.item.metadataId) { it.request(requester, now, isSingle) }
            item?.let { Movie(movie.version, it) }
        }
        requested.forEach { retryAt -= it.key }
        if (isSingle) {
            requested.forEach { movie -> scope.launch(Dispatchers.Default) { searchOnce(movie, RequestPurpose.PERSON) } }
        } else {
            calls.trySend(Unit)
        }
        return SearchNowResponse(
            leftOut.map { (movie, reason) ->
                val availableAt = movie.item.availableAt.takeIf { reason == RefusalReason.NOT_AVAILABLE_YET }
                val basis = movie.item.availabilityBasis.takeIf { availableAt != null }
                LeftOutItem(movie.key, titles[movie.item.metadataId].orEmpty(), reason, availableAt, basis)
            },
        )
    }

    private suspend fun findMovies(
        keys: List<WantedKey>,
        requester: Requester,
    ): List<Movie> {
        val ids = keys.map { it.metadataId }.distinct()
        val versions = wantedDao.findAll(ids, requester.access).flatMap { it.versions }.associateBy { it.id }
        if (keys.any { versions[it.versionId]?.metadataId != it.metadataId }) {
            throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
        }
        val present = findItems(keys)
        // One that was just added may not have been looked at.
        val missing = keys.filter { it.versionId !in present }.map { it.metadataId }
        if (missing.isNotEmpty()) this.items.refresh(missing)
        val all = if (missing.isEmpty()) present else findItems(keys)
        return keys.map { key ->
            Movie(versions.getValue(key.versionId), all[key.versionId] ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND))
        }
    }

    private suspend fun findItems(keys: List<WantedKey>): Map<WantedVersionId, WantedItemRow> =
        itemDao.findAll(keys.map { it.metadataId }).associateBy { it.versionId }

    private fun WantedItemRow.isAvailable(now: Instant): Boolean = availableAt?.let { it <= now } == true

    /** What happened before doesn't count anymore, as a person wants the movie now. */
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
    WantedSearchResult(this?.seenCount ?: 0, this?.topReason, isUnanswered = isMissing)
