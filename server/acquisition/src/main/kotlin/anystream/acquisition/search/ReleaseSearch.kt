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

import anystream.acquisition.download.toModel
import anystream.acquisition.provider.EnabledReleaseProvider
import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.provider.ReleaseProviderException
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.provider.toModel
import anystream.di.ServerScope
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.RequestPurpose
import anystream.models.SearchCategory
import anystream.models.api.AcquisitionTarget
import anystream.models.api.SearchedProvider
import anystream.models.api.SearchedProviderState
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** For all requests to one site, and the time between them. As all sites are asked at once, a search takes about as long. */
private val SITE_TIME = 30.seconds

/** When nobody waits for it. The time counts in which requests of people go first. */
private val BACKGROUND_SITE_TIME = 3.minutes

/** Nobody looks at more, and all of them are compared with the title. */
private const val MAX_RESULTS_OF_SITE = 500

private val logger = LoggerFactory.getLogger(ReleaseSearch::class.java)

/** What to search, for a title or for a text. */
class ReleaseSearchRequest(
    /** Its version decides about the quality. */
    val target: AcquisitionTarget? = null,
    /** Is searched instead of the names and ids of the title. */
    val text: String? = null,
    val category: SearchCategory? = null,
    /** Empty for all that are on. */
    val providerIds: Set<ReleaseProviderId> = emptySet(),
    /** Who picks from the results. Rules about time and monitoring only apply to [ChosenBy.SERVER]. */
    val chosenBy: ChosenBy = ChosenBy.PERSON,
    /** What the person can see who waits for it. */
    val access: ContentAccess = ContentAccess.All,
    /** Of the requests, as people can use more of the limits of a site. */
    val purpose: RequestPurpose = RequestPurpose.PERSON,
    /** Whether the title is also searched by its other names, which takes more requests. */
    val usesOtherNames: Boolean = true,
)

class ReleaseSearchState(
    val providers: List<SearchedProvider>,
    /** The best one first. */
    val releases: List<SearchedRelease>,
    val isRunning: Boolean,
    /** What the order comes from. Null without a title, and for a profile of an older version. */
    val policyName: String? = null,
)

/** Asks all sites at the same time, checks their results and brings them into an order. Doesn't download anything. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseSearch(
    private val providers: ReleaseProviders,
    private val judges: ReleaseJudges,
) {
    /**
     * Emits whenever a site has found something, and ends with a state that isn't running anymore. Slow sites don't hold up the
     * others. Throws an [anystream.acquisition.AcquisitionException] when nothing can be downloaded for the target.
     */
    fun search(request: ReleaseSearchRequest): Flow<ReleaseSearchState> =
        channelFlow {
            val judge = judges.load(request.target, request.access, request.chosenBy)
            val sites = providers.findEnabled(request.purpose).filter { request.providerIds.isEmpty() || it.id in request.providerIds }
            val results = SearchResults(judge, sites) { send(it) }
            results.publish()
            val siteTime = if (request.purpose == RequestPurpose.PERSON) SITE_TIME else BACKGROUND_SITE_TIME
            val searches = sites.associateWith { site ->
                if (site.problem == null) SearchQueries(site.provider.abilities, request, judge.subject).create() else emptyList()
            }
            coroutineScope {
                for ((site, steps) in searches) {
                    if (steps.isEmpty()) {
                        results.end(site, SearchedProviderState.SKIPPED, site.problem, site.pausedUntil)
                    } else {
                        // Accounts at the same site take turns, so each of them would only have a part of the time.
                        val sharingCount = searches.count { it.value.isNotEmpty() && it.key.host != null && it.key.host == site.host }
                        launch { ask(site, steps, results, siteTime * sharingCount.coerceAtLeast(1)) }
                    }
                }
            }
            results.finish()
        }

    /** What it found before a problem still counts. */
    private suspend fun ask(
        site: EnabledReleaseProvider,
        steps: List<SearchStep>,
        results: SearchResults,
        siteTime: Duration,
    ) {
        val problem = try {
            val isDone = withTimeoutOrNull(siteTime) {
                askAll(site, steps, results)
                true
            }
            if (isDone == null) ProviderProblem.TOO_SLOW else null
        } catch (e: ReleaseProviderException) {
            e.problem.toModel()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Without the message, which can have an address with a key.
            logger.warn("{} couldn't be searched: {}", site.provider.name, e::class.simpleName)
            ProviderProblem.UNEXPECTED_ANSWER
        }
        results.end(site, if (problem == null) SearchedProviderState.DONE else SearchedProviderState.FAILED, problem)
    }

    private suspend fun askAll(
        site: EnabledReleaseProvider,
        steps: List<SearchStep>,
        results: SearchResults,
    ) {
        for (step in steps) {
            for (query in step.queries) {
                var emptyCount = 0
                for (page in 1..query.pages) {
                    val found = site.provider.search(query.create(page))
                    val isNew = results.add(site, found.releases)
                    // Nothing of a page can fit, although there is more. Some give the last page again and again.
                    if (found.releases.isEmpty()) emptyCount++
                    if (!found.hasMore || (!isNew && found.releases.isNotEmpty()) || emptyCount > MAX_EMPTY_PAGES) break
                }
            }
            if (results.hasGood(site.id)) return
        }
    }
}

