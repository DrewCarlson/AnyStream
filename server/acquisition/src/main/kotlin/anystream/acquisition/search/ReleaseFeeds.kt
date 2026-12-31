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
import anystream.acquisition.decision.toLanguage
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
import anystream.acquisition.wanted.isWanted
import anystream.db.AutomationStateDao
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
import anystream.models.ReleaseNumbering
import anystream.models.ReleaseProviderId
import anystream.models.RequestPurpose
import anystream.models.SearchCategory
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

/** Files are only known a bit after their import, so those from right before the last round count as well. */
private val IMPORT_OVERLAP = 15.minutes

/** With the time between its requests, as other searches can go before them. */
private val SITE_TIME = 3.minutes

/** The time in which movies and episodes are searched that releases can be missing of. */
private val GAP_TIME = 24.hours

/** A release that has just appeared can still get more seeders. */
private val SEEDER_WAIT = 1.hours

/** Also for a good reason, nothing is searched again earlier. */
private val SEARCH_DISTANCE = 24.hours

/** When something isn't released yet, its releases are too early as well. */
private val EARLY_REASONS = setOf(RefusalReason.NOT_AVAILABLE_YET, RefusalReason.PUBLISHED_TOO_EARLY)

/** What is read, and how it's stored. */
private val CATEGORIES = mapOf(
    ReleaseCategory.MOVIES to SearchCategory.MOVIES,
    ReleaseCategory.SHOWS to SearchCategory.SHOWS,
    ReleaseCategory.ANIME to SearchCategory.ANIME,
)

