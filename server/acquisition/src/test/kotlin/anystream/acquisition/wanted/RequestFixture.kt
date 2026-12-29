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

import anystream.acquisition.tracking.TrackerFixture
import anystream.db.CreateRequestResult
import anystream.db.DeletedTitleDao
import anystream.db.LibraryDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.createMediaRequest
import anystream.models.AcquisitionState
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RequestIssue
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.time.Instant

/** Users who ask for movies and shows, and an administrator who decides about it. */
internal class RequestFixture(
    private val db: DSLContext,
    private val tracking: TrackerFixture,
) {
    private val clock = tracking.clock
    private val users = mutableMapOf<String, UserId>()
    val dao = MediaRequestDao(db)
    val deletedTitles = DeletedTitles(DeletedTitleDao(db), LibraryDao(db), tracking.files, tracking.fs)
    lateinit var deleted: DeletedRequests
        private set
    lateinit var check: RequestCheck
        private set
    lateinit var downloads: RequestedDownloads
        private set

    /** Since the server was started again. */
    fun connect(items: WantedItems) {
        deleted = DeletedRequests(dao, deletedTitles, tracking.wantedDao, tracking.itemDao, items, clock)
        check = RequestCheck(
            requestDao = dao,
            wantedDao = tracking.wantedDao,
            metadataDao = MetadataDao(db),
            accessDao = UserAccessDao(db),
            userDao = UserDao(db),
            deleted = deleted,
            items = items,
            clock = clock,
        )
        downloads = RequestedDownloads(
            requestDao = dao,
            wantedDao = tracking.wantedDao,
            itemDao = tracking.itemDao,
            metadataDao = MetadataDao(db),
            profileDao = QualityProfileDao(db),
            acquisitionDao = tracking.dao,
            searchDao = ReleaseSearchDao(db),
            deletedTitles = deletedTitles,
            items = items,
            judges = tracking.judges,
            clock = clock,
        )
    }

    suspend fun user(name: String): UserId = users.getOrPut(name) { tracking.library.addUser(name, setOf(Permission.ViewCollection)) }

    suspend fun turnOff(
        name: String,
        isDisabled: Boolean = true,
    ) = UserDao(db).updateDisabled(user(name), isDisabled, isOidcEnabled = false)

    /** @param isAutomatic whether the server says yes by itself. */
    suspend fun ask(
        titleId: String,
        season: Int? = null,
        user: String = "user",
        kind: MediaKind = MediaKind.MOVIE,
        isAutomatic: Boolean = false,
    ): MediaRequestRow {
        val request = createMediaRequest(user(user), "wire:$titleId").copy(
            mediaKind = kind,
            season = season,
            needsApproval = !isAutomatic,
            state = if (isAutomatic) RequestState.STARTING else RequestState.OPEN,
            grantedAt = clock.now().takeIf { isAutomatic },
            createdAt = clock.now(),
        )
        return dao.create(request, dailyLimit = null).shouldBeInstanceOf<CreateRequestResult.Created>().request
    }

    suspend fun request(id: Int): MediaRequestRow = dao.find(id).shouldNotBeNull()

    /** The administrator says yes, and nothing else happens yet. */
    suspend fun decide(id: Int) {
        val admin = user("admin")
        val now = clock.now()
        dao.move(listOf(id), setOf(RequestState.OPEN), now) {
            it.copy(state = RequestState.STARTING, grantedAt = now, decidedBy = admin, decidedAt = now, issue = null)
        }
    }

    suspend fun prepare(id: Int) {
        val request = request(id)
        downloads.prepare(setOf(id), request.titleId, tracking.library.libraryId(request.mediaKind), qualityProfileId = null)
    }

    private val MediaRequestRow.titleId: MetadataId get() = MetadataId(remoteId.removePrefix("wire:"))

    /** All that happens after somebody has said yes, also when it was interrupted before. */
    suspend fun start(id: Int): MediaRequestRow {
        prepare(id)
        downloads.grant(id)
        return request(id)
    }

    suspend fun approve(id: Int): MediaRequestRow {
        decide(id)
        return start(id)
    }

    suspend fun askAndApprove(
        titleId: String,
        season: Int? = null,
        user: String = "user",
        kind: MediaKind = MediaKind.MOVIE,
    ): MediaRequestRow = approve(ask(titleId, season, user, kind).id!!)

    suspend fun deny(id: Int) = downloads.end(setOf(id), RequestState.DENIED, user("admin"))

    suspend fun version(request: MediaRequestRow): WantedVersionRow =
        tracking.wantedDao.findVersion(request(request.id!!).versionId.shouldNotBeNull()).shouldNotBeNull()

    /** The state goes on like the downloads and files do. */
    suspend fun follow() {
        for (request in dao.findActive()) {
            val versionId = request.versionId ?: continue
            val since = request.grantedAt ?: continue
            val items = tracking.itemDao.findByVersions(listOf(versionId)).filter { covers(request, it.metadataId) }
            val hasFile = items.any { it.fileState != WantedFileState.NONE && it.fileState != WantedFileState.GONE }
            val hasDownload = tracking.dao.findByVersion(versionId).any { entry ->
                val state = entry.acquisition.state
                entry.acquisition.createdAt >= since && state != AcquisitionState.FAILED && state != AcquisitionState.CANCELLED &&
                    entry.items.any { covers(request, it.metadataId) }
            }
            if (request.state == RequestState.STARTING && hasDownload) move(request, RequestState.APPROVED)
            if (request(request.id!!).state == RequestState.APPROVED && hasFile) move(request, RequestState.AVAILABLE)
        }
    }

    private suspend fun move(
        request: MediaRequestRow,
        to: RequestState,
    ) = dao.move(listOf(request.id!!), setOf(RequestState.STARTING, RequestState.APPROVED), clock.now()) {
        it.copy(state = to, readyAt = clock.now().takeIf { to == RequestState.AVAILABLE })
    }

    /** Worked out here from the ids, and not by what the server itself uses. */
    private fun covers(
        request: MediaRequestRow,
        id: MetadataId,
    ): Boolean {
        if (request.mediaKind == MediaKind.MOVIE) return true
        val season = id.value
            .substringAfterLast("-s")
            .substringBefore('e')
            .toInt()
        return season != 0 && (request.season == null || request.season == season)
    }

    /** The requests that let the server download the [item]. */
    suspend fun findFor(item: WantedItemRow): List<MediaRequestRow> =
        dao.findGrants(listOf(item.versionId))[item.versionId].orEmpty().filter { covers(it, item.metadataId) }

    /** Whether a person has allowed something after [since], when it was deleted. */
    suspend fun hasPersonAllowed(
        item: WantedItemRow,
        since: Instant,
    ): Boolean = findFor(item).any { request -> request.decidedBy != null && request.decidedAt.let { it != null && it > since } }

    /** Those that wait for a person because something was deleted. */
    suspend fun findAskedAboutDeleted(): List<Int> = dao.findActive().filter { it.issue == RequestIssue.WAS_DELETED }.map { it.id!! }
}
