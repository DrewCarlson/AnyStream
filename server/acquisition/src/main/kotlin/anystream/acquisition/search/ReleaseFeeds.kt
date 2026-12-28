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

import anystream.acquisition.automation.AutomationState
import anystream.acquisition.decision.PASSING_REASONS
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.provider.EnabledReleaseProvider
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.provider.ReleaseProviderException
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.tracking.cleanReleaseTitle
import anystream.acquisition.wanted.NEW_FOR
import anystream.acquisition.wanted.WantedDownloads
import anystream.db.MetadataDao
import anystream.db.ReleaseFeedDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.ReleaseFeedRow
import anystream.models.ReleaseProviderId
import anystream.models.RequestPurpose
import anystream.models.SearchCategory
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionTarget
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val INTERVAL = 15.minutes
private const val MAX_PAGES = 10

/** With the time between its requests, as other searches can go before them. */
private val SITE_TIME = 3.minutes

/** The time in which movies are searched that releases can be missing of. */
private val GAP_TIME = 24.hours

/** A release that has just appeared can still get more seeders. */
private val SEEDER_WAIT = 1.hours

/** Also for a good reason, no movie is searched again earlier. */
private val SEARCH_DISTANCE = 24.hours

/** When a movie isn't released yet, its releases are too early as well. */
private val EARLY_REASONS = setOf(RefusalReason.NOT_AVAILABLE_YET, RefusalReason.PUBLISHED_TOO_EARLY)

