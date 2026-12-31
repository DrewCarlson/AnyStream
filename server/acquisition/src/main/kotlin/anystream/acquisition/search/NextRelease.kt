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
import anystream.acquisition.SecretStore
import anystream.acquisition.automation.AutomationGate
import anystream.acquisition.automation.DownloadPlaces
import anystream.acquisition.automation.StartCost
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.provider.EnabledReleaseProvider
import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.RequestCheck
import anystream.acquisition.wanted.isWanted
import anystream.db.ReleaseSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.PresentFileVersion
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchResultRow
import anystream.models.ReleaseSearchRow
import anystream.models.StartObstacle
import anystream.models.WantedFileState
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.SearchedProviderState
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** With the first one. */
const val MAX_RELEASE_ATTEMPTS = 5

/** Failed downloads that stay in their client, for example because they are private, would fill the disk otherwise. */
private const val MAX_KEPT_RELEASES = 2

private val ROUND_WAIT = 5.minutes

/** Older results may not have any sources anymore, and there can be better ones. */
private val RESULT_AGE = 24.hours

/** Nobody expects a download after so long without any. */
private val MAX_WAIT = 24.hours

/** Until the episodes of a pack are searched one by one. */
private val SINGLE_SEARCH_WAIT = 1.hours

/** A stored search without a download was left behind by a crash. */
private val UNUSED_AGE = 1.hours

/** These end by themselves or soon after a person has looked. With all others, the server shouldn't download anything anymore. */
private val PASSING_OBSTACLES = setOf(StartObstacle.PAUSED, StartObstacle.STOPPED, StartObstacle.CLOCK_WRONG)

/** The site doesn't have it anymore, or something else, or only gives it to a person. */
private val LOST_PROBLEMS = setOf(ProviderProblem.NOT_FOUND, ProviderProblem.UNEXPECTED_ANSWER, ProviderProblem.THANKS_NEEDED)

/**
 * Downloads the next result of a search when a release turned out to be bad. It never removes or replaces a file itself, that is
 * up to the import.
 *
 * What nobody has asked for isn't searched again here, as that is planned for each title anyway.
 */
