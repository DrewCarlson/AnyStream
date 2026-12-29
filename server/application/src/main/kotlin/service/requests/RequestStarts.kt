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
import anystream.acquisition.wanted.RequestedDownloads
import anystream.db.AcquisitionDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RemoteId
import anystream.models.RequestIssue
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionProblem
import anystream.service.acquisition.TitleImporter
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val RETRY_INTERVAL = 1.minutes

/** The metadata provider was asked and had no answer. */
private val PROVIDER_RETRY_INTERVAL = 10.minutes

/**
 * Adds what was requested to a library, and lets the server look for it. Everything can be repeated.
 *
 * [RequestLocks] have to be held for the requests.
 */
@SingleIn(ServerScope::class)
@Inject
class RequestStarts(
    private val dao: MediaRequestDao,
    private val downloads: RequestedDownloads,
    private val importer: TitleImporter,
    private val metadataDao: MetadataDao,
    private val wantedDao: WantedTitleDao,
    private val acquisitionDao: AcquisitionDao,
    private val libraryDao: LibraryDao,
    private val importDao: LibraryImportDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val access: RequestAccess,
    private val notifier: RequestNotifier,
    private val clock: Clock,
) {
    private class Attempt(
        val at: Instant,
        val issue: RequestIssue?,
    )

    private val attempts = ConcurrentHashMap<Int, Attempt>()

    /** Whether enough time has passed since the last attempt. A person doesn't have to wait. */
    fun canTryAgain(id: Int): Boolean {
        val last = attempts[id] ?: return true
        val askedProvider = last.issue == RequestIssue.PROVIDER_UNREACHABLE || last.issue == RequestIssue.TITLE_NOT_FOUND
        val passed = clock.now() - last.at
        // The clock can have been set back.
        return passed.isNegative() || passed >= if (askedProvider) PROVIDER_RETRY_INTERVAL else RETRY_INTERVAL
    }

    /**
     * [prepare] and [grant], with the library and quality that a person has chosen for these requests. What keeps a request from going on is
     * stored with it.
     */
    suspend fun start(ids: Set<Int>) {
        ids.forEach { attempts[it] = Attempt(clock.now(), issue = null) }
        dao.findAll(ids).groupBy { it.libraryId to it.profileId }.forEach { (chosen, requests) ->
            val (libraryId, qualityProfileId) = chosen
            val some = requests.map { it.id!! }.toSet()
            val issues = prepare(some, libraryId, qualityProfileId)
            issues.forEach { (id, issue) ->
                remember(id, issue)
                setIssue(id, issue)
            }
            (some - issues.keys).forEach { grant(it) }
        }
    }

    private fun remember(
        id: Int,
        issue: RequestIssue,
    ) {
        attempts[id] = Attempt(clock.now(), issue)
    }

    private suspend fun setIssue(
        id: Int,
        issue: RequestIssue,
    ) {
        val granted = setOf(RequestState.STARTING, RequestState.APPROVED, RequestState.AVAILABLE)
        val changed = dao.move(listOf(id), granted, clock.now()) { if (it.grantedAt == null) it else it.copy(issue = issue) }
        notifier.tellChanged(changed.map { it.userId })
    }

    /**
     * Stores the title and the version of these requests for the same. Nothing is downloaded because of that.
     *
     * @param libraryId null for the usual one. Only for those who can use it.
     * @param qualityProfileId null for the default one. Only counts as long as it can be chosen.
     * @return why it isn't possible for some of them.
     */
    suspend fun prepare(
        ids: Set<Int>,
        libraryId: LibraryId? = null,
        qualityProfileId: QualityProfileId? = null,
    ): Map<Int, RequestIssue> {
        val requests = dao.findAll(ids).filterNot { it.state.isFinal }
        val first = requests.firstOrNull() ?: return emptyMap()
        val title = findTitle(first)
        val choices = chooseLibraries(requests, title, libraryId)
        val issues = choices.filterValues { it.libraryId == null }.mapValues { it.value.issue!! }.toMutableMap()
        choices
            .filterValues { it.libraryId != null }
            .entries
            .groupBy({ it.value.libraryId!! }, { it.key })
            .forEach { (chosen, some) ->
                try {
                    addTo(chosen, some.toSet(), first.remoteId, title?.id, qualityProfileId)
                    // It's the one from before when something loads there already.
                    if (libraryId != null) dao.choosePlace(some, chosen, qualityProfileId)
                } catch (e: AcquisitionException) {
                    val isUnknown = e.problem == AcquisitionProblem.TITLE_NOT_FOUND
                    val issue = if (isUnknown) RequestIssue.TITLE_NOT_FOUND else RequestIssue.PROVIDER_UNREACHABLE
                    some.forEach { issues[it] = issue }
                }
            }
        return issues
    }

    private suspend fun addTo(
        libraryId: LibraryId,
        ids: Set<Int>,
        remoteId: String,
        titleId: MetadataId?,
        qualityProfileId: QualityProfileId?,
    ) {
        if (titleId != null) {
            downloads.prepare(ids, titleId, libraryId, qualityProfileId)
        } else {
            val parsed = RemoteId.parse(remoteId) ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
            // Together with its version, so that no empty title is left in the library.
            importer.import(parsed, userId = null) { downloads.prepare(ids, it, libraryId, qualityProfileId) }
        }
    }

    private suspend fun findTitle(request: MediaRequestRow): Metadata? =
        request.metadataId?.let { metadataDao.find(it) } ?: metadataDao.findByRemoteId(request.remoteId)

    internal class LibraryChoice(
        val libraryId: LibraryId?,
        /** Set without a library. */
        val issue: RequestIssue? = null,
    )

    /**
     * Where the files of requests for the same title go, by their id. It's always a library that the user can use, and the same one
     * when all of them can.
     *
     * @param title null when the server doesn't have it.
     * @param chosen by a person, null for the usual one.
     */
    internal suspend fun chooseLibraries(
        requests: List<MediaRequestRow>,
        title: Metadata?,
        chosen: LibraryId?,
    ): Map<Int, LibraryChoice> {
        val kind = requests.firstOrNull()?.mediaKind ?: return emptyMap()
        val access = access.findAll(requests.map { it.userId })
        val present = wantedDao.findVersions(requests.mapNotNull { it.versionId }).associateBy { it.id }
        val libraries = findLibraries(kind)
        val setUp = importDao.findAll().map { it.libraryId }.toSet()
        val candidates = (findUsual(title, kind, libraries) + libraries.filter { it in setUp }).distinct()

        fun UserId.allows(id: LibraryId) = access[this]?.allowsLibrary(id) == true
        val common = candidates.firstOrNull { id -> requests.all { it.userId.allows(id) } }
        return requests.associate { request ->
            val userId = request.userId
            val used = request.versionId?.let(present::get)
            val isStuck = used != null && chosen != null && used.libraryId != chosen && isLoading(used.id)
            val own = when {
                used != null && (chosen == null || isStuck) && userId.allows(used.libraryId) -> used.libraryId
                chosen != null -> chosen.takeIf { it in libraries && userId.allows(it) }
                common != null -> common
                else -> candidates.firstOrNull { userId.allows(it) }
            }
            val minAge = title?.minAge ?: request.minAge
            val userAccess = access[userId] ?: RequestAccess.NOTHING
            val issue = when {
                userAccess == RequestAccess.NOTHING -> RequestIssue.NO_ACCESS
                !userAccess.allowsAge(minAge) -> RequestIssue.NOT_ALLOWED
                own != null -> null
                chosen == null && libraries.any { userId.allows(it) } -> RequestIssue.LIBRARY_NOT_SET_UP
                else -> RequestIssue.NO_LIBRARY
            }
            request.id!! to if (issue == null) LibraryChoice(own) else LibraryChoice(null, issue)
        }
    }

    /** The oldest one first, as ids start with their time. */
    private suspend fun findLibraries(kind: MediaKind): List<LibraryId> =
        libraryDao
            .fetchLibraries()
            .filter { it.mediaKind == kind }
            .map { it.id }
            .sortedBy { it.value }

    /** Where the title is wanted, and then where its files are. */
    private suspend fun findUsual(
        title: Metadata?,
        kind: MediaKind,
        libraries: List<LibraryId>,
    ): List<LibraryId> {
        if (title == null) return emptyList()
        val wanted = wantedDao
            .find(title.id)
            ?.versions
            .orEmpty()
            .map { it.libraryId }
        val ids = if (kind == MediaKind.TV) wantedDao.findEpisodes(listOf(title.id)).map { it.id } else listOf(title.id)
        return (wanted + libraries.filter { releaseDao.findVideos(it, ids).isNotEmpty() }).distinct()
    }

    private suspend fun isLoading(versionId: WantedVersionId): Boolean =
        acquisitionDao.findByVersion(versionId).any { (row, _) -> !row.state.isFinal && row.state != AcquisitionState.SEEDING }

    /** Lets the server download what the request asks for, when it's prepared and still has its grant. */
    suspend fun grant(id: Int) {
        val request = dao.find(id) ?: return
        val version = request.versionId?.let { wantedDao.findVersion(it) }
        if (request.grantedAt == null || version == null) return
        val current = access.find(request.userId) ?: RequestAccess.NOTHING
        val issue = findIssue(request, current, version.libraryId)
        if (issue != null) {
            remember(id, issue)
            return setIssue(id, issue)
        }
        val granted = downloads.grant(id)?.request ?: return
        // Something of it was deleted earlier.
        if (granted.state == RequestState.OPEN) notifier.tellWaiting(granted) else notifier.tellChanged(granted.userId)
    }

    private suspend fun findIssue(
        request: MediaRequestRow,
        access: ContentAccess,
        libraryId: LibraryId,
    ): RequestIssue? =
        when {
            access == RequestAccess.NOTHING -> RequestIssue.NO_ACCESS
            !access.allowsAge(findTitle(request)?.minAge ?: request.minAge) -> RequestIssue.NOT_ALLOWED
            !access.allowsLibrary(libraryId) -> RequestIssue.NO_LIBRARY
            else -> null
        }
}
