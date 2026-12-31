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
import anystream.acquisition.FileChoiceException
import anystream.acquisition.download.toModel
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.tracking.AcquisitionTargets
import anystream.acquisition.tracking.Requester
import anystream.acquisition.tracking.noClient
import anystream.acquisition.wanted.RequestChoiceException
import anystream.acquisition.wanted.RequestedDownloads
import anystream.db.MetadataDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.LibraryId
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.RequestProblem
import anystream.models.RequestPurpose
import anystream.models.UserId
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.RefusedRelease
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchableProvider
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** So long, results can be downloaded. */
private val KEPT_TIME = 30.minutes

/** Of one user. */
private const val MAX_SEARCHES = 20

/** So many others can take the place of a release. */
internal const val MAX_STORED_RESULTS = 50

/** A title is also uncertain because of another one with the same name on the server, which the user may not be allowed to see. */
internal val FOREIGN_TITLES = setOf(
    RefusalReason.OTHER_TITLE,
    RefusalReason.OTHER_YEAR,
    RefusalReason.UNCERTAIN_TITLE,
    RefusalReason.NAME_NOT_UNDERSTOOD,
)

/**
 * The searches of people. Their results are only kept in memory and for a while.
 *
 * Throws an [anystream.acquisition.AcquisitionException] when something isn't possible. A search of somebody else is treated as
 * if it didn't exist.
 */
