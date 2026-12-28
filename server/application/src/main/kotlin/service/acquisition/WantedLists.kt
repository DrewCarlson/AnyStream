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
package anystream.service.acquisition

import anystream.acquisition.AcquisitionException
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.search.SearchPlanner
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.WantedStatuses
import anystream.acquisition.wanted.estimateBytes
import anystream.acquisition.wanted.toProfile
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedState
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AutomationPreview
import anystream.models.api.ChooseFileBody
import anystream.models.api.MonitoringPreview
import anystream.models.api.SearchNowResponse
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.WANTED_SEARCH_COUNT_MAX
import anystream.models.api.WantedCount
import anystream.models.api.WantedListItem
import anystream.models.api.WantedListResponse
import anystream.models.api.WantedStatus
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

private const val MOVIES_PER_PAGE = 100

/** Nothing else is downloaded for these. */
private val HAS_DOWNLOAD = setOf(WantedState.DOWNLOADING, WantedState.NEEDS_ATTENTION)

/**
 * All wanted movies, and changes of many at once. Everything that a user can't see is treated as if it didn't exist.
 *
 * Throws an [AcquisitionException] when something isn't possible.
 */
@SingleIn(ServerScope::class)
@Inject
class WantedLists(
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val metadataDao: MetadataDao,
    private val libraryDao: LibraryDao,
    private val profileDao: QualityProfileDao,
    private val sourceDao: ImportSourceDao,
    private val searchDao: TitleSearchDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val wantedItems: WantedItems,
    private val statuses: WantedStatuses,
    private val space: SpaceCheck,
    private val planner: SearchPlanner,
    private val clock: Clock,
) {
    private class Entry(
        val movie: Metadata,
        val title: WantedTitle,
        val version: WantedVersionRow,
    )

    /**
     * @property titles as they are after a change.
     * @property added versions that don't exist yet.
     */
    private class Change(
        val titles: List<WantedTitle>,
        val added: Set<WantedVersionId>,
    )

    /**
     * Sorted by title.
     *
     * @param state null for all.
     * @param cursor [WantedListResponse.nextCursor] of the page before.
     */
    suspend fun find(
        access: ContentAccess,
        state: WantedState? = null,
        cursor: String? = null,
    ): WantedListResponse {
        val titles = wantedDao.findMovies(access)
        val movies = metadataDao.findAllByIds(titles.map { it.title.metadataId }).associateBy { it.id }
        val entries = titles
            .flatMap { title -> title.versions.mapNotNull { version -> movies[version.metadataId]?.let { Entry(it, title, version) } } }
            .sortedWith(compareBy({ (it.movie.sortTitle ?: it.movie.title).orEmpty().lowercase() }, { it.version.id.value }))
        val states = statuses.findStates(titles, access)
        // Of the whole list, as the state of the last movie can have changed since.
        val rest = when (cursor) {
            null -> entries
            else -> entries.dropWhile { it.version.id.value != cursor }.drop(1)
        }
        val found = rest.filter { state == null || states[it.version.id] == state }.take(MOVIES_PER_PAGE + 1)
        val page = found.take(MOVIES_PER_PAGE)
        return WantedListResponse(
            items = describe(page, states, access),
            counts = states.values
                .groupingBy { it }
                .eachCount()
                .toSortedMap()
                .map { (state, count) -> WantedCount(state, count) },
            nextCursor = page
                .lastOrNull()
                ?.version
                ?.id
                ?.value
                .takeIf { found.size > page.size },
        )
    }

    private suspend fun describe(
        page: List<Entry>,
        states: Map<WantedVersionId, WantedState>,
        access: ContentAccess,
    ): List<WantedListItem> {
        if (page.isEmpty()) return emptyList()
        val found = statuses.find(page.map { it.title }.distinct(), access)
        val libraries = libraryDao.fetchLibraries().associate { it.id to it.name }
        val programs = sourceDao.findAll().associate { it.id to it.name }
        return page.map { entry ->
            val version = entry.version
            WantedListItem(
                metadataId = entry.movie.id,
                title = entry.movie.title.orEmpty(),
                year = entry.movie.firstAvailableAt
                    ?.toLocalDateTime(TimeZone.UTC)
                    ?.year,
                libraryName = libraries[version.libraryId].orEmpty(),
                version = version.toModel(programs, found[version.id] ?: WantedStatus(states[version.id])),
            )
        }
    }

    /** Movies that aren't wanted yet are added when they get monitored. */
    suspend fun changeMonitoring(
        body: UpdateMonitoringBody,
        requester: Requester,
    ) {
        val change = findChange(body, requester)
        val now = clock.now()
        change.titles.forEach { title ->
            title.versions.filter { it.id in change.added }.forEach { wantedDao.add(title.title, it) }
        }
        val ids = change.titles.map { it.title.metadataId }
        val visible = wantedDao.findAll(ids, requester.access).associate { it.title.metadataId to it.versions.size }
        // It applies to the versions that the user can't see as well.
        val withoutHidden = wantedDao.findAll(ids).filter { visible[it.title.metadataId] == it.versions.size }.map { it.title.metadataId }
        wantedDao.changeAll(
            ids = change.titles
                .flatMap { it.versions }
                .map { it.id }
                .filterNot { it in change.added },
            titleIds = withoutHidden,
            isMonitored = body.isMonitored,
            qualityProfileId = body.qualityProfileId,
            availability = body.availability,
            now = now,
        )
        wantedItems.refresh(ids)
    }

    /** Doesn't change anything. */
    suspend fun previewMonitoring(
        body: UpdateMonitoringBody,
        requester: Requester,
    ): MonitoringPreview {
        val expected = expect(findChange(body, requester).titles)
        return MonitoringPreview(expected.missing.size, expected.upgradeCount, expected.missingBytes)
    }

    private suspend fun findChange(
        body: UpdateMonitoringBody,
        requester: Requester,
    ): Change {
        val profile = body.qualityProfileId
        if (profile != null && profileDao.find(profile) == null) throw InvalidWantedTitleException("Unknown quality profile")
        val movies = findVisibleMovies(body.metadataIds.distinct(), requester.access)
        val present = wantedDao.findAll(movies, requester.access).associateBy { it.title.metadataId }
        val missing = if (body.isMonitored == true) movies.filterNot { it in present } else emptyList()
        val added = createTitles(missing, body, requester)
        val now = clock.now()
        val changed = present.values.map { title ->
            WantedTitle(
                title.title.copy(availability = body.availability ?: title.title.availability),
                title.versions.map { version ->
                    val isMonitored = body.isMonitored ?: (version.isMonitored == true)
                    version.copy(
                        qualityProfileId = profile ?: version.qualityProfileId,
                        isMonitored = isMonitored,
                        monitoredAt = if (isMonitored) version.monitoredAt ?: now else version.monitoredAt,
                    )
                },
            )
        }
        return Change(changed + added, added.flatMap { it.versions }.map { it.id }.toSet())
    }

    private suspend fun findVisibleMovies(
        ids: List<MetadataId>,
        access: ContentAccess,
    ): List<MetadataId> {
        val found = if (access.isLimited) ids.mapNotNull { metadataDao.find(it, access) } else metadataDao.findAllByIds(ids)
        return found.filter { it.mediaType == MediaType.MOVIE }.map { it.id }
    }

    /** In the library that has the file, or else in the chosen or only one. */
    private suspend fun createTitles(
        ids: List<MetadataId>,
        body: UpdateMonitoringBody,
        requester: Requester,
    ): List<WantedTitle> {
        if (ids.isEmpty()) return emptyList()
        val libraries = libraryDao
            .fetchLibraries()
            .filter { it.mediaKind == MediaKind.MOVIE && requester.access.allowsLibrary(it.id) }
            .map { it.id }
        val chosen = body.libraryId
        if (chosen != null && chosen !in libraries) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
        val withFile = HashMap<MetadataId, LibraryId>()
        libraries.forEach { library ->
            releaseDao.findVideos(library, ids).flatMap { it.titleIds }.forEach { withFile.putIfAbsent(it, library) }
        }
        val usual = chosen ?: libraries.singleOrNull()
        val profile = findProfile(body.qualityProfileId)
        val now = clock.now()
        return ids.map { id ->
            val version = WantedVersionRow(
                id = WantedVersionId(ObjectId.next()),
                metadataId = id,
                libraryId = withFile[id] ?: usual ?: throw AcquisitionException(AcquisitionProblem.LIBRARY_REQUIRED),
                qualityProfileId = profile,
                createdAt = now,
                isMonitored = true,
                monitoredAt = now,
            )
            val title = WantedTitleRow(id, availability = body.availability, addedBy = requester.userId, addedAt = now)
            WantedTitle(title, listOf(version))
        }
    }

    private suspend fun findProfile(id: QualityProfileId?): QualityProfileId =
        id ?: profileDao.findDefault()?.id ?: throw InvalidWantedTitleException("There is no quality profile")

    /**
     * What it means when the server downloads movies by itself.
     *
     * @param versionIds null for all monitored ones that no other program takes care of.
     */
    suspend fun preview(
        access: ContentAccess,
        versionIds: Collection<WantedVersionId>? = null,
    ): AutomationPreview {
        val ids = versionIds?.toSet()
        val movies = wantedDao.findMovies(access)
        val states = statuses.findStates(movies, access)
        val expected = expect(movies) { version ->
            (if (ids == null) version.managedBy == null else version.id in ids) && states[version.id] !in HAS_DOWNLOAD
        }
        val spaces = expected.missing.distinctBy { it.libraryId to it.directoryId }.map { space.find(it) }
        return AutomationPreview(
            missingCount = expected.missing.size,
            missingBytes = expected.missingBytes,
            freeBytes = spaces
                .filterNotNull()
                .distinctBy { it.diskId }
                .sumOf { (it.freeBytes - it.reservedBytes).coerceAtLeast(0) }
                .takeIf { spaces.isNotEmpty() && null !in spaces },
            upgradeCount = expected.upgradeCount,
        )
    }

    private class Expected(
        val missing: List<WantedVersionRow>,
        val missingBytes: Long,
        val upgradeCount: Int,
    )

    /** Of the monitored versions that [isIncluded]. The other ones still matter for whose file is whose. */
    private suspend fun expect(
        titles: List<WantedTitle>,
        isIncluded: (WantedVersionRow) -> Boolean = { true },
    ): Expected {
        val items = wantedItems.preview(titles)
        val now = clock.now()
        val versions = titles.flatMap { it.versions }.filter { it.isMonitored == true && isIncluded(it) }
        val movies = metadataDao.findAllByIds(versions.map { it.metadataId }.distinct()).associateBy { it.id }
        val loaded = searchDao
            .findInfos(movies.keys)
            .filter { it.datesLoadedAt != null }
            .map { it.metadataId }
            .toSet()
        val missing = versions.filter { version ->
            val item = items[version.id] ?: return@filter false
            // Until its dates are loaded, the date of the item is only a guess that can be months too late.
            val isOut = version.metadataId !in loaded && movies[version.metadataId]?.firstAvailableAt?.let { it <= now } != false
            item.fileState == WantedFileState.NONE && (item.isAvailable(now) || isOut)
        }
        val runtimes = missing.associate { it.metadataId to movies[it.metadataId]?.runtime }
        val profiles = profileDao.findAll().associate { it.id to it.toProfile() }
        return Expected(
            missing = missing,
            missingBytes = missing.sumOf { profiles[it.qualityProfileId]?.estimateBytes(runtimes[it.metadataId]) ?: 0 },
            upgradeCount = versions.count { version ->
                items[version.id]?.let { it.fileState == WantedFileState.BELOW_TARGET && !it.keepsFile } == true
            },
        )
    }

    private fun WantedItemRow.isAvailable(now: Instant) = availableAt?.let { it <= now } == true

    /** Searches in the background, without those that aren't available yet or can't be searched. */
    suspend fun search(
        body: SearchWantedBody,
        requester: Requester,
    ): SearchNowResponse {
        val keys = body.items.distinct()
        if (keys.size > WANTED_SEARCH_COUNT_MAX) throw InvalidWantedTitleException("Too many movies")
        val movies = findVisibleMovies(keys.map { it.metadataId }.distinct(), requester.access)
        val versions = wantedDao
            .findAll(movies, requester.access)
            .flatMap { it.versions }
            .associate { it.id to it.metadataId }
        val visible = keys.filter { versions[it.versionId] == it.metadataId }
        if (visible.isEmpty()) throw titleNotFound()
        // The dates can have changed since the page was loaded.
        wantedItems.refresh(movies)
        val now = clock.now()
        val items = itemDao.findAll(movies).associateBy { it.versionId }
        val searched = visible.filter { body.ignoresDate || items[it.versionId]?.isAvailable(now) == true }
        if (body.downloadsAgain && searched.isNotEmpty()) wantedItems.allowAgain(searched)
        return planner.searchNow(visible, requester, body.ignoresDate)
    }

    /** The file isn't replaced by itself from then on. */
    suspend fun chooseFile(
        id: MetadataId,
        body: ChooseFileBody,
        access: ContentAccess,
    ) {
        val movie = findVisibleMovies(listOf(id), access).singleOrNull() ?: throw titleNotFound()
        val version = wantedDao.find(movie, access)?.versions?.find { it.id == body.versionId } ?: throw titleNotFound()
        val file = releaseDao.findVideos(version.libraryId, listOf(movie)).find { it.link.id == body.mediaLinkId }
            ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        wantedItems.chooseFile(version, file)
    }
}
