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
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.Availability
import anystream.acquisition.wanted.DeletedTitles
import anystream.acquisition.wanted.RequestedDownloads
import anystream.acquisition.wanted.WantedStatuses
import anystream.acquisition.wanted.createSecondVersion
import anystream.db.LibraryDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.UserDao
import anystream.db.WantedTitleDao
import anystream.db.hasGrantForSecond
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RequestFilter
import anystream.models.RequestProblem
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.WantedFileState
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.PolicyUse
import anystream.models.api.RequestLibrary
import anystream.models.api.RequestReview
import anystream.models.api.RequestToReview
import anystream.models.api.RequestsToReviewResponse
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import anystream.models.toPublic
import anystream.routes.RequestException
import anystream.service.acquisition.MonitoringPreviews
import anystream.service.acquisition.use
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Duration

private const val PAGE_SIZE = 50

/** Of those that somebody has to look at. */
private const val MAX_REQUESTS = 500

/** The requests of all users, for those who manage downloads. Those for the same that are equally far are one. */
@SingleIn(ServerScope::class)
@Inject
class RequestReviews(
    private val dao: MediaRequestDao,
    private val statuses: RequestStatuses,
    private val starts: RequestStarts,
    private val lookup: RequestLookup,
    private val access: RequestAccess,
    private val downloads: RequestedDownloads,
    private val deletedTitles: DeletedTitles,
    private val previews: MonitoringPreviews,
    private val wantedStatuses: WantedStatuses,
    private val queue: AcquisitionQueue,
    private val metadataDao: MetadataDao,
    private val wantedDao: WantedTitleDao,
    private val profileDao: QualityProfileDao,
    private val userDao: UserDao,
    private val libraryDao: LibraryDao,
    private val clock: Clock,
) {
    private data class RowKey(
        val remoteId: String,
        val season: Int?,
        val state: RequestState,
        val versionId: WantedVersionId?,
    )

    private val MediaRequestRow.key: RowKey get() = RowKey(remoteId, season, state, versionId)

    /** @param cursor the id of the last one of the page before, only for [RequestFilter.DONE]. */
    suspend fun findAll(
        filter: RequestFilter,
        approver: Requester,
        cursor: Int?,
    ): RequestsToReviewResponse {
        val isPaged = filter == RequestFilter.DONE
        val limit = if (isPaged) PAGE_SIZE + 1 else MAX_REQUESTS
        val rows = dao.findAll(filter, approver.access, limit, cursor.takeIf { isPaged })
        val page = if (isPaged) rows.take(PAGE_SIZE) else rows
        val groups = page.groupBy { it.key }.values.toList()
        // Those that wait for a person come first.
        val sorted = if (filter == RequestFilter.ACTIVE) groups.sortedBy { some -> some.none { it.issue?.needsPerson == true } } else groups
        return RequestsToReviewResponse(
            requests = describe(sorted, approver).map { it.first },
            nextCursor = page
                .lastOrNull()
                ?.id
                ?.toString()
                ?.takeIf { rows.size > page.size },
        )
    }

    suspend fun countToReview(approver: Requester): Int = dao.countToReview(approver.access)

    /** With the situation of the oldest request of each group. */
    private suspend fun describe(
        groups: List<List<MediaRequestRow>>,
        approver: Requester,
    ): List<Pair<RequestToReview, RequestSituation>> {
        val oldest = groups.map { some -> some.minBy { it.id!! } }
        val situations = statuses.load(oldest, access.findAll(oldest.map { it.userId }))
        val userIds = groups.flatten().flatMap { listOfNotNull(it.userId, it.decidedBy) }.distinct()
        val users = userDao.fetchUsers(userIds).associate { it.id to it.toPublic() }
        val names = libraryDao.fetchLibraries().associate { it.id to it.name }
        val keys = situations.mapNotNull { (id, situation) -> situation.findKey(approver.access)?.let { id to it } }.toMap()
        val found = if (keys.isEmpty()) emptyMap() else wantedStatuses.find(keys.values, approver.access)
        return groups.map { group ->
            val first = group.minBy { it.id!! }
            val situation = situations.getValue(first.id!!)
            describe(group, situation, users, names, keys[first.id!!]?.let(found::get), approver) to situation
        }
    }

    private suspend fun describe(
        group: List<MediaRequestRow>,
        situation: RequestSituation,
        users: Map<UserId, UserPublic>,
        names: Map<LibraryId, String>,
        status: WantedStatus?,
        approver: Requester,
    ): RequestToReview {
        val first = situation.request
        val ids = group.map { it.id!! }.toSet()
        val denied = dao
            .findByTitle(first.remoteId, situation.title?.id)
            .filter { it.state == RequestState.DENIED && it.season == first.season && it.id !in ids }
            .maxByOrNull { it.decidedAt ?: it.createdAt }
        val issues = group.mapNotNull { it.issue }
        val canSeeVersion = situation.version?.let { approver.access.allowsLibrary(it.libraryId) } != false
        return RequestToReview(
            ids = ids,
            request = situation.describe(),
            state = first.state,
            issue = issues.find { it.needsPerson } ?: issues.firstOrNull(),
            requesters = group.sortedBy { it.id }.mapNotNull { users[it.userId] }.distinctBy { it.id },
            needsApproval = group.any { it.needsApproval },
            isGranted = group.any { it.grantedAt != null },
            status = status,
            decidedBy = group.firstNotNullOfOrNull { it.decidedBy }?.let(users::get),
            decidedAt = group.mapNotNull { it.decidedAt }.maxOrNull(),
            acquisitionId = situation.downloads
                .firstOrNull()
                ?.row
                ?.id
                ?.takeIf { canSeeVersion },
            earlierAnswer = denied?.answer,
            deniedAt = denied?.decidedAt,
            canDeny = !situation.isDownloading && group.any { it.state in WAITING_STATES && it.readyAt == null },
            canStop = group.any { it.canStop(situation.second) },
            libraryName = situation.version?.takeIf { canSeeVersion }?.let { version -> names[version.libraryId] },
        )
    }

    /** The same rule as [MediaRequestDao.end]. */
    private fun MediaRequestRow.canStop(second: SecondVersion?): Boolean =
        when (state) {
            RequestState.AVAILABLE -> grantedAt != null || (hasGrantForSecond && second?.isSought == true)
            RequestState.STARTING, RequestState.APPROVED -> readyAt != null
            else -> false
        }

    /** Of the movie, or of the first episode that is missing. Null when the [approver] can't see its library. */
    private fun RequestSituation.findKey(approver: ContentAccess): WantedKey? {
        val version = version?.takeIf { approver.allowsLibrary(it.libraryId) } ?: return null
        val item = missing.firstOrNull() ?: upcoming.firstOrNull() ?: return null
        return WantedKey(version.id, item.id)
    }

    /**
     * What an approval would mean, for all requests that are one with this. Stores nothing.
     *
     * @param libraryId null for the usual one.
     * @param qualityProfileId null for the one that it has already, or the one of its kind.
     */
    suspend fun review(
        id: Int,
        approver: Requester,
        libraryId: LibraryId? = null,
        qualityProfileId: QualityProfileId? = null,
    ): RequestReview {
        val request = dao.find(id)?.takeIf { isVisible(it, approver.access) } ?: throw RequestException(RequestProblem.REQUEST_NOT_FOUND)
        val group = dao.findByTitle(request.remoteId, request.metadataId).filter { it.key == request.key }
        val (row, situation) = describe(listOf(group), approver).single()
        val access = access.findAll(group.map { it.userId })
        val libraries = queue
            .findLibraries(approver.access)
            .filter { it.mediaKind == request.mediaKind }
            .map { library ->
                val withoutAccess = group.map { it.userId }.filterNot { access.getValue(it).allowsLibrary(library.id) }.toSet()
                RequestLibrary(library, row.requesters.filter { it.id in withoutAccess })
            }
        if (libraryId != null && libraries.none { it.library.id == libraryId }) throw RequestException(RequestProblem.NO_LIBRARY)

        val usual = starts.chooseLibraries(group, situation.title, chosen = null).values.firstNotNullOfOrNull { it.libraryId }
        val shown = usual.takeIf { of -> libraries.any { it.library.id == of } }
        val titleId = situation.title?.id
        val versions = titleId?.let { wantedDao.find(it) }?.versions.orEmpty()
        val version = situation.version?.takeIf { libraryId == null || it.libraryId == libraryId }
            ?: versions.find { it.libraryId == (libraryId ?: usual) }
        // Another quality is for the oldest one, also when this one has the quality that was chosen before.
        val oldest = versions.filter { it.libraryId == version?.libraryId }.minByOrNull { it.createdAt } ?: version
        val canChooseQuality = oldest == null || downloads.canChooseQuality(oldest.id)
        val present = version?.qualityProfileId
        val outlook = findOutlook(situation, version?.id)
        val isMovie = request.mediaKind == MediaKind.MOVIE
        val profileId = (if (canChooseQuality) qualityProfileId else null)
            ?: present
            ?: (
                if (titleId ==
                    null
                ) {
                    profileDao.findFor(outlook.policyUse ?: request.mediaKind.use)
                } else {
                    profileDao.findForTitle(titleId)
                }
            ).id

        val target = libraryId ?: usual
        val expected = if (target == null) {
            MonitoringPreviews.Expected()
        } else {
            val planned = version?.copy(qualityProfileId = profileId) ?: WantedVersionRow(
                id = WantedVersionId(request.remoteId),
                metadataId = titleId ?: MetadataId(request.remoteId),
                libraryId = target,
                qualityProfileId = profileId,
                createdAt = clock.now(),
            )
            val isNew = version == null && (titleId == null || titleId in wantedDao.findNew(listOf(titleId)))
            val second = when {
                version != null -> wantedDao.findSecondVersions(listOf(version.id)).firstOrNull { it.qualityProfileId != profileId }
                isNew -> profileDao.createSecondVersion(planned, isShow = !isMovie)
                else -> null
            }
            listOfNotNull(planned, second)
                .map { previews.expectItems(it, outlook.missing, isMovie) }
                .reduce { sum, other -> sum + other }
        }
        val canSeeSpace = target != null && approver.access.allowsLibrary(target)
        return RequestReview(
            request = row,
            libraries = libraries,
            libraryId = shown,
            qualityProfileId = profileId,
            canChooseQuality = canChooseQuality,
            missingCount = outlook.missing.size,
            missingBytes = expected.missingBytes,
            goneCount = outlook.goneCount,
            upcomingCount = outlook.upcomingCount,
            freeBytes = if (canSeeSpace) previews.findFreeBytes(expected) else null,
        )
    }

    private suspend fun isVisible(
        request: MediaRequestRow,
        access: ContentAccess,
    ): Boolean = access.allowsAge(request.metadataId?.let { metadataDao.find(it) }?.minAge ?: request.minAge)

    private class Outlook(
        /** How long each of them is, null when it isn't known. */
        val missing: List<Duration?> = emptyList(),
        val goneCount: Int = 0,
        val upcomingCount: Int = 0,
        /** Only set for a title that the server doesn't have. */
        val policyUse: PolicyUse? = null,
    )

    private suspend fun findOutlook(
        situation: RequestSituation,
        versionId: WantedVersionId?,
    ): Outlook {
        if (situation.title == null) return findOutlook(situation.request)
        val open = situation.missing + situation.upcoming
        val gone = open.filter { it.row?.fileState == WantedFileState.GONE && it.row.versionId == versionId }.map { it.id }
        return Outlook(
            missing = situation.missing.map { it.runtime },
            goneCount = (deletedTitles.find(open.map { it.id }) + gone).size,
            upcomingCount = situation.upcoming.size,
        )
    }

    /** Of a title that the server doesn't have yet. Without numbers when the provider doesn't answer. */
    private suspend fun findOutlook(request: MediaRequestRow): Outlook {
        // The approver is asked about it, whatever they can see themselves.
        val title = try {
            lookup.findTitle(request.remoteId, Requester(userId = null, ContentAccess.All))
        } catch (_: AcquisitionException) {
            null
        } catch (_: RequestException) {
            null
        } ?: return Outlook()
        val now = clock.now()
        if (title.mediaKind == MediaKind.MOVIE) {
            val isUpcoming = title.releasedAt?.let { it > now } == true
            return if (isUpcoming) {
                Outlook(upcomingCount = 1, policyUse = title.policyUse)
            } else {
                Outlook(missing = listOf(null), policyUse = title.policyUse)
            }
        }
        val (due, upcoming) = title.episodes
            .filter { it.season > 0 && (request.season == null || it.season == request.season) }
            .partition { episode -> Availability.ofEpisode(episode.airsAt).at?.let { it <= now } == true }
        return Outlook(due.map { null }, upcomingCount = upcoming.size, policyUse = title.policyUse)
    }
}