/** Reads what is new on the sites, and finds the releases of wanted movies there. That takes far fewer requests than searches. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseFeeds(
    private val providers: ReleaseProviders,
    private val clients: DownloadClients,
    private val automation: AutomationState,
    private val judges: ReleaseJudges,
    private val downloads: WantedDownloads,
    private val feedDao: ReleaseFeedDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val metadataDao: MetadataDao,
    private val searchDao: TitleSearchDao,
    private val clock: Clock,
) {
    /** What a site had on its newest pages. */
    private class Reading(
        val site: EnabledReleaseProvider,
        val feed: ReleaseFeedRow?,
        /** The newest one first. */
        val matches: List<ReleaseMatch>,
        /** Whether there can be releases that nobody has seen. */
        val hasGap: Boolean,
    ) {
        val newMatches: List<ReleaseMatch> = matches.filter { it.id !in feed?.knownIds.orEmpty() }
    }

    private class Movie(
        val version: WantedVersionRow,
        val item: WantedItemRow,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val parser = ReleaseParser(clock)
    private val running = Mutex()

    /** Also those without an answer, which aren't asked more often either. */
    private val triedAt = ConcurrentHashMap<ReleaseProviderId, Instant>()

    /**
     * One round over all sites that are due.
     *
     * @param all also those that were read shortly before.
     */
    suspend fun run(all: Boolean = false) =
        running.withLock {
            val wanted = findWanted()
            if (wanted.isEmpty()) return@withLock
            val feeds = findFeeds()
            val sites = findSites().filter { all || findDueTime(it, feeds[it.id]) <= clock.now() }
            if (sites.isEmpty()) return@withLock
            // The best release can be on the slowest site.
            val readings = coroutineScope { sites.map { async { read(it, feeds[it.id]) } }.awaitAll() }.filterNotNull()
            choose(readings, wanted)
            // Somebody has paused it meanwhile, so these are new again when it goes on.
            if (automation.findGeneralObstacle() != null) return@withLock
            if (readings.any { it.hasGap }) spreadSearches()
            // Only now, so that nothing is missed when the server stops before.
            readings.forEach { save(it) }
        }

    /** How long to wait for the next round, null when nothing is read at the moment. */
    suspend fun findWait(): Duration? {
        if (findWanted().isEmpty()) return null
        val feeds = findFeeds()
        val next = findSites().minOfOrNull { findDueTime(it, feeds[it.id]) } ?: return null
        return (next - clock.now()).coerceAtLeast(Duration.ZERO)
    }

    /** The movies that somebody waits for. Empty when nothing could be done with a release. */
    private suspend fun findWanted(): Map<MetadataId, List<WantedVersionRow>> {
        if (automation.findGeneralObstacle() != null || clients.findEnabled().isEmpty()) return emptyMap()
        return wantedDao
            .findMovies()
            .associate { movie -> movie.title.metadataId to movie.versions.filter { it.isMonitored == true || it.managedBy != null } }
            .filterValues { it.isNotEmpty() }
    }

    private suspend fun findSites(): List<EnabledReleaseProvider> =
        providers.findEnabled(RequestPurpose.FEED).filter {
            it.problem == null && ReleaseCategory.MOVIES in it.provider.abilities.latestCategories
        }

    private suspend fun findFeeds(): Map<ReleaseProviderId, ReleaseFeedRow> =
        feedDao.findAll().filter { it.category == SearchCategory.MOVIES }.associateBy { it.providerId }

    /** Every site has its own minute, so that not all of them are asked at once. */
    private fun findDueTime(
        site: EnabledReleaseProvider,
        feed: ReleaseFeedRow?,
    ): Instant {
        val now = clock.now()
        // One in the future comes from a wrong clock.
        val last = listOfNotNull(feed?.readAt, triedAt[site.id]).filter { it <= now }.maxOrNull() ?: return now
        val interval = INTERVAL.inWholeMilliseconds
        val offset = site.id.hashCode().mod(interval)
        val round = (last.toEpochMilliseconds() - offset).floorDiv(interval) + 1
        return Instant.fromEpochMilliseconds(0) + (round * interval + offset).milliseconds
    }

    /** Null when it has nothing. An empty answer is more likely a problem of the site. */
    private suspend fun read(
        site: EnabledReleaseProvider,
        feed: ReleaseFeedRow?,
    ): Reading? {
        triedAt[site.id] = clock.now()
        val known = feed?.knownIds.orEmpty().toSet()
        val hasPages = site.provider.abilities.hasLatestPages
        val pages = if (known.isEmpty() || !hasPages) 1 else MAX_PAGES
        val matches = LinkedHashMap<String, ReleaseMatch>()
        // Until everything was read. If it were read again instead, a site with much new would never get to the end.
        var hasGap = true
        try {
            withTimeoutOrNull(SITE_TIME) {
                for (page in 1..pages) {
                    val found = site.provider.findLatest(ReleaseCategory.MOVIES, page)
                    val added = found.filter { matches.putIfAbsent(it.id, it) == null }
                    // Some give the last page again and again.
                    if (added.isEmpty() || found.any { it.id in known }) {
                        hasGap = false
                        break
                    }
                }
                if (pages < MAX_PAGES) hasGap = false
            }
        } catch (_: ReleaseProviderException) {
            // It's known already, and the pages before still count.
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Without the message, which can have an address with a key.
            logger.warn("The newest releases of {} couldn't be read: {}", site.provider.name, e::class.simpleName)
        }
        if (matches.isEmpty()) return null
        return Reading(site, feed, matches.values.toList(), hasGap)
    }

    private suspend fun choose(
        readings: List<Reading>,
        wanted: Map<MetadataId, List<WantedVersionRow>>,
    ) {
        if (readings.all { it.newMatches.isEmpty() }) return
        val index = WantedIndex.load(wanted.keys, metadataDao, searchDao)
        val hits = HashMap<MetadataId, MutableList<LocatedRelease>>()
        for (reading in readings) {
            for (match in reading.newMatches) {
                val name = cleanReleaseTitle(match.title)?.let(parser::parse)
                index.find(match, name).forEach { id -> hits.getOrPut(id, ::mutableListOf) += reading.site.locate(match) }
            }
        }
        if (hits.isEmpty()) return
        val items = itemDao.findAll(hits.keys).associateBy { it.versionId to it.metadataId }
        val movies = hits.keys
            .flatMap { id -> wanted.getValue(id).mapNotNull { version -> items[version.id to id]?.let { Movie(version, it) } } }
            // They can take the last free places.
            .sortedWith(compareBy({ downloads.isOld(it.item) }, { it.item.metadataId.value }))
        val round = judges.openRound()
        for (movie in movies) {
            try {
                choose(movie, hits.getValue(movie.item.metadataId), round)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                // A planned search can still find them.
                logger.error("New releases of the movie {} couldn't be used", movie.item.metadataId, e)
            }
        }
    }

    private suspend fun choose(
        movie: Movie,
        locations: List<LocatedRelease>,
        round: JudgingRound,
    ) {
        val target = AcquisitionTarget(movie.item.metadataId, versionId = movie.version.id)
        val judge = judges.load(target, ContentAccess.All, ChosenBy.SERVER, round = round)
        val releases = judge.sort(locations.merge().values.map(judge::judge))
        val good = releases.filter { it.isGood }
        when {
            good.isNotEmpty() -> downloads.offer(movie.version, movie.item, good, judge, AcquisitionStart.FEED)
            releases.any { it.isEarly } -> rememberEarlyRelease(movie)
            releases.any { it.lasting == setOf(RefusalReason.TOO_FEW_SEEDERS) } -> searchLater(movie)
        }
    }

    private suspend fun rememberEarlyRelease(movie: Movie) {
        itemDao.update(movie.version.id, movie.item.metadataId) { it.copy(earlyReleaseAt = it.earlyReleaseAt ?: clock.now()) }
    }

    private suspend fun searchLater(movie: Movie) {
        if (!movie.version.isSearched) return
        val now = clock.now()
        itemDao.update(movie.version.id, movie.item.metadataId) { item ->
            val last = item.lastSearchAt?.takeIf { it <= now }
            val isTooSoon = last != null && now - last < SEARCH_DISTANCE
            if (isTooSoon) item else item.searchBy(now + SEEDER_WAIT)
        }
    }

    /** Movies whose releases can be among those that nobody has seen. Older ones have their own plan. */
    private suspend fun spreadSearches() {
        val now = clock.now()
        val searched = wantedDao
            .findMovies()
            .flatMap { it.versions }
            .filter { it.isSearched }
            .map { it.id }
            .toSet()
        val items = itemDao.findAll().filter { item ->
            val availableAt = item.availableAt
            item.versionId in searched && item.fileState == WantedFileState.NONE &&
                availableAt != null && availableAt <= now && now - availableAt <= NEW_FOR
        }
        items.forEachIndexed { index, item ->
            val at = now + GAP_TIME * (index + 1) / items.size
            // A site can have more than its pages show every time.
            val earliest = item.lastSearchAt?.takeIf { it <= now }?.let { it + SEARCH_DISTANCE }
            itemDao.update(item.versionId, item.metadataId) { it.searchBy(maxOf(at, earliest ?: at)) }
        }
    }

    private suspend fun save(reading: Reading) {
        val ids = (reading.matches.map { it.id } + reading.feed?.knownIds.orEmpty()).distinct()
        feedDao.save(ReleaseFeedRow(reading.site.id, SearchCategory.MOVIES, ids, clock.now()))
    }
}

/** Whether searches are planned for it. */
internal val WantedVersionRow.isSearched: Boolean get() = isMonitored == true && managedBy == null

private fun WantedItemRow.searchBy(time: Instant) = copy(nextSearchAt = minOf(nextSearchAt ?: time, time))

/** What speaks against it and doesn't go away by itself. */
private val SearchedRelease.lasting: Set<RefusalReason?> get() = refusals.map { it.reason }.filterNot { it in PASSING_REASONS }.toSet()

/** Whether only the time speaks against it. */
private val SearchedRelease.isEarly: Boolean
    get() = RefusalReason.NOT_AVAILABLE_YET in lasting && EARLY_REASONS.containsAll(lasting)