/** What all sites have found until now. */
private class SearchResults(
    private val judge: ReleaseJudge,
    sites: List<EnabledReleaseProvider>,
    private val send: suspend (ReleaseSearchState) -> Unit,
) {
    /** Later states must not be sent before older ones. */
    private val mutex = Mutex()
    private val statuses = sites.associateTo(LinkedHashMap()) {
        it.id to SearchedProvider(it.id, it.provider.name, SearchedProviderState.RUNNING)
    }
    private val locations = mutableListOf<LocatedRelease>()
    private val groups = GroupedReleases()
    private var releases = mapOf<String, SearchedRelease>()

    suspend fun publish() = mutex.withLock { sendState(isRunning = true) }

    suspend fun finish() = mutex.withLock { sendState(isRunning = false) }

    /** Returns false when it had all of them already. */
    suspend fun add(
        site: EnabledReleaseProvider,
        matches: List<ReleaseMatch>,
    ): Boolean =
        mutex.withLock {
            val known = locations.filter { it.providerId == site.id }.map { it.match.id }.toMutableSet()
            val free = (MAX_RESULTS_OF_SITE - known.size).coerceAtLeast(0)
            val new = matches.filter { known.add(it.id) }.take(free).map { site.locate(it) }
            if (new.isEmpty()) return@withLock false
            locations += new
            groups.addAll(new)
            val merged = groups.results()
            val changed = if (judge.compare(new)) merged.keys else new.map { it.key }.toSet()
            releases = releases + merged.filterKeys { it in changed }.mapValues {
                currentCoroutineContext().ensureActive()
                judge.judge(it.value)
            }
            sendState(isRunning = true)
            true
        }

    /** Other queries would only find more of the same. */
    suspend fun hasGood(id: ReleaseProviderId): Boolean =
        mutex.withLock {
            releases.values.any { release ->
                release.isGood && !release.isUpToPerson && release.decision?.score?.hasAllImproved != false &&
                    release.locations.any { it.providerId == id }
            }
        }

    suspend fun end(
        site: EnabledReleaseProvider,
        state: SearchedProviderState,
        problem: ProviderProblem? = null,
        pausedUntil: Instant? = null,
    ) = mutex.withLock {
        statuses[site.id] = SearchedProvider(site.id, site.provider.name, state, problem = problem, pausedUntil = pausedUntil)
        sendState(isRunning = true)
    }

    private suspend fun sendState(isRunning: Boolean) {
        val counts = locations.groupingBy { it.providerId }.eachCount()
        val providers = statuses.values.map {
            SearchedProvider(it.id, it.name, it.state, counts[it.id] ?: 0, it.problem, it.pausedUntil)
        }
        send(ReleaseSearchState(providers, judge.sort(releases.values), isRunning, judge.policyName))
    }
}

internal fun EnabledReleaseProvider.locate(match: ReleaseMatch): LocatedRelease =
    LocatedRelease(id, provider.name, provider.protocol.toModel(), rules, match)
