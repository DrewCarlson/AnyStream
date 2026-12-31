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

import anystream.acquisition.search.ReleaseJudges
import anystream.acquisition.tracking.FoundTarget
import anystream.db.AcquisitionDao
import anystream.db.EndedRequests
import anystream.db.GrantedItems
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.covers
import anystream.di.ServerScope
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionState
import anystream.models.LibraryId
import anystream.models.MediaRequestRow
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RequestIssue
import anystream.models.RequestProblem
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock

private val MISSING_STATES = setOf(WantedFileState.NONE, WantedFileState.GONE)

/** Without a file from then on. */
private val LOST_STATES = setOf(AcquisitionState.FAILED, AcquisitionState.CANCELLED)

/** A release can't be downloaded for requests. Nothing was downloaded. */
class RequestChoiceException(
    val problem: RequestProblem,
) : Exception("Request: $problem")

/**
 * Downloads for what users have requested. It only adds what has no file, and never changes what is monitored. Files are never
 * replaced or removed because of a request.
 */
@SingleIn(ServerScope::class)
@Inject
class RequestedDownloads(
    private val requestDao: MediaRequestDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val metadataDao: MetadataDao,
    private val profileDao: QualityProfileDao,
    private val acquisitionDao: AcquisitionDao,
    private val searchDao: ReleaseSearchDao,
    private val deletedTitles: DeletedTitles,
    private val items: WantedItems,
    private val judges: ReleaseJudges,
    private val clock: Clock,
) {
    /**
     * Stores the version that these requests are downloaded for. A new one isn't monitored, and a present one stays as it is.
     *
     * What loads for another version already stays there. When the server looks for the chosen quality in another version already, it's
     * that one. A new title gets a second version as well when that's set.
     *
     * @param qualityProfileId null for the one of its kind, see [canChooseQuality].
     * @return those that have it now, none when somebody has removed the title meanwhile.
     */
    suspend fun prepare(
        ids: Set<Int>,
        titleId: MetadataId,
        libraryId: LibraryId,
        qualityProfileId: QualityProfileId?,
    ): List<MediaRequestRow> {
        val type = metadataDao.find(titleId)?.mediaType
        if (type != MediaType.MOVIE && type != MediaType.TV_SHOW) return emptyList()
        // Nothing is added meanwhile for another version that they had before.
        val prepared = judges.decide(titleId) {
            val movable = requestDao.findAll(ids).filterNot { isLoadingElsewhere(it, libraryId) }
            val userId = movable.firstOrNull()?.userId ?: return@decide emptyList()
            val version = addVersion(titleId, libraryId, qualityProfileId, userId, isShow = type == MediaType.TV_SHOW)
            requestDao.prepare(movable.map { it.id!! }, version.id, clock.now())
        }
        if (prepared.isNotEmpty()) items.refresh(listOf(titleId))
        return prepared
    }

    /** Its download can have been added since somebody has chosen another library. It would be loaded twice otherwise. */
    private suspend fun isLoadingElsewhere(
        request: MediaRequestRow,
        libraryId: LibraryId,
    ): Boolean {
        val version = request.versionId?.let { wantedDao.findVersion(it) } ?: return false
        if (version.libraryId == libraryId) return false
        return isLoading(version.id)
    }

    /** Whether something loads for the version or for the one that was added with it. It has to stay in its library then. */
    suspend fun isLoading(versionId: WantedVersionId): Boolean =
        findWithSecond(versionId).any { id ->
            acquisitionDao.findByVersion(id).any { (download, _) -> !download.state.isFinal && download.state != AcquisitionState.SEEDING }
        }

    private suspend fun findWithSecond(versionId: WantedVersionId): List<WantedVersionId> =
        listOf(versionId) + wantedDao.findSecondVersions(listOf(versionId)).map { it.id }

    private suspend fun addVersion(
        titleId: MetadataId,
        libraryId: LibraryId,
        qualityProfileId: QualityProfileId?,
        userId: UserId,
        isShow: Boolean,
    ): WantedVersionRow {
        val now = clock.now()
        val isNew = titleId in wantedDao.findNew(listOf(titleId))
        val chosen = qualityProfileId?.let { profileDao.find(it) }
        val profile = chosen ?: profileDao.findForTitle(titleId)
        val title = WantedTitleRow(metadataId = titleId, addedBy = userId, addedAt = now)
        val new = WantedVersionRow(
            id = WantedVersionId(ObjectId.next()),
            metadataId = titleId,
            libraryId = libraryId,
            qualityProfileId = profile.id,
            createdAt = now,
            isMonitored = false,
        )
        val version = wantedDao.add(title, new)
        // Somebody else can have added the title meanwhile.
        if (isNew && version.id == new.id) profileDao.createSecondVersion(version, isShow)?.let { wantedDao.addVersion(title, it) }
        if (chosen == null || chosen.id == version.qualityProfileId) return version
        // It would be downloaded twice when both looked for it.
        val sought = wantedDao
            .find(titleId)
            ?.versions
            .orEmpty()
            .find { it.isMonitored == true && it.libraryId == libraryId && it.qualityProfileId == chosen.id }
        if (sought != null) return sought
        // A second version that is like this one then isn't downloaded for requests, see MediaRequestDao.
        if (canChooseQuality(version.id)) {
            wantedDao.changeAll(
                ids = listOf(version.id),
                titleIds = emptyList(),
                isMonitored = null,
                qualityProfileId = chosen.id,
                availability = null,
                now = now,
            )
        }
        return version
    }

    /** Whether nothing depends on the quality of the version yet, or of the one that was added with it. */
    suspend fun canChooseQuality(versionId: WantedVersionId): Boolean {
        val version = wantedDao.findVersion(versionId) ?: return false
        val ids = findWithSecond(versionId)
        return version.isMonitored != true &&
            version.managedBy == null &&
            requestDao.findGrants(listOf(versionId)).isEmpty() &&
            itemDao.findByVersions(ids).all { it.fileState in MISSING_STATES } &&
            ids.all { id -> acquisitionDao.findByVersion(id).all { it.acquisition.state in LOST_STATES } }
    }

    /**
     * Lets the server download what a prepared request asks for. When the server has granted it by itself and something was deleted
     * earlier, a person is asked first and nothing changes.
     *
     * @return null when the request has no grant or version anymore.
     */
    suspend fun grant(id: Int): GrantedItems? {
        val request = requestDao.find(id) ?: return null
        val titleId = request.metadataId ?: return null
        val versionId = request.versionId ?: return null
        val grantedAt = request.grantedAt ?: return null
        // Only items that exist can be granted.
        items.refresh(listOf(titleId))
        val granted = judges.decide(titleId) {
            val missing = itemDao.findByVersions(listOf(versionId)).filter { it.fileState in MISSING_STATES }
            requestDao.grant(id, grantedAt, deletedTitles.find(missing.map { it.metadataId }), clock.now())
        }
        if (granted != null) items.refresh(listOf(titleId))
        return granted
    }

    /** Nothing more is downloaded for these requests until they're granted again, see [MediaRequestDao.suspend]. */
    suspend fun suspend(ids: Set<Int>) {
        requestDao
            .findAll(ids)
            .mapNotNull { request -> request.metadataId?.let { it to request.id!! } }
            .groupBy({ it.first }, { it.second })
            .forEach { (titleId, ofTitle) ->
                judges.decide(titleId) { requestDao.suspend(ofTitle, clock.now()) }
                items.refresh(listOf(titleId))
            }
    }

    /**
     * Ends requests, see [MediaRequestDao.end]. No download starts for them afterwards, and what loads goes on.
     *
     * @param decidedBy null for the server.
     */
    suspend fun end(
        ids: Set<Int>,
        to: RequestState,
        decidedBy: UserId?,
        answer: String? = null,
    ): EndedRequests {
        val ended = mutableListOf<MediaRequestRow>()
        val failures = mutableMapOf<Int, RequestProblem>()
        var left = ids
        // One can get its title meanwhile.
        while (left.isNotEmpty()) {
            val titles = requestDao.findAll(left).associate { it.id!! to it.metadataId }
            val results = left.groupBy { titles[it] }.map { (titleId, ofTitle) ->
                if (titleId == null) {
                    requestDao.end(ofTitle, to, titleId = null, decidedBy, clock.now(), answer)
                } else {
                    judges.decide(titleId) { requestDao.end(ofTitle, to, titleId, decidedBy, clock.now(), answer) }
                }
            }
            results.forEach {
                ended += it.ended
                failures += it.failures
            }
            left = results.flatMap { it.left }.toSet()
        }
        items.refresh(ended.mapNotNull { it.metadataId }.distinct())
        return EndedRequests(ended, failures, left = emptySet())
    }

    /**
     * Asks again about a request whose release was chosen by hand and didn't work.
     *
     * @return null when it has a grant or something of it loads.
     */
    suspend fun reopen(id: Int): MediaRequestRow? {
        val titleId = requestDao.find(id)?.metadataId ?: return reopenNow(id)
        return judges.decide(titleId) { reopenNow(id) }
    }

    private suspend fun reopenNow(id: Int): MediaRequestRow? {
        val request = requestDao.find(id)?.takeIf { it.grantedAt == null } ?: return null
        if (hasDownload(request)) return null
        return requestDao
            .move(listOf(id), setOf(RequestState.STARTING), clock.now()) {
                if (it.grantedAt == null) it.copy(state = RequestState.OPEN, issue = RequestIssue.DOWNLOAD_FAILED) else it
            }.singleOrNull()
            ?.takeIf { it.state == RequestState.OPEN }
    }

    /** Also one that another release is still looked for, and one that has just been imported. */
    private suspend fun hasDownload(request: MediaRequestRow): Boolean {
        val versionId = request.versionId ?: return false
        val scope = findScope(versionId) ?: return false
        return acquisitionDao.findByVersion(versionId).any { entry ->
            val download = entry.acquisition
            val brings = entry.items.any { item ->
                (item.state == AcquisitionItemState.WANTED || item.state == AcquisitionItemState.IMPORTED) &&
                    scope.isOf(request, item.metadataId)
            }
            brings && when (download.state) {
                AcquisitionState.CANCELLED -> false
                AcquisitionState.FAILED -> searchDao.isWithoutNext(download.id)
                AcquisitionState.SEEDING, AcquisitionState.FINISHED -> request.chosenAt?.let { download.createdAt >= it } == true
                else -> true
            }
        }
    }

    /** What decides which episodes requests for a version ask for. */
    private class RequestScopes(
        val versionId: WantedVersionId,
        val seasons: Map<MetadataId, Int?>,
        val order: String?,
    ) {
        fun isOf(
            request: MediaRequestRow,
            itemId: MetadataId,
        ): Boolean = request.versionId == versionId && request.covers(seasons[itemId], order)
    }

    private suspend fun findScope(versionId: WantedVersionId): RequestScopes? {
        val titleId = wantedDao.findVersion(versionId)?.metadataId ?: return null
        return RequestScopes(
            versionId = versionId,
            seasons = wantedDao.findEpisodes(listOf(titleId)).associate { it.id to it.season },
            order = wantedDao.findAppliedOrders(listOf(titleId))[titleId],
        )
    }

    /**
     * Whether somebody can choose a release for these requests, which has to be for their title and version, and for nothing that none of
     * them asks for. Specials can only come with all episodes. Throws a [RequestChoiceException] otherwise.
     */
    internal suspend fun checkChoice(
        ids: Set<Int>,
        target: FoundTarget,
    ) {
        val requests = requestDao.findAll(ids)
        val scope = target.version?.let { findScope(it.id) }
        val isPossible = scope != null &&
            requests.size == ids.size &&
            requests.all { it.versionId == scope.versionId } &&
            requests.any { !it.state.isFinal } &&
            target.items.all { item ->
                val isSpecial = scope.seasons[item] == 0
                requests.any { scope.isOf(it, item) || (isSpecial && it.season == null && target.items.size > 1) }
            }
        if (!isPossible) throw RequestChoiceException(RequestProblem.ALREADY_DECIDED)
    }

    /**
     * The last look before the chosen release is downloaded, in [ReleaseJudges.decide].
     *
     * @param broughtItems what the release has.
     * @return those that wait for it, none when nobody does anymore. Nothing changes then.
     */
    internal suspend fun choose(
        ids: Set<Int>,
        versionId: WantedVersionId,
        broughtItems: Set<MetadataId>,
        userId: UserId?,
    ): Set<Int> {
        val scope = findScope(versionId) ?: return emptySet()
        val present = itemDao
            .findByVersions(listOf(versionId))
            .filter { it.fileState !in MISSING_STATES }
            .map { it.metadataId }
            .toSet()
        val missing = broughtItems - present
        val chosen = requestDao.findAll(ids).filter { request -> !request.state.isFinal && missing.any { scope.isOf(request, it) } }
        val now = clock.now()
        val states = RequestState.entries.filterNot { it.isFinal }.toSet()
        return requestDao
            .move(chosen.map { it.id!! }, states, now) { request ->
                if (request.state == RequestState.OPEN) {
                    request.copy(state = RequestState.STARTING, chosenAt = now, decidedBy = userId, decidedAt = now, issue = null)
                } else {
                    request.copy(chosenAt = now)
                }
            }.map { it.id!! }
            .toSet()
    }
}