@SingleIn(ServerScope::class)
@Inject
class NextRelease(
    private val dao: ReleaseSearchDao,
    private val states: AcquisitionStates,
    private val providers: ReleaseProviders,
    private val search: ReleaseSearch,
    private val judges: ReleaseJudges,
    private val queue: AcquisitionQueue,
    private val gate: AutomationGate,
    private val requestCheck: RequestCheck,
    private val places: DownloadPlaces,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val secrets: SecretStore,
    private val clock: Clock,
) {
    /** What still has to be downloaded, and the outcome when nothing may be now. */
    private class Need(
        val judge: ReleaseJudge,
        val items: List<MetadataId>,
        val obstacle: Outcome? = null,
    )

    private enum class Outcome {
        /** Another release is loading. */
        DONE,

        /** The title has something else by now, or is gone. */
        NOT_NEEDED,

        /** There is no other release. */
        GIVE_UP,

        /** Something has to work again first. */
        WAIT,
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val running = Mutex()

    /** Since when another release is looked for, for each failed download. */
    private val waitingSince = ConcurrentHashMap<AcquisitionId, Instant>()

    /** Follows all changes. Some can be missed, so it also looks at the start and from time to time. */
    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.Default) {
            val calls = Channel<Unit>(Channel.CONFLATED)
            launch(start = CoroutineStart.UNDISPATCHED) {
                states.changes.collect { change ->
                    val acquisition = change.acquisition
                    val state = acquisition.state
                    val isOver = state.isFinal || state == AcquisitionState.SEEDING || acquisition.isSuperseded
                    if (acquisition.searchId != null && isOver) calls.trySend(Unit)
                }
            }
            while (true) {
                try {
                    run()
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    logger.error("No other releases can be tried: {}", e::class.simpleName)
                }
                withTimeoutOrNull(ROUND_WAIT) { calls.receive() }
            }
        }
    }

    /** Looks once at all downloads that need another release. One that can't be loaded now is tried again the next time. */
    suspend fun run() =
        running.withLock {
            dao.deleteEnded(clock.now() - UNUSED_AGE)
            val failed = dao.findWithoutNext()
            waitingSince.keys.retainAll(failed.map { it.id }.toSet())
            failed.forEach { follow(it) }
        }

    private suspend fun follow(failed: AcquisitionRow) {
        val searchId = failed.searchId ?: return
        val since = waitingSince.getOrPut(failed.id) { clock.now() }
        val outcome = try {
            findNext(failed, searchId)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.warn("No other release can be tried for the download {}: {}", failed.id, e::class.simpleName)
            Outcome.WAIT
        }
        val isTooLate = outcome == Outcome.WAIT && clock.now() - since >= MAX_WAIT
        val isOver = outcome == Outcome.GIVE_UP || isTooLate
        if (isOver && failed.chosenBy != ChosenBy.SERVER) {
            logger.info("There is no other release for the download {}", failed.id)
            dao.giveUp(searchId, failed.id, clock.now())
        } else if ((isOver || outcome == Outcome.NOT_NEEDED) && dao.isWithoutNext(failed.id)) {
            if (isOver) dao.find(searchId)?.let { searchEpisodesSoon(it) }
            dao.delete(searchId)
        }
    }

    /** There is no other pack, so what is missing has to come one by one. */
    private suspend fun searchEpisodesSoon(stored: ReleaseSearchRow) {
        val versionId = stored.versionId
        if (stored.itemIds.size < 2) return
        val version = wantedDao.findVersion(versionId) ?: return
        val searchAt = clock.now() + SINGLE_SEARCH_WAIT
        for (id in stored.itemIds) {
            itemDao.update(versionId, id) { item ->
                val isMissing = item.fileState != WantedFileState.GONE && item.fileState != WantedFileState.UNCLEAR
                val isDue = isWanted(version, item) && item.availableAt != null && isMissing
                if (isDue) item.copy(nextSearchAt = minOf(item.nextSearchAt ?: searchAt, searchAt)) else item
            }
        }
    }

    private suspend fun findNext(
        failed: AcquisitionRow,
        searchId: ReleaseSearchId,
    ): Outcome {
        val stored = dao.find(searchId)?.takeIf { requestCheck.areWaiting(it) } ?: return Outcome.NOT_NEEDED
        // Without a reason nobody knows whether the release is to blame.
        val isFaultOfRelease = failed.state != AcquisitionState.FAILED || failed.reason?.isFaultOfRelease == true
        if (!isFaultOfRelease || dao.countDownloads(searchId) >= MAX_RELEASE_ATTEMPTS) return Outcome.GIVE_UP
        return try {
            // Without an episode that was removed from the metadata since.
            val existing = judges.findExisting(stored.itemIds)
            if (existing.isEmpty()) return Outcome.NOT_NEEDED
            val needed = findNeeded(loadJudge(failed, stored, existing), failed, stored, existing)
            val keptCount = dao.countKept(searchId)
            val isOld = clock.now() - stored.searchedAt >= RESULT_AGE
            when {
                needed.isEmpty() -> Outcome.NOT_NEEDED

                keptCount >= MAX_KEPT_RELEASES -> Outcome.GIVE_UP

                // One that is about to be removed can still turn out to be needed.
                keptCount + dao.countRemoved(searchId) >= MAX_KEPT_RELEASES -> Outcome.WAIT

                isOld && stored.chosenBy == ChosenBy.SERVER -> Outcome.GIVE_UP

                isOld && !searchAgain(stored.copy(itemIds = needed)) -> Outcome.WAIT

                else -> tryResults(failed, stored)
            }
        } catch (e: AcquisitionException) {
            when (e.problem) {
                // The title or its library is gone, or the version isn't wanted anymore.
                AcquisitionProblem.TITLE_NOT_FOUND,
                AcquisitionProblem.EPISODES_NOT_FOUND,
                AcquisitionProblem.LIBRARY_NOT_ALLOWED,
                -> Outcome.NOT_NEEDED

                else -> throw e
            }
        }
    }

    private suspend fun loadJudge(
        failed: AcquisitionRow,
        stored: ReleaseSearchRow,
        items: List<MetadataId>,
        excludedItems: Set<MetadataId> = emptySet(),
    ): ReleaseJudge =
        judges.load(
            target = stored.copy(itemIds = items).toTarget(),
            access = ContentAccess.All,
            chosenBy = stored.picker,
            chosenOrder = failed.episodeOrder,
            firstFoundAt = stored.foundAt ?: stored.searchedAt,
            excludedItems = excludedItems,
        )

    /** Loads again what is needed. The server leaves out episodes that it isn't allowed to download anymore. */
    private suspend fun loadNeed(
        failed: AcquisitionRow,
        stored: ReleaseSearchRow,
    ): Need? {
        val existing = judges.findExisting(stored.itemIds).ifEmpty { return null }
        val judge = loadJudge(failed, stored, existing)
        val needed = findNeeded(judge, failed, stored, existing)
        if (needed.isEmpty() || stored.chosenBy != ChosenBy.SERVER) return Need(judge, needed)
        val obstacles = findObstacles(judge, needed)
        val allowed = needed.filter { it !in obstacles }
        return when {
            obstacles.values.any { it in PASSING_OBSTACLES } -> Need(judge, needed, Outcome.WAIT)

            allowed.isEmpty() -> Need(judge, needed, Outcome.NOT_NEEDED)

            // The rules count the needed ones, for example how much of a pack they are.
            allowed.size < existing.size -> Need(loadJudge(failed, stored, allowed, obstacles.keys), allowed)

            else -> Need(judge, needed)
        }
    }

    private suspend fun findObstacles(
        judge: ReleaseJudge,
        items: Collection<MetadataId>,
    ): Map<MetadataId, StartObstacle> {
        val version = checkNotNull(judge.subject).found.version ?: return items.associateWith { StartObstacle.NOT_MONITORED }
        return buildMap {
            for (id in items) gate.findObstacle(version, itemDao.find(version.id, id))?.let { put(id, it) }
        }
    }

    /**
     * Only some episodes of a season can have got a file or another download meanwhile. Without a person, those that were deleted
     * or may not be replaced since then aren't needed either, and don't hold back the others.
     */
    private fun findNeeded(
        judge: ReleaseJudge,
        failed: AcquisitionRow,
        stored: ReleaseSearchRow,
        items: List<MetadataId>,
    ): List<MetadataId> {
        val subject = checkNotNull(judge.subject)
        val needed = subject.findNeeded(items, failed.presentFiles)
        if (!subject.wanted.isShow || stored.picker == ChosenBy.PERSON) return needed
        val closed = subject.wanted.items
            .filter { it.isFileGone || it.keepsFile || it.hasUnknownFile || it.hasUnboundFile || it.isFileUnclear }
            .map { it.id }
            .toSet()
        return needed.filter { it !in closed }
    }

    /** Returns false when no site has answered. */
    private suspend fun searchAgain(stored: ReleaseSearchRow): Boolean {
        val searchedAt = clock.now()
        val result = search.search(ReleaseSearchRequest(stored.toTarget(), chosenBy = stored.picker)).last()
        if (result.providers.none { it.state == SearchedProviderState.DONE }) return false
        val releases = result.releases.filter { it.isAccepted && it.brings(stored.itemIds) }
        dao.replaceResults(stored.id, releases.toRows(stored.id, secrets), searchedAt)
        return true
    }

    private suspend fun tryResults(
        failed: AcquisitionRow,
        stored: ReleaseSearchRow,
    ): Outcome {
        val rows = dao.findResults(stored.id).filterNot { row ->
            // A torrent without sources isn't blocked as long as it's kept for its site.
            val isSame = row.infoHash?.equals(failed.infoHash, ignoreCase = true) == true ||
                (row.providerId == failed.providerId && row.releaseKey == failed.releaseKey)
            if (isSame) dao.takeResult(stored.id, row.position)
            isSame
        }
        val need = loadNeed(failed, stored) ?: return Outcome.NOT_NEEDED
        need.obstacle?.let { return it }
        val needed = need.items.ifEmpty { return Outcome.NOT_NEEDED }
        val judge = need.judge
        val purpose = findPurpose(stored.picker, AcquisitionStart.NEXT_RELEASE)
        val sites = rows
            .map { it.providerId }
            .distinct()
            .mapNotNull { providers.find(it, purpose) }
            .associateBy { it.id }
        // Decided again, as files, downloads and the profile can have changed since.
        val releases = rows
            .mapNotNull { row -> sites[row.providerId]?.let { row to judge.judge(listOf(row.toLocation(it, secrets))) } }
            .associate { (row, release) -> release to row }
        val (accepted, refused) = judge.sort(releases.keys).partition { it.isAccepted && it.brings(needed) }

        suspend fun open() = openOne(accepted.map { it to releases.getValue(it) }, rows, refused, failed, stored)
        // Before anything is loaded, which can count for a limit of the site.
        val needsPlace = stored.chosenBy == ChosenBy.SERVER && accepted.isNotEmpty()
        return if (needsPlace) places.withPlace(StartCost(isOld = false), stored.metadataId) { open() } ?: Outcome.WAIT else open()
    }

    /**
     * Downloads the first of the [accepted] ones that works.
     *
     * @param rows everything that is stored.
     */
    private suspend fun openOne(
        accepted: List<Pair<SearchedRelease, ReleaseSearchResultRow>>,
        rows: List<ReleaseSearchResultRow>,
        refused: List<SearchedRelease>,
        failed: AcquisitionRow,
        stored: ReleaseSearchRow,
    ): Outcome {
        val purpose = findPurpose(stored.picker, AcquisitionStart.NEXT_RELEASE)
        val brokenSites = mutableSetOf<ReleaseProviderId>()
        for ((release, row) in accepted) {
            if (row.providerId in brokenSites) continue
            // A person can have cancelled or resumed it meanwhile.
            if (!dao.isWithoutNext(failed.id)) return Outcome.NOT_NEEDED
            val location = release.locations.first()
            // Also after a release that a person has picked, as nobody has picked this one.
            var opened = providers.open(location, purpose, canThankAgain = false)
            if (opened is OpenedRelease.Several) {
                val file = loadNeed(failed, stored)?.judge?.chooseFile(release, location, opened.files)
                opened = file?.let { providers.open(location, purpose, canThankAgain = true, it.id) }
                    ?: OpenedRelease.Failed(ProviderProblem.NOT_FOUND)
            }
            when (opened) {
                // Nobody is there to choose one.
                is OpenedRelease.Several -> {
                    dao.takeResult(stored.id, row.position)
                }

                is OpenedRelease.Failed -> {
                    if (opened.problem in LOST_PROBLEMS) dao.takeResult(stored.id, row.position) else brokenSites += row.providerId
                }

                is OpenedRelease.Loaded -> {
                    val outcome = add(failed, stored, row, opened)
                    // Waiting for a client, this one is still the best.
                    if (outcome == Outcome.WAIT || outcome == Outcome.NOT_NEEDED) return outcome
                    rows.filter { it == row || it.isSameTorrent(row) }.forEach { dao.takeResult(stored.id, it.position) }
                    if (outcome == Outcome.DONE) return outcome
                }
            }
        }
        return if (brokenSites.isNotEmpty() || refused.any { it.canBecomeUsable }) Outcome.WAIT else Outcome.GIVE_UP
    }

    /** Returns [Outcome.GIVE_UP] when only this release can't be used. */
    private suspend fun add(
        failed: AcquisitionRow,
        stored: ReleaseSearchRow,
        row: ReleaseSearchResultRow,
        opened: OpenedRelease.Loaded,
    ): Outcome =
        judges.decide(stored.metadataId) {
            // Also when a request has ended meanwhile.
            if (!dao.isWithoutNext(failed.id)) return@decide Outcome.NOT_NEEDED
            if (!requestCheck.areWaiting(stored)) return@decide Outcome.NOT_NEEDED
            if (stored.chosenBy == ChosenBy.SERVER) requestCheck.check(stored.versionId)
            // A person can have chosen something for the title while the release was loaded.
            val need = loadNeed(failed, stored)
            val needed = need?.items.orEmpty()
            if (need == null || needed.isEmpty()) return@decide Outcome.NOT_NEEDED
            val release = need.judge.judge(listOf(row.toLocation(opened.site, secrets)))
            // A file with several episodes can't be divided. All else of a pack is left out.
            val items = if (release.decision?.isPack == false) needed + (release.broughtItems - needed.toSet()) else needed
            val isServer = stored.chosenBy == ChosenBy.SERVER
            when {
                need.obstacle != null -> {
                    need.obstacle
                }

                release.isAccepted && release.brings(needed) -> {
                    val isStopped = isServer && findObstacles(need.judge, items).isNotEmpty()
                    if (isStopped) Outcome.GIVE_UP else add(failed, stored, items, release, opened)
                }

                release.canBecomeUsable -> {
                    Outcome.WAIT
                }

                else -> {
                    Outcome.GIVE_UP
                }
            }
        }

    private suspend fun add(
        failed: AcquisitionRow,
        stored: ReleaseSearchRow,
        needed: List<MetadataId>,
        release: SearchedRelease,
        opened: OpenedRelease.Loaded,
    ): Outcome {
        val chosen = release.choose(
            location = release.locations.first().withLoaded(opened),
            site = opened.site,
            start = AcquisitionStart.NEXT_RELEASE,
            chosenBy = stored.picker,
            seeds = stored.seeds,
            searchId = stored.id,
            previousId = failed.id,
            // Nobody has seen what this one replaces.
            presentFiles = failed.presentFiles?.map { PresentFileVersion(it.id, it.path, it.sizeBytes, it.modifiedAt) },
            episodeOrder = failed.episodeOrder,
        )
        val target = stored.copy(itemIds = needed).toTarget()
        return try {
            queue.addRelease(opened.source, chosen, target, Requester(userId = null, ContentAccess.All))
            Outcome.DONE
        } catch (e: AcquisitionException) {
            when (e.problem) {
                AcquisitionProblem.RELEASE_REFUSED, AcquisitionProblem.RELEASE_NOT_LOADED -> Outcome.GIVE_UP

                // For another title or without one, unless this download has a next one by now.
                AcquisitionProblem.ALREADY_DOWNLOADING -> if (dao.isWithoutNext(failed.id)) Outcome.GIVE_UP else Outcome.NOT_NEEDED

                else -> throw e
            }
        } catch (e: DownloadClientException) {
            if (e.problem == DownloadClientProblem.INVALID_SOURCE) Outcome.GIVE_UP else Outcome.WAIT
        }
    }

    /** Only what failed, although a season can have more. */
    private fun ReleaseSearchRow.toTarget(): AcquisitionTarget =
        AcquisitionTarget(
            metadataId = metadataId,
            episodeIds = itemIds.toSet(),
            versionId = versionId,
            keepsOthers = keepsOthers,
        )

    private fun ReleaseSearchResultRow.isSameTorrent(other: ReleaseSearchResultRow): Boolean =
        infoHash != null && infoHash.equals(other.infoHash, ignoreCase = true)
}

