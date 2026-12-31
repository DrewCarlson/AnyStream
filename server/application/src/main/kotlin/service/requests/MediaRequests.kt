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
package anystream.service.requests

import anystream.acquisition.AcquisitionException
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.DeletedTitles
import anystream.acquisition.wanted.RequestChoiceException
import anystream.acquisition.wanted.RequestedDownloads
import anystream.db.CreateRequestResult
import anystream.db.LibraryDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.RequestIssue
import anystream.models.RequestMode
import anystream.models.RequestProblem
import anystream.models.RequestScope
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.CreateRequestBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.MediaRequest
import anystream.models.api.RequestTarget
import anystream.models.api.RequestTargetBody
import anystream.models.api.RequestedSeason
import anystream.models.api.RequestsResponse
import anystream.models.api.RequestsResult
import anystream.models.api.SeenRequestsBody
import anystream.models.api.StopRequestsBody
import anystream.routes.RequestException
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Clock
import kotlin.time.Instant

private const val DAILY_LIMIT = 20
private const val PAGE_SIZE = 50

/** What users would like to have, and what those who manage downloads decide about it. Their lists are in [RequestReviews]. */
@SingleIn(ServerScope::class)
@Inject
class MediaRequests(
    private val dao: MediaRequestDao,
    private val lookup: RequestLookup,
    private val statuses: RequestStatuses,
    private val starts: RequestStarts,
    private val follower: RequestFollower,
    private val locks: RequestLocks,
    private val access: RequestAccess,
    private val notifier: RequestNotifier,
    private val downloads: RequestedDownloads,
    private val deletedTitles: DeletedTitles,
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val settingsDao: SettingsDao,
    private val clock: Clock,
    private val scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    class CreatedRequest(
        val request: MediaRequest,
        /** False when the user has asked for the same before. */
        val isNew: Boolean,
    )

    /** @param canApprove whether the user manages downloads, so that nobody has to be asked. */
    suspend fun create(
        body: CreateRequestBody,
        requester: Requester,
        canApprove: Boolean,
    ): CreatedRequest {
        val userId = checkNotNull(requester.userId)
        val access = requester.access
        val kinds = lookup.findRequestableKinds(access)
        if (kinds.isEmpty()) fail(RequestProblem.NOT_REQUESTABLE)
        val title = findTitle(body.remoteId, requester)
        if (title.mediaKind !in kinds) fail(RequestProblem.NOT_REQUESTABLE)

        val now = clock.now()
        val wish = MediaRequestRow(
            userId = userId,
            remoteId = title.remoteId,
            mediaKind = title.mediaKind,
            title = title.title,
            year = title.year,
            posterUrl = title.posterUrl,
            minAge = title.minAge,
            season = findSeason(title, body.scope),
            episodeOrder = title.episodeOrder,
            state = RequestState.OPEN,
            needsApproval = true,
            createdAt = now,
        )
        val situation = statuses.load(listOf(wish), access).single()
        if (situation.isEverythingHere && situation.upcoming.isEmpty()) fail(RequestProblem.ALREADY_HERE)

        val isAutomatic = settingsDao.get(ServerSettings.RequestMode) == RequestMode.AUTOMATIC.name.lowercase()
        val wasDeleted = findDeleted(situation).isNotEmpty()
        val request = when {
            situation.isCovered && situation.upcoming.isEmpty() -> wish.copy(state = RequestState.APPROVED, needsApproval = false)
            canApprove -> wish.granted().copy(decidedBy = userId, decidedAt = now)
            wasDeleted -> wish.copy(issue = RequestIssue.WAS_DELETED)
            isAutomatic -> wish.granted()
            else -> wish
        }
        val stored = when (val result = dao.create(request, DAILY_LIMIT.takeUnless { canApprove })) {
            is CreateRequestResult.Present -> return CreatedRequest(describe(result.request, requester), isNew = false)
            is CreateRequestResult.Created -> result.request
            CreateRequestResult.TooMany -> fail(RequestProblem.TOO_MANY)
        }
        if (stored.state == RequestState.OPEN) notifier.tellWaiting(stored) else notifier.tellChanged(userId)
        if (stored.grantedAt != null) startSoon(listOf(setOf(stored.id!!)))
        return CreatedRequest(describe(stored, requester), isNew = true)
    }

    private fun MediaRequestRow.granted() = copy(state = RequestState.STARTING, needsApproval = false, grantedAt = createdAt)

    private suspend fun describe(
        request: MediaRequestRow,
        requester: Requester,
    ): MediaRequest = statuses.find(listOf(request), requester.access).single()

    private suspend fun findTitle(
        id: String,
        requester: Requester,
    ): RequestLookup.RequestableTitle {
        val title = try {
            lookup.findTitle(id, requester)
        } catch (e: AcquisitionException) {
            val isUnknown = e.problem == AcquisitionProblem.TITLE_NOT_FOUND
            fail(if (isUnknown) RequestProblem.TITLE_NOT_FOUND else RequestProblem.PROVIDER_UNREACHABLE)
        }
        return title?.takeIf { requester.access.allowsAge(it.minAge) } ?: fail(RequestProblem.TITLE_NOT_FOUND)
    }

    /** The number stays, also when another season starts later. Null for movies and all episodes. */
    private fun findSeason(
        title: RequestLookup.RequestableTitle,
        scope: RequestScope?,
    ): Int? {
        if (title.mediaKind == MediaKind.MOVIE) return null
        val today = clock.now().toLocalDateTime(TimeZone.UTC).date
        val latest = LatestSeason.find(title.episodes, today) ?: fail(RequestProblem.NOT_REQUESTABLE)
        return latest.takeUnless { scope == RequestScope.ALL_EPISODES }
    }

    private suspend fun findDeleted(situation: RequestSituation): Set<MetadataId> {
        val missing = (situation.missing + situation.upcoming).map { it.id }
        return if (missing.isEmpty()) emptySet() else deletedTitles.find(missing)
    }

    /**
     * After the answer, as importing a title can take a while. What is left when the server stops is done by the [follower].
     *
     * @param groups of requests for the same.
     */
    private fun startSoon(groups: Collection<Set<Int>>) {
        inBackground {
            groups.forEach { ids ->
                guard { locks.withLocks(ids) { starts.start(ids) } }
                ids.forEach { id -> guard { follower.look(id) } }
            }
        }
    }

    private fun lookSoon(ids: Collection<Int>) = inBackground { ids.forEach { id -> guard { follower.look(id) } } }

    private fun inBackground(action: suspend () -> Unit) {
        scope.launch(Dispatchers.Default) { action() }
    }

    private suspend fun guard(action: suspend () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.warn("Couldn't start what was requested, it's tried again", e)
        }
    }

    /**
     * The own requests of the user, the newest first.
     *
     * @param isUnseen whether only those are found that have news for the user.
     */
    suspend fun findOwn(
        requester: Requester,
        cursor: Int?,
        isUnseen: Boolean = false,
    ): RequestsResponse {
        val userId = checkNotNull(requester.userId)
        val rows = dao.findOwn(userId, requester.access, PAGE_SIZE + 1, cursor, isUnseen)
        val page = rows.take(PAGE_SIZE)
        return RequestsResponse(
            requests = statuses.find(page, requester.access),
            nextCursor = page
                .lastOrNull()
                ?.id
                ?.toString()
                ?.takeIf { rows.size > page.size },
            canRequest = lookup.findRequestableKinds(requester.access).isNotEmpty(),
        )
    }

    /** Null when it doesn't exist, or belongs to somebody else. */
    suspend fun findOwn(
        id: Int,
        requester: Requester,
    ): MediaRequest? {
        val userId = checkNotNull(requester.userId)
        // The same rules as for the list.
        val request = dao.findOwn(userId, requester.access, limit = 1, before = id + 1).singleOrNull()?.takeIf { it.id == id }
        return request?.let { describe(it, requester) }
    }

    suspend fun withdraw(
        id: Int,
        userId: UserId,
    ) {
        val request = dao.find(id)
        if (request?.userId != userId || request.state == RequestState.WITHDRAWN) fail(RequestProblem.REQUEST_NOT_FOUND)
        val result = downloads.end(setOf(id), RequestState.WITHDRAWN, decidedBy = userId)
        result.failures[id]?.let { fail(it) }
        notifier.tellChanged(userId)
    }

    suspend fun markSeen(
        body: SeenRequestsBody,
        userId: UserId,
    ) {
        dao.setSeen(userId, body.ids, body.until)
        // Other devices still show it.
        notifier.tellChanged(userId)
    }

    /** Those that the approver may know of. */
    private suspend fun findVisible(
        ids: Set<Int>,
        approver: Requester,
    ): List<MediaRequestRow> {
        val requests = dao.findAll(ids)
        if (approver.access.maxAge == null) return requests
        val titles = metadataDao.findAllByIds(requests.mapNotNull { it.metadataId }.distinct()).associateBy { it.id }
        return requests.filter { request ->
            approver.access.allowsAge(request.metadataId?.let(titles::get)?.minAge ?: request.minAge)
        }
    }

    private fun findUnknown(
        ids: Set<Int>,
        known: List<MediaRequestRow>,
    ): MutableMap<Int, RequestProblem> =
        (ids - known.map { it.id!! }.toSet()).associateWith { RequestProblem.REQUEST_NOT_FOUND }.toMutableMap()

    /**
     * The server looks for releases from then on. The state of those that were approved before stays, they only get another chance.
     * All others stay as they are.
     */
    suspend fun approve(
        body: ApproveRequestsBody,
        approver: Requester,
    ): RequestsResult {
        val requests = findVisible(body.ids, approver)
        val failures = findUnknown(body.ids, requests)
        val access = access.findAll(requests.map { it.userId })
        val situations = statuses.load(requests, access)
        val now = clock.now()
        val approved = requests.mapNotNull { request ->
            val situation = situations.getValue(request.id!!)
            val problem = when {
                body.libraryId != null && !approver.access.allowsLibrary(body.libraryId!!) -> RequestProblem.NO_LIBRARY
                !situation.canBeGranted -> RequestProblem.ALREADY_DECIDED
                else -> situation.findProblem(body.libraryId)
            }
            // Somebody else can have been faster.
            val changed = if (problem == null) grant(request, approver.userId, body, now) else null
            if (changed == null) failures[request.id!!] = problem ?: RequestProblem.ALREADY_DECIDED
            changed
        }
        notifier.tellChanged(approved.map { it.userId })
        val groups = approved.groupBy { Triple(it.remoteId, it.season, it.versionId) }.values.map { some -> some.map { it.id!! }.toSet() }
        if (groups.isNotEmpty()) startSoon(groups)
        return RequestsResult(failures)
    }

    /** One that is being looked for already doesn't need another approval, unless something is in the way. */
    private val RequestSituation.canBeGranted: Boolean
        get() {
            // That of a movie ends with its file, and the user can ask again.
            if (request.state == RequestState.AVAILABLE && request.mediaKind == MediaKind.MOVIE) return false
            val isRunning = isGranted && (request.issue == null || request.issue == RequestIssue.NOT_RELEASED)
            val isLeft = items.isEmpty() || missing.isNotEmpty() || upcoming.isNotEmpty()
            return !request.state.isFinal && !isRunning && (request.state == RequestState.OPEN || isLeft)
        }

    /** What the user may not have (anymore). */
    private suspend fun RequestSituation.findProblem(libraryId: LibraryId?): RequestProblem? {
        if (access == RequestAccess.NOTHING) return RequestProblem.NO_ACCESS
        if (!access.allowsAge(title?.minAge ?: request.minAge)) return RequestProblem.NOT_ALLOWED
        if (libraryId == null) return null
        val library = libraryDao.fetchLibrary(libraryId)
        return RequestProblem.NO_LIBRARY.takeUnless { library?.mediaKind == request.mediaKind && access.allowsLibrary(libraryId) }
    }

    private suspend fun grant(
        request: MediaRequestRow,
        userId: UserId?,
        chosen: ApproveRequestsBody,
        now: Instant,
    ): MediaRequestRow? {
        // It can have been granted by somebody else since it was read.
        val isFirst = AtomicBoolean()
        val changed = dao.move(listOf(request.id!!), setOf(request.state), now) {
            isFirst.set(it.grantedAt == request.grantedAt)
            if (!isFirst.get()) return@move it
            it.copy(
                state = if (it.state == RequestState.OPEN) RequestState.STARTING else it.state,
                grantedAt = now,
                decidedBy = userId,
                decidedAt = now,
                issue = null,
                // Together with the grant, so that it never goes anywhere else after a restart.
                libraryId = chosen.libraryId ?: it.libraryId,
                profileId = chosen.qualityProfileId ?: it.profileId,
            )
        }
        return changed.singleOrNull()?.takeIf { isFirst.get() }
    }

    /** What to search for when somebody chooses a release by hand. Decides nothing. */
    suspend fun findTarget(
        body: RequestTargetBody,
        approver: Requester,
    ): RequestTarget {
        val requests = findVisible(body.ids, approver)
        val first = requests.firstOrNull() ?: fail(RequestProblem.REQUEST_NOT_FOUND)
        val same = requests.filter { it.remoteId == first.remoteId && it.season == first.season && !it.state.isFinal }
        val ids = same.map { it.id!! }.toSet().ifEmpty { fail(RequestProblem.ALREADY_DECIDED) }
        if (body.libraryId != null && !approver.access.allowsLibrary(body.libraryId!!)) fail(RequestProblem.NO_LIBRARY)

        val libraryId = body.libraryId ?: same.firstNotNullOfOrNull { it.libraryId }
        val profileId = body.qualityProfileId ?: same.firstNotNullOfOrNull { it.profileId }
        val issues = locks.withLocks(ids) { starts.prepare(ids, libraryId, profileId) }
        lookSoon(ids)
        notifier.tellChanged(same.map { it.userId })
        val prepared = dao.findAll(ids - issues.keys).filter { it.versionId != null && !it.state.isFinal }
        if (prepared.isEmpty()) throw issues.values.firstOrNull().toException()
        val situation = statuses.load(prepared, access.findAll(prepared.map { it.userId })).values.first()
        return situation.findTarget(body.season)
    }

    private fun RequestIssue?.toException(): RequestException {
        val problem = when (this) {
            RequestIssue.NOT_ALLOWED -> RequestProblem.NOT_ALLOWED

            RequestIssue.NO_ACCESS -> RequestProblem.NO_ACCESS

            RequestIssue.PROVIDER_UNREACHABLE -> RequestProblem.PROVIDER_UNREACHABLE

            RequestIssue.TITLE_NOT_FOUND, null -> RequestProblem.TITLE_NOT_FOUND

            RequestIssue.NO_LIBRARY -> RequestProblem.NO_LIBRARY

            // It isn't the fault of the user who asked.
            else -> RequestProblem.NOT_REQUESTABLE
        }
        return RequestException(problem, serverIssue = this.takeIf { problem == RequestProblem.NOT_REQUESTABLE })
    }

    private suspend fun RequestSituation.findTarget(season: Int?): RequestTarget {
        val version = checkNotNull(version)

        fun createTarget(
            id: MetadataId,
            episodes: Set<MetadataId> = emptySet(),
        ) = AcquisitionTarget(id, episodes, version.libraryId, version.id)
        if (request.mediaKind == MediaKind.MOVIE) return RequestTarget(createTarget(version.metadataId))

        val loadingIds = loading.flatMap { it.itemIds }.toSet()
        val seasons = items.groupBy { it.season!! }.toSortedMap().map { (number, episodes) ->
            val ids = episodes.map { it.id }.toSet()
            RequestedSeason(
                number = number,
                missingCount = missing.count { it.id in ids && it.id !in loadingIds },
                loadingCount = loadingIds.count { it in ids },
                hereCount = here.count { it.id in ids },
                upcomingCount = upcoming.count { it.id in ids },
            )
        }
        val chosen = when (season) {
            null -> seasons.find { it.missingCount > 0 } ?: seasons.find { it.upcomingCount > 0 } ?: seasons.firstOrNull()
            else -> seasons.find { it.number == season }
        } ?: fail(RequestProblem.TITLE_NOT_FOUND)
        val episodes = items.filter { it.season == chosen.number }
        // Nothing that has a file is replaced because of a request.
        val wanted = episodes.filterNot { it.isHere || it.hasFile || it.id in loadingIds }.map { it.id }.toSet()
        val seasonId = metadataDao
            .findAllByParentIdAndType(version.metadataId, MediaType.TV_SEASON)
            .find { it.index == chosen.number }
            ?.id
        val target = when {
            seasonId != null && (wanted.isEmpty() || wanted.size == episodes.size) -> createTarget(seasonId)
            else -> createTarget(seasonId ?: version.metadataId, wanted.ifEmpty { episodes.map { it.id }.toSet() })
        }
        return RequestTarget(target, seasons)
    }

    /**
     * Downloads a release that somebody has chosen for requests, when it's for what they ask for and still wanted.
     *
     * @param target of the release, null when nobody has said.
     * @param download gets the target with the version of the requests, and those of them that it's for.
     */
    suspend fun <T> choose(
        ids: Set<Int>,
        target: AcquisitionTarget?,
        approver: Requester,
        download: suspend (AcquisitionTarget, Set<Int>) -> T,
    ): T {
        if (target == null) fail(RequestProblem.ALREADY_DECIDED)
        val requests = findVisible(ids, approver).filterNot { it.state.isFinal }
        val chosen = findItems(target)
        val able = load(requests).filter { it.asksFor(target, chosen) }
        val version = able.firstOrNull()?.version ?: fail(RequestProblem.ALREADY_DECIDED)
        val taking = able.filter { it.version?.id == version.id }.map { it.request }
        // Nothing that has a file is replaced because of a request.
        val open = able
            .filter { it.version?.id == version.id }
            .flatMap { it.items }
            .filter { it.id in chosen && !it.isHere && !it.hasFile }
            .map { it.id }
            .toSet()
        if (open.isEmpty()) fail(RequestProblem.ALREADY_DECIDED)
        val episodeIds = if (open.size == chosen.size) target.episodeIds else open
        val exact = AcquisitionTarget(target.metadataId, episodeIds, version.libraryId, version.id, target.keepsOthers)
        val takingIds = taking.map { it.id!! }.toSet()
        return try {
            download(exact, takingIds)
        } catch (e: RequestChoiceException) {
            fail(e.problem)
        } finally {
            notifier.tellChanged(taking.map { it.userId })
            // Also when the client didn't take it after all.
            lookSoon(takingIds)
        }
    }

    private suspend fun load(requests: List<MediaRequestRow>): List<RequestSituation> =
        statuses.load(requests, access.findAll(requests.map { it.userId })).values.sortedBy { it.request.id }

    private suspend fun findItems(target: AcquisitionTarget): Set<MetadataId> {
        val title = metadataDao.find(target.metadataId) ?: return emptySet()
        val all = when (title.mediaType) {
            MediaType.TV_SEASON -> metadataDao.findAllByParentIdAndType(title.id, MediaType.TV_EPISODE).map { it.id }
            MediaType.TV_SHOW -> metadataDao.findAllByRootIdAndType(title.id, MediaType.TV_EPISODE).map { it.id }
            else -> listOf(title.id)
        }
        return if (target.episodeIds.isEmpty()) all.toSet() else all.filter { it in target.episodeIds }.toSet()
    }

    private fun RequestSituation.asksFor(
        target: AcquisitionTarget,
        chosen: Set<MetadataId>,
    ): Boolean {
        val version = version ?: return false
        val isVersion = when (target.versionId) {
            null -> target.libraryId == null || target.libraryId == version.libraryId
            else -> target.versionId == version.id && (target.libraryId == null || target.libraryId == version.libraryId)
        }
        return isVersion && isLibraryAllowed && chosen.isNotEmpty() && items.map { it.id }.containsAll(chosen)
    }

    suspend fun deny(
        body: DenyRequestsBody,
        approver: Requester,
    ): RequestsResult = end(body.ids, RequestState.DENIED, approver, body.reason?.trim()?.ifEmpty { null })

    suspend fun stop(
        body: StopRequestsBody,
        approver: Requester,
    ): RequestsResult = end(body.ids, RequestState.AVAILABLE, approver, reason = null)

    private suspend fun end(
        ids: Set<Int>,
        to: RequestState,
        approver: Requester,
        reason: String?,
    ): RequestsResult {
        val requests = findVisible(ids, approver)
        val failures = findUnknown(ids, requests)
        if (requests.isEmpty()) return RequestsResult(failures)
        val result = downloads.end(requests.map { it.id!! }.toSet(), to, approver.userId, reason)
        notifier.tellChanged(result.ended.map { it.userId })
        return RequestsResult(failures + result.failures)
    }

    private fun fail(problem: RequestProblem): Nothing = throw RequestException(problem)
}