/** Reads what is new on the sites, and finds the releases of wanted titles there. That takes far fewer requests than searches. */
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
    private val automationDao: AutomationStateDao,
    private val statistics: GroupStatistics,
    private val clock: Clock,
) {
    /** What somebody waits for. */
    private class Wanted(
        val movies: Map<MetadataId, List<WantedVersionRow>>,
        val shows: Map<MetadataId, List<WantedVersionRow>>,
        val hasAnime: Boolean,
    ) {
        val titles = movies + shows
        val categories: List<ReleaseCategory> = buildList {
            if (movies.isNotEmpty()) add(ReleaseCategory.MOVIES)
            if (shows.isNotEmpty()) add(ReleaseCategory.SHOWS)
            if (hasAnime) add(ReleaseCategory.ANIME)
        }
    }

    /**
     * One list of a site.
     *
     * @property categories that are in it, more than one only when the site has the same list for all of them.
     */
    private class Source(
        val site: EnabledReleaseProvider,
        val categories: List<ReleaseCategory>,
        /** Null when it was never read. */
        val feed: ReleaseFeedRow?,
    ) {
        val category = categories.first()
        val key = site.id to category

        /** Null when both can be in it, and the release doesn't say what it is. */
        fun hasShow(match: ReleaseMatch): Boolean? =
            when (if (categories.size == 1 && category != ReleaseCategory.ANIME) category else match.category) {
                ReleaseCategory.MOVIES -> false
                ReleaseCategory.SHOWS -> true
                else -> null
            }
    }

    /** What a site had on its newest pages. */
    private class Reading(
        val source: Source,
        /** The newest one first. */
        val matches: List<ReleaseMatch>,
        /** Whether there can be releases that nobody has seen. */
        val hasGap: Boolean,
    ) {
        val site = source.site
        val newMatches: List<ReleaseMatch> = matches.filter { it.id !in source.feed?.knownIds.orEmpty() }
    }

    /** A movie, or a show with its episodes. */
    private class Title(
        val version: WantedVersionRow,
        val items: List<WantedItemRow>,
    ) {
        val id = version.metadataId
        val movie = items.singleOrNull()?.takeIf { it.metadataId == id }
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val parser = ReleaseParser(clock)
    private val running = Mutex()

    /** Also those without an answer, which aren't asked more often either. */
    private val triedAt = ConcurrentHashMap<Pair<ReleaseProviderId, ReleaseCategory>, Instant>()

    /**
     * One round over all sites that are due.
     *
     * @param all also those that were read shortly before.
     */
    suspend fun run(all: Boolean = false) =
        running.withLock {
            val startedAt = clock.now()
            val wanted = findWanted() ?: return@withLock
            val sources = findSources(wanted).filter { all || findDueTime(it) <= clock.now() }
            if (sources.isEmpty()) return@withLock
            // The best release can be on the slowest site.
            val readings = coroutineScope { sources.map { async { read(it) } }.awaitAll() }.filterNotNull()
            choose(readings, wanted)
            statistics.save()
            // Somebody has paused it meanwhile, so these are new again when it goes on.
            if (automation.findGeneralObstacle() != null) return@withLock
            if (readings.any { it.hasGap }) spreadSearches()
            // Only now, so that nothing is missed when the server stops before.
            readings.forEach { save(it, startedAt) }
        }

    /** How long to wait for the next round, null when nothing is read at the moment. */
    suspend fun findWait(): Duration? {
        val wanted = findWanted() ?: return null
        val next = findSources(wanted).minOfOrNull(::findDueTime) ?: return null
        return (next - clock.now()).coerceAtLeast(Duration.ZERO)
    }

    /** Null when nobody waits for anything, or nothing could be done with a release. */
    private suspend fun findWanted(): Wanted? {
        if (automation.findGeneralObstacle() != null || clients.findEnabled().isEmpty()) return null
        val requested = automationDao.findRequestedVersions()
        val only = automation.findOnlyVersions()
        val titles = wantedDao
            .findAllWanted()
            .map { title ->
                title.title to title.versions.filter { version ->
                    if (only ==
                        null
                    ) {
                        isWanted(version, item = null) || version.managedBy != null || version.id in requested
                    } else {
                        version.id in only
                    }
                }
            }.filter { (_, versions) -> versions.isNotEmpty() }
        if (titles.isEmpty()) return null
        val movieIds = wantedDao.findMovies().map { it.title.metadataId }.toSet()
        val (movies, shows) = titles.partition { (title, _) -> title.metadataId in movieIds }
        val ids = titles.map { (title, _) -> title.metadataId }
        val anime = searchDao.findAnimeStates(ids)
        val languages = searchDao.findInfos(ids).associate { it.metadataId to toLanguage(it.originalLanguage) }
        return Wanted(
            movies = movies.associate { (title, versions) -> title.metadataId to versions },
            shows = shows.associate { (title, versions) -> title.metadataId to versions },
            // Sites can list anime apart from others, whatever its releases are numbered like.
            hasAnime = titles.any { (title, _) ->
                val id = title.metadataId
                title.numbering == ReleaseNumbering.ABSOLUTE || anime.getValue(id).canBeListedAsAnime(languages[id])
            },
        )
    }

    private suspend fun findSources(wanted: Wanted): List<Source> {
        val feeds = feedDao.findAll().associateBy { it.providerId to it.category }
        return providers
            .findEnabled(RequestPurpose.FEED)
            .filter { it.problem == null }
            .flatMap { site ->
                val abilities = site.provider.abilities
                val categories = wanted.categories.filter { it in abilities.latestCategories }
                when {
                    categories.isEmpty() -> emptyList()
                    abilities.hasOneLatestList -> listOf(categories)
                    else -> categories.map(::listOf)
                }.map { read ->
                    val feed = read.mapNotNull { feeds[site.id to CATEGORIES.getValue(it)] }.maxByOrNull { it.readAt }
                    Source(site, read, feed)
                }
            }
    }

    /** Every site has its own minute, so that not all of them are asked at once. */
    private fun findDueTime(source: Source): Instant {
        val now = clock.now()
        // One in the future comes from a wrong clock.
        val last = listOfNotNull(source.feed?.readAt, triedAt[source.key]).filter { it <= now }.maxOrNull() ?: return now
        val interval = INTERVAL.inWholeMilliseconds
        val offset = source.site.id
            .hashCode()
            .mod(interval)
        val round = (last.toEpochMilliseconds() - offset).floorDiv(interval) + 1
        return Instant.fromEpochMilliseconds(0) + (round * interval + offset).milliseconds
    }

    /** Null when it has nothing. An empty answer is more likely a problem of the site. */
    private suspend fun read(source: Source): Reading? {
        val site = source.site
        triedAt[source.key] = clock.now()
        val known = source.feed
            ?.knownIds
            .orEmpty()
            .toSet()
        val hasPages = site.provider.abilities.hasLatestPages
        val pages = if (known.isEmpty() || !hasPages) 1 else MAX_PAGES
        val matches = LinkedHashMap<String, ReleaseMatch>()
        // Until everything was read. If it were read again instead, a site with much new would never get to the end.
        var hasGap = true
        try {
            withTimeoutOrNull(SITE_TIME) {
                var emptyCount = 0
                for (page in 1..pages) {
                    val latest = site.provider.findLatest(source.category, page)
                    val found = latest.releases
                    val added = found.filter { matches.putIfAbsent(it.id, it) == null }
                    if (found.isEmpty()) emptyCount++
                    // Some give the last page again and again. Nothing of a page can fit, although there is more.
                    val isLast = !latest.hasMore || (added.isEmpty() && found.isNotEmpty())
                    if (isLast || found.any { it.id in known }) {
                        hasGap = false
                        break
                    }
                    // What is behind them stays unseen.
                    if (emptyCount > MAX_EMPTY_PAGES) break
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
        return Reading(source, matches.values.toList(), hasGap)
    }

    private suspend fun choose(
        readings: List<Reading>,
        wanted: Wanted,
    ) {
        // A release that wasn't needed yet can replace a file that has come since.
        val improvable = readings
            .mapNotNull { reading -> reading.source.feed?.let { it.startedAt ?: it.readAt } }
            .minOrNull()
            ?.let { itemDao.findImprovableSince(it - IMPORT_OVERLAP) }
            .orEmpty()
        if (improvable.isEmpty() && readings.all { it.newMatches.isEmpty() }) return
        val index = WantedIndex.load(wanted.titles.keys, metadataDao, searchDao)
        val hits = HashMap<MetadataId, MutableList<LocatedRelease>>()
        for (reading in readings) {
            val new = reading.newMatches.map { it.id }.toSet()
            for (match in if (improvable.isEmpty()) reading.newMatches else reading.matches) {
                val name = cleanReleaseTitle(match.title)?.let(parser::parse)
                // Some sites have music and programs in the same list, whose groups make no movies.
                val isVideo = match.category == null || match.category in CATEGORIES
                if (match.id in new && isVideo) name?.let(statistics::add)
                for (id in index.find(match, name, reading.source.hasShow(match))) {
                    if (match.id in new || id in improvable) hits.getOrPut(id, ::mutableListOf) += reading.site.locate(match)
                }
            }
        }
        if (hits.isEmpty()) return
        val titles = findTitles(hits.keys, wanted)
            // They can take the last free places.
            .sortedWith(compareBy({ it.items.all(downloads::isOld) }, { it.id.value }))
        val round = judges.openRound()
        for (title in titles) {
            // Some sites have the same one in several categories.
            val locations = hits.getValue(title.id).distinctBy { it.providerId to it.match.id }
            try {
                if (title.movie == null) chooseEpisodes(title, locations, round) else choose(title, title.movie, locations, round)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                // A planned search can still find them.
                logger.error("New releases of the title {} couldn't be used", title.id, e)
            }
        }
    }

    private suspend fun findTitles(
        ids: Set<MetadataId>,
        wanted: Wanted,
    ): List<Title> {
        val versions = ids.flatMap { wanted.titles.getValue(it) }
        // The episodes are only loaded for shows that have a hit.
        val items = itemDao.findByVersions(versions.map { it.id }).groupBy { it.versionId }
        return versions.mapNotNull { version ->
            val isMovie = version.metadataId in wanted.movies
            val present = items[version.id].orEmpty().filter { (it.metadataId == version.metadataId) == isMovie }
            if (present.isEmpty()) null else Title(version, present)
        }
    }

    private suspend fun choose(
        title: Title,
        movie: WantedItemRow,
        locations: List<LocatedRelease>,
        round: JudgingRound,
    ) {
        val target = AcquisitionTarget(title.id, versionId = title.version.id)
        val judge = judges.load(target, ContentAccess.All, ChosenBy.SERVER, round = round)
        val releases = judge.sort(locations.merge().values.map(judge::judge))
        val good = releases.filter { it.isGood }
        when {
            good.isNotEmpty() -> downloads.offer(title.version, movie, good, judge, AcquisitionStart.FEED)
            releases.any { it.isEarly } -> rememberEarlyRelease(title.version, setOf(movie.metadataId))
            releases.any { it.hasFewSeeders } -> searchLater(title.version, setOf(movie.metadataId))
        }
    }

    private suspend fun chooseEpisodes(
        title: Title,
        locations: List<LocatedRelease>,
        round: JudgingRound,
    ) {
        val offered = downloads.offerEpisodes(title.version, title.items, locations, AcquisitionStart.FEED, round = round)
        statistics.addDelays(offered.releases, title.items.associate { it.metadataId to it.availableAt })
        val left = offered.releases.filter { !it.isGood }
        val early = left.filter { it.isEarly }.findItems() - offered.items
        rememberEarlyRelease(title.version, early)
        searchLater(title.version, left.filter { it.hasFewSeeders }.findItems() - offered.items - early)
    }

    private fun List<SearchedRelease>.findItems(): Set<MetadataId> = flatMap { it.decision?.items.orEmpty() }.toSet()

    private suspend fun rememberEarlyRelease(
        version: WantedVersionRow,
        itemIds: Set<MetadataId>,
    ) = itemIds.forEach { id ->
        itemDao.update(version.id, id) { it.copy(earlyReleaseAt = it.earlyReleaseAt ?: clock.now()) }
    }

    private suspend fun searchLater(
        version: WantedVersionRow,
        itemIds: Set<MetadataId>,
    ) {
        if (version.managedBy != null) return
        val now = clock.now()
        for (id in itemIds) {
            itemDao.update(version.id, id) { item ->
                val last = item.lastSearchAt?.takeIf { it <= now }
                val isTooSoon = last != null && now - last < SEARCH_DISTANCE
                if (isTooSoon || !isWanted(version, item)) item else item.searchBy(now + SEEDER_WAIT)
            }
        }
    }

    /** Movies and episodes whose releases can be among those that nobody has seen. Older ones have their own plan. */
    private suspend fun spreadSearches() {
        val now = clock.now()
        val items = automationDao.findNewMissing(now - NEW_FOR, now)
        items.forEachIndexed { index, item ->
            val at = now + GAP_TIME * (index + 1) / items.size
            // A site can have more than its pages show every time.
            val earliest = item.lastSearchAt?.takeIf { it <= now }?.let { it + SEARCH_DISTANCE }
            itemDao.update(item.versionId, item.metadataId) { it.searchBy(maxOf(at, earliest ?: at)) }
        }
    }

    private suspend fun save(
        reading: Reading,
        startedAt: Instant,
    ) {
        val source = reading.source
        val ids = (reading.matches.map { it.id } + source.feed?.knownIds.orEmpty()).distinct()
        for (category in source.categories) {
            feedDao.save(ReleaseFeedRow(source.site.id, CATEGORIES.getValue(category), ids, readAt = clock.now(), startedAt))
        }
    }
}

/** Whether searches are planned for it. */
internal val WantedVersionRow.isSearched: Boolean get() = isWanted(this, item = null) && managedBy == null

private fun WantedItemRow.searchBy(time: Instant) = copy(nextSearchAt = minOf(nextSearchAt ?: time, time))

/** What speaks against it and doesn't go away by itself. */
private val SearchedRelease.lasting: Set<RefusalReason?> get() = refusals.map { it.reason }.filterNot { it in PASSING_REASONS }.toSet()

/** Whether only the time speaks against it. */
private val SearchedRelease.isEarly: Boolean
    get() = RefusalReason.NOT_AVAILABLE_YET in lasting && EARLY_REASONS.containsAll(lasting)

private val SearchedRelease.hasFewSeeders: Boolean get() = lasting == setOf(RefusalReason.TOO_FEW_SEEDERS)