private fun SearchedRelease.brings(items: Collection<MetadataId>): Boolean = broughtItems.containsAll(items)

private val SearchedRelease.canBecomeUsable: Boolean get() = !isAccepted && isGood && !isUpToPerson

private val ReleaseSearchRow.picker: ChosenBy get() = chosenBy ?: ChosenBy.PERSON

/** One for each site that has a release, as only one of them can work. In the order of this list. */
internal fun List<SearchedRelease>.toRows(
    searchId: ReleaseSearchId,
    secrets: SecretStore,
): List<ReleaseSearchResultRow> =
    flatMap { it.locations }.take(MAX_STORED_RESULTS).mapIndexed { index, location ->
        ReleaseSearchResultRow(
            searchId = searchId,
            position = index + 1,
            providerId = location.providerId,
            protocol = location.protocol,
            releaseKey = location.match.id,
            releaseTitle = location.match.title,
            reference = location.match.reference?.let(secrets::encrypt),
            infoHash = location.match.infoHash,
            detailsUrl = location.match.detailsUrl,
            sizeBytes = location.match.sizeBytes,
            publishedAt = location.match.publishedAt,
            seeders = location.match.seeders,
            minimumRatio = location.match.minimumRatio,
            minimumSeedMinutes = location.match.minimumSeedMinutes,
            imdbId = location.match.imdbId,
            tmdbId = location.match.tmdbId,
            tvdbId = location.match.tvdbId,
            downloadFactor = location.match.downloadFactor,
        )
    }

internal fun ReleaseSearchResultRow.toLocation(
    site: EnabledReleaseProvider,
    secrets: SecretStore,
): LocatedRelease {
    val row = this
    val match = ReleaseMatch(releaseKey, releaseTitle).apply {
        // Null when it can't be read anymore, then the site is searched for the title.
        reference = row.reference?.let(secrets::decrypt)
        link = row.link?.let(secrets::decrypt)
        infoHash = row.infoHash
        detailsUrl = row.detailsUrl
        sizeBytes = row.sizeBytes
        publishedAt = row.publishedAt
        seeders = row.seeders
        minimumRatio = row.minimumRatio
        minimumSeedMinutes = row.minimumSeedMinutes
        imdbId = row.imdbId
        tmdbId = row.tmdbId
        tvdbId = row.tvdbId
        downloadFactor = row.downloadFactor
    }
    return site.locate(match)
}