@SingleIn(ServerScope::class)
@Inject
class ReleaseSearches(
    private val providers: ReleaseProviders,
    private val search: ReleaseSearch,
    private val judges: ReleaseJudges,
    private val targets: AcquisitionTargets,
    private val queue: AcquisitionQueue,
    private val starter: ReleaseStarter,
    private val requested: RequestedDownloads,
    private val wantedDao: WantedTitleDao,
    private val metadataDao: MetadataDao,
    private val scope: CoroutineScope,
    private val clock: Clock,
) {
    private class Search(
        val id: ReleaseSearchId,
        val userId: UserId?,
        val target: AcquisitionTarget?,
        val text: String?,
        val startedAt: Instant,
    ) {
        lateinit var job: Job

        @Volatile
        var state = ReleaseSearchState(emptyList(), emptyList(), isRunning = true)
        val expiresAt: Instant get() = startedAt + KEPT_TIME
    }

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** The oldest first. */
    private val searches = LinkedHashMap<ReleaseSearchId, Search>()

    /** Those that are on. */
    suspend fun findProviders(): List<SearchableProvider> =
        providers.findEnabled().map { site ->
            val abilities = site.provider.abilities
            SearchableProvider(
                id = site.id,
                name = site.provider.name,
                protocol = site.provider.protocol.toModel(),
                categories = abilities.categories.map { it.toSearch().name },
                hasTextSearch = abilities.hasTextSearch,
                pausedUntil = site.pausedUntil,
            )
        }

    /** Searches in the background. The [body] must have a target or a text. */
    suspend fun start(
        body: SearchReleasesBody,
        requester: Requester,
    ): ReleaseSearchInfo {
        val text = body.text?.trim()?.ifEmpty { null }
        require(body.target != null || text != null) { "There is nothing to search for" }
        requester.checkAccess(body.target)
        // Results for any other text would show names of other titles.
        if (text != null && requester.access.isLimited) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
        // From here on, it stays the same version, whatever is changed meanwhile.
        val target = body.target?.let { target ->
            val found = targets.find(target, requester.access)
            target.within(found.libraryId, found.version?.id)
        }
        val started = Search(ReleaseSearchId(ObjectId.next()), requester.userId, target, text, clock.now())
        val request = ReleaseSearchRequest(target, text, body.category, body.providerIds, access = requester.access)
        started.job = scope.launch(start = CoroutineStart.LAZY) { run(started, request) }
        val dropped = synchronized(searches) {
            searches[started.id] = started
            val now = clock.now()
            val own = searches.values.filter { it.userId == started.userId }
            val old = searches.values.filter { it.expiresAt <= now } + own.dropLast(MAX_SEARCHES)
            old.onEach { searches.remove(it.id) }
        }
        dropped.forEach { it.job.cancel() }
        started.job.start()
        // The results take up memory, also when nobody searches anymore.
        scope.launch {
            delay(KEPT_TIME)
            synchronized(searches) { searches.remove(started.id) }?.job?.cancel()
        }
        return started.toModel(requester)
    }

    private suspend fun run(
        started: Search,
        request: ReleaseSearchRequest,
    ) {
        try {
            search.search(request).collect { started.state = it }
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            // The title or its library can be gone by now. What was found before stays.
            logger.warn("A search has ended early: {}", e::class.simpleName)
            started.state = started.state.run { ReleaseSearchState(providers, releases, isRunning = false, policyName) }
        }
    }

    /** With all results until now. */
    suspend fun find(
        id: ReleaseSearchId,
        requester: Requester,
    ): ReleaseSearchInfo = get(id, requester).toModel(requester)

    suspend fun cancel(
        id: ReleaseSearchId,
        requester: Requester,
    ) {
        val search = get(id, requester)
        synchronized(searches) { searches.remove(id) }
        search.job.cancel()
    }

    private suspend fun get(
        id: ReleaseSearchId,
        requester: Requester,
    ): Search {
        val found = synchronized(searches) { searches[id] }
        if (found == null || found.userId != requester.userId || found.expiresAt <= clock.now()) {
            throw AcquisitionException(AcquisitionProblem.SEARCH_NOT_FOUND)
        }
        // The access can have been taken away since the start.
        requester.checkAccess(found.target.takeIf { found.text == null })
        if (found.target != null && metadataDao.find(found.target.metadataId, requester.access) == null) {
            throw AcquisitionException(AcquisitionProblem.SEARCH_NOT_FOUND)
        }
        return found
    }

    /**
     * Decides again before anything is loaded, as the library and the downloads can have changed since. Throws an
     * [RequestChoiceException] when nobody waits for the requests of the [body] anymore, or they are for
     * something else, and a [FileChoiceException] when one of several files has to be chosen.
     */
    suspend fun download(
        id: ReleaseSearchId,
        body: DownloadReleaseBody,
        requester: Requester,
    ): AcquisitionInfo {
        val search = get(id, requester)
        val results = search.findReleases(requester)
        val result = results.find { it.key == body.releaseId } ?: throw AcquisitionException(AcquisitionProblem.SEARCH_NOT_FOUND)
        val target = body.target ?: search.target
        requester.checkAccess(target)
        if (target == null) {
            if (body.requestIds.isNotEmpty()) throw notWanted()
            return downloadUnlinked(result, body, requester)
        }

        // Without another choice, it's for the version that was searched.
        val searched = search.target?.takeIf { it.metadataId == target.metadataId && target.libraryId == null && target.versionId == null }
        val chosen = if (searched == null) target else target.within(searched.libraryId, searched.versionId)
        return downloadFor(chosen, search, result, results, body, requester)
    }

    /** Nobody knows what it is, so it's never imported, renamed or removed. */
    private suspend fun downloadUnlinked(
        result: SearchedRelease,
        body: DownloadReleaseBody,
        requester: Requester,
    ): AcquisitionInfo {
        val release = judges.load(target = null, requester.access).judge(result.locations)
        if (release.refusals.any { it.reason == RefusalReason.DANGEROUS_FILE }) throw refused()
        release.checkClient()
        return providers.load(release, RequestPurpose.PERSON, isPicked = true, body.fileId) { location, opened ->
            val chosen =
                release.choose(location, opened.site, AcquisitionStart.UNLINKED, ChosenBy.PERSON, body.seeds, ignoresBlocking = true)
            queue.addRelease(opened.source, chosen, target = null, requester)
        }
    }

    private suspend fun downloadFor(
        target: AcquisitionTarget,
        search: Search,
        release: SearchedRelease,
        results: List<SearchedRelease>,
        body: DownloadReleaseBody,
        requester: Requester,
    ): AcquisitionInfo {
        val requestIds = body.requestIds
        val versionId = if (requestIds.isEmpty()) {
            null
        } else {
            targets
                .find(target, requester.access)
                .also { requested.checkChoice(requestIds, it) }
                .version
                ?.id
        }
        val order = body.episodeOrder
        if (order != null) {
            val choices = judges.load(target, requester.access).judge(release.locations).episodeChoices
            if (choices.none { it.orderId == order }) throw refused()
        }

        val result = starter.start(
            StartRequest(
                release = release,
                others = results.filter { it.key != release.key },
                target = target,
                chosenBy = ChosenBy.PERSON,
                start = AcquisitionStart.SEARCH_RESULT,
                userId = requester.userId,
                storedSearchId = null,
                searchedAt = search.startedAt,
                access = requester.access,
                seeds = body.seeds,
                episodeOrder = order,
                ignoresRefusals = body.ignoresRefusals,
                agreedFiles = body.replacedFiles,
                fileId = body.fileId,
                confirm = versionId?.let { id -> { items -> requested.choose(requestIds, id, items, requester.userId) } },
            ),
        )
        when (result) {
            is StartResult.Started -> {
                // For everything else from now on. Downloads keep the one that they were chosen with.
                val titleId = result.download.metadataId
                if (order != null && titleId != null) wantedDao.setConfirmedOrder(titleId, order)
                return result.download
            }

            is StartResult.Refused -> {
                result.release.checkClient()
                val isLoading = result.release.refusals.any { it.reason == RefusalReason.ALREADY_DOWNLOADING }
                throw if (isLoading) AcquisitionException(AcquisitionProblem.ALREADY_DOWNLOADING) else refused(result.release, requester)
            }

            is StartResult.NotWanted -> {
                throw notWanted()
            }

            is StartResult.SeveralFiles -> {
                throw FileChoiceException(result.choice)
            }

            is StartResult.NotLoaded -> {
                throw AcquisitionException(AcquisitionProblem.RELEASE_NOT_LOADED, result.problem)
            }

            // Only the server has any.
            is StartResult.Obstacle -> {
                throw refused()
            }
        }
    }

    /** Before anything is loaded, which can count for a limit of the site. */
    private fun SearchedRelease.checkClient() {
        if (refusals.any { it.reason == RefusalReason.NO_CLIENT }) throw noClient()
    }

    private fun notWanted() = RequestChoiceException(RequestProblem.ALREADY_DECIDED)

    private fun refused() = AcquisitionException(AcquisitionProblem.RELEASE_REFUSED)

    private fun refused(
        release: SearchedRelease,
        requester: Requester,
    ): AcquisitionException {
        val refused = RefusedRelease(release.toModel(), listOf(release).findQuestionedFiles())
        return AcquisitionException(AcquisitionProblem.RELEASE_REFUSED, refused = refused.takeIf { requester.maySee(release) })
    }

    private fun Requester.maySee(release: SearchedRelease): Boolean =
        !access.isLimited || release.refusals.none { it.reason in FOREIGN_TITLES }

    /** Without a title, others see names that they may not see. */
    private fun Requester.checkAccess(target: AcquisitionTarget?) {
        if (target == null && access.isLimited) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
    }

    /** Sites also find other titles, which some users may not know about. */
    private fun Search.findReleases(requester: Requester): List<SearchedRelease> = state.releases.filter { requester.maySee(it) }

    private fun Search.toModel(requester: Requester): ReleaseSearchInfo {
        val state = state
        val releases = findReleases(requester)
        return ReleaseSearchInfo(
            id = id,
            target = target,
            text = text,
            isRunning = state.isRunning,
            startedAt = startedAt,
            expiresAt = expiresAt,
            providers = state.providers,
            releases = releases.map { it.toModel() },
            files = releases.findQuestionedFiles(),
            policyName = state.policyName,
        )
    }
}

private fun AcquisitionTarget.within(
    libraryId: LibraryId?,
    versionId: WantedVersionId?,
): AcquisitionTarget = AcquisitionTarget(metadataId, episodeIds, libraryId, versionId, keepsOthers)
