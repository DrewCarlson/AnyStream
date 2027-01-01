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
import anystream.acquisition.search.SearchPlanner
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.ShowChange
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.WantedStatuses
import anystream.acquisition.wanted.createSecondVersion
import anystream.acquisition.wanted.toStartOfDay
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.MonitoringChange
import anystream.db.QualityProfileDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.db.key
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.Namesake
import anystream.models.RefusalReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedState
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AutomationPreview
import anystream.models.api.ChooseFileBody
import anystream.models.api.LeftOutItem
import anystream.models.api.MonitoringPreview
import anystream.models.api.SearchNowResponse
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateEpisodesBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.WANTED_EPISODES_PAGE
import anystream.models.api.WANTED_SEARCH_COUNT_MAX
import anystream.models.api.WantedCount
import anystream.models.api.WantedEpisodeItem
import anystream.models.api.WantedEpisodesResponse
import anystream.models.api.WantedKey
import anystream.models.api.WantedListItem
import anystream.models.api.WantedListResponse
import anystream.models.api.WantedStatus
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Instant

private const val TITLES_PER_PAGE = 100
private const val IDS_AT_ONCE = 500

/** Nothing else is downloaded for these. */
private val HAS_DOWNLOAD = setOf(WantedState.DOWNLOADING, WantedState.NEEDS_ATTENTION)
private val BASE64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
private val TITLE_ORDER = compareBy<TitlePosition>({ it.sortKey }, { it.id })
private val EPISODE_ORDER = compareBy<ShownEpisode>({ it.season }, { it.number }, { it.id.value })

/** The file can't be chosen, as it would be taken away from these [episodes]. */
class ChooseFileConflictException(
    val episodes: List<AcquisitionEpisode>,
) : Exception("The file has other episodes")

/** Where a version is in the list, also after it was removed. */
private class TitlePosition(
    val sortKey: String,
    val id: String,
) {
    /** Titles can contain anything, and it's part of an address. */
    val cursor: String get() = "$id.${BASE64.encode(sortKey.encodeToByteArray())}"
}

private class ShownEpisode(
    val id: MetadataId,
    val season: Int,
    val number: Int,
    val title: String?,
) {
    val cursor: String get() = "$season-$number-${id.value}"
}

/**
 * All wanted movies and shows, and changes of many at once. Everything that a user can't see is treated as if it didn't exist.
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
    private val releaseDao: MediaLinkReleaseDao,
    private val wantedItems: WantedItems,
    private val statuses: WantedStatuses,
    private val previews: MonitoringPreviews,
    private val showChanges: ShowChanges,
    private val planner: SearchPlanner,
    private val clock: Clock,
) {
    private class Entry(
        val metadata: Metadata,
        val version: WantedVersionRow,
        /** Of the movie, or of all episodes of the show. */
        val counts: Map<WantedState, Int>,
    ) {
        val isMovie: Boolean get() = metadata.mediaType == MediaType.MOVIE
        val position = TitlePosition((metadata.sortTitle ?: metadata.title).orEmpty().lowercase(), version.id.value)

        /** Shows always have episodes that aren't monitored, that only matters when nothing else does. */
        val states: Set<WantedState> = counts.keys
            .filter { it != WantedState.NOT_MONITORED }
            .toSet()
            .ifEmpty { counts.keys }
    }

    /**
     * @property titles as they are after a change.
     * @property added versions that don't exist yet.
     */
    private class Change(
        val titles: List<WantedTitle>,
        val added: Set<WantedVersionId>,
    )

    /**
     * @property addedShows those that weren't wanted before.
     * @property turnedOff of shows, which don't need to be looked at for that.
     */
    private class AllChanges(
        val movies: Change,
        val shows: List<ShowChange>,
        val addedShows: List<AddedShow>,
        val wantedShows: Collection<WantedTitle>,
        val turnedOff: List<WantedVersionId>,
    ) {
        val showIds: List<MetadataId> get() = (wantedShows.map { it.title.metadataId } + addedShows.map { it.title.metadataId }).distinct()
    }

    /**
     * Sorted by title.
     *
     * @param state null for all. Shows count when some of their episodes have it.
     * @param kind null for movies and shows.
     * @param cursor [WantedListResponse.nextCursor] of the page before.
     */
    suspend fun find(
        access: ContentAccess,
        state: WantedState? = null,
        kind: MediaKind? = null,
        cursor: String? = null,
    ): WantedListResponse {
        val after = cursor?.let(::parseTitleCursor)
        val entries = findEntries(access, kind)
        // The last title can be gone or have another state since.
        val rest = entries.filter { after == null || TITLE_ORDER.compare(it.position, after) > 0 }
        val found = rest.filter { state == null || state in it.states }.take(TITLES_PER_PAGE + 1)
        val page = found.take(TITLES_PER_PAGE)
        return WantedListResponse(
            items = describe(page, access),
            counts = entries
                .flatMap { it.states }
                .groupingBy { it }
                .eachCount()
                .toModels(),
            nextCursor = page
                .lastOrNull()
                ?.position
                ?.cursor
                .takeIf { found.size > page.size },
        )
    }

    private fun parseTitleCursor(cursor: String): TitlePosition {
        val end = cursor.lastIndexOf('.')
        if (end < 0) throw InvalidWantedTitleException("Invalid cursor")
        val sortKey = try {
            BASE64.decode(cursor.substring(end + 1)).decodeToString()
        } catch (_: IllegalArgumentException) {
            throw InvalidWantedTitleException("Invalid cursor")
        }
        return TitlePosition(sortKey, cursor.take(end))
    }

    private suspend fun findEntries(
        access: ContentAccess,
        kind: MediaKind?,
    ): List<Entry> {
        val titles = wantedDao.findAllWanted(access)
        val metadata = titles
            .map { it.title.metadataId }
            .chunked(IDS_AT_ONCE)
            .flatMap { metadataDao.findAllByIds(it) }
            .associateBy { it.id }
        val movies = titles.filter { metadata[it.title.metadataId]?.mediaType == MediaType.MOVIE && kind != MediaKind.TV }
        val shows = titles.filter { metadata[it.title.metadataId]?.mediaType == MediaType.TV_SHOW && kind != MediaKind.MOVIE }
        val movieStates = if (movies.isEmpty()) emptyMap() else statuses.findStates(movies, access)
        val showCounts = if (shows.isEmpty()) emptyMap() else statuses.countStates(shows, access)
        val counts = movieStates.mapValues { (_, state) -> mapOf(state to 1) } + showCounts
        return (movies + shows)
            .flatMap { it.versions }
            .map { Entry(metadata.getValue(it.metadataId), it, counts[it.id].orEmpty()) }
            .sortedWith(compareBy(TITLE_ORDER) { it.position })
    }

    private suspend fun describe(
        page: List<Entry>,
        access: ContentAccess,
    ): List<WantedListItem> {
        if (page.isEmpty()) return emptyList()
        val (movies, shows) = page.partition { it.isMovie }
        val found = statuses.find(movies.map { WantedKey(it.version.id, it.version.metadataId) }, access)
        val airDates = itemDao.findNextAirDates(shows.map { it.version.id }, clock.now().toStartOfDay())
        val libraries = libraryDao.fetchLibraries().associate { it.id to it.name }
        val programs = sourceDao.findAll().associate { it.id to it.name }
        return page.map { entry ->
            val version = entry.version
            val status = found[WantedKey(version.id, version.metadataId)] ?: WantedStatus(entry.counts.keys.firstOrNull())
            WantedListItem(
                metadataId = entry.metadata.id,
                title = entry.metadata.title.orEmpty(),
                year = entry.metadata.firstAvailableAt
                    ?.toLocalDateTime(TimeZone.UTC)
                    ?.year,
                libraryName = libraries[version.libraryId].orEmpty(),
                version = version.toModel(programs, status.takeIf { entry.isMovie }),
                kind = if (entry.isMovie) MediaKind.MOVIE else MediaKind.TV,
                counts = if (entry.isMovie) emptyList() else entry.counts.toModels(),
                nextAirDate = airDates[version.id]?.toLocalDateTime(TimeZone.UTC)?.date,
            )
        }
    }

    /**
     * The episodes of a show, sorted by their seasons and numbers.
     *
     * @param versionId null for the first one that the user can see.
     * @param cursor [WantedEpisodesResponse.nextCursor] of the page before.
     */
    suspend fun findEpisodes(
        id: MetadataId,
        versionId: WantedVersionId?,
        state: WantedState?,
        season: Int?,
        access: ContentAccess,
        cursor: String?,
    ): WantedEpisodesResponse {
        val show = findVisible(listOf(id), access).singleOrNull { it.mediaType == MediaType.TV_SHOW } ?: throw titleNotFound()
        val versions = wantedDao.find(show.id, access)?.versions.orEmpty()
        val version = versions.find { versionId == null || it.id == versionId } ?: throw titleNotFound()
        val after = cursor?.let(::parseCursor)
        val states = statuses.findEpisodeStates(listOf(version), access)
        val monitored = itemDao
            .findByVersions(listOf(version.id))
            .filter { it.isMonitored == true }
            .map { it.metadataId }
            .toSet()
        val found = wantedDao
            .findEpisodes(listOf(show.id))
            .mapNotNull { episode ->
                val shownSeason = episode.season?.takeIf { season == null || it == season } ?: return@mapNotNull null
                val number = episode.number ?: return@mapNotNull null
                val present = states[WantedKey(version.id, episode.id)] ?: return@mapNotNull null
                ShownEpisode(episode.id, shownSeason, number, episode.title).takeIf { state == null || present == state }
            }.sortedWith(EPISODE_ORDER)
            .filter { after == null || EPISODE_ORDER.compare(it, after) > 0 }
        val page = found.take(WANTED_EPISODES_PAGE)
        val shown = statuses.find(page.map { WantedKey(version.id, it.id) }, access)
        return WantedEpisodesResponse(
            items = page.mapNotNull { episode ->
                WantedEpisodeItem(
                    id = episode.id,
                    season = episode.season,
                    number = episode.number,
                    title = episode.title,
                    isMonitored = episode.id in monitored,
                    status = shown[WantedKey(version.id, episode.id)] ?: return@mapNotNull null,
                )
            },
            nextCursor = page.lastOrNull()?.cursor.takeIf { found.size > page.size },
        )
    }

    private fun parseCursor(cursor: String): ShownEpisode {
        val parts = cursor.split('-', limit = 3)
        val season = parts.first().toIntOrNull()
        val number = parts.getOrNull(1)?.toIntOrNull()
        if (season == null || number == null || parts.size < 3) throw InvalidWantedTitleException("Invalid cursor")
        return ShownEpisode(MetadataId(parts[2]), season, number, title = null)
    }

    /** Monitors seasons and episodes, or not. Throws an [OutdatedPreviewException] when something else would be searched. */
    suspend fun updateEpisodes(
        id: MetadataId,
        body: UpdateEpisodesBody,
        requester: Requester,
    ) {
        val change = findEpisodeChange(id, body, requester)
        previews.check(body.expected) { previews.expectShows(listOf(change)) }
        wantedItems.changeShows(listOf(change))
    }

    /** What [updateEpisodes] would search, without storing anything. */
    suspend fun previewEpisodes(
        id: MetadataId,
        body: UpdateEpisodesBody,
        requester: Requester,
    ): MonitoringPreview = previews.describe(previews.expectShows(listOf(findEpisodeChange(id, body, requester))))

    private suspend fun findEpisodeChange(
        id: MetadataId,
        body: UpdateEpisodesBody,
        requester: Requester,
    ): ShowChange {
        if (body.seasons.isEmpty() && body.episodeIds.isEmpty()) throw InvalidWantedTitleException("No season or episode")
        val show = findChangeableShow(id, requester.access)
        val choices = showChanges.choose(id, body.seasons, body.episodeIds, body.isMonitored, requester.userId)
        return ShowChange(show, choices = choices, includesMissing = body.includesMissing)
    }

    /** Whether sites have another show with this name, so that their releases have to say more than that. */
    suspend fun setNamesake(
        id: MetadataId,
        hasNamesake: Boolean,
        access: ContentAccess,
    ) {
        findChangeableShow(id, access)
        wantedDao.setNamesake(id, if (hasNamesake) Namesake.FOUND else Namesake.ACCEPTED)
        wantedItems.refresh(listOf(id))
    }

    /** What applies to all versions of a show can only be changed by a user who sees them. */
    private suspend fun findChangeableShow(
        id: MetadataId,
        access: ContentAccess,
    ): WantedTitle {
        val metadata = findVisible(listOf(id), access).singleOrNull() ?: throw titleNotFound()
        wantedDao.find(id, access) ?: throw titleNotFound()
        if (metadata.mediaType != MediaType.TV_SHOW) throw AcquisitionException(AcquisitionProblem.TITLE_NOT_SUPPORTED)
        val show = wantedDao.find(id) ?: throw titleNotFound()
        if (!show.versions.isAllVisible(access)) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
        return show
    }

    /**
     * Movies and shows that aren't wanted yet are added when they get monitored, shows only with a rule or seasons. Throws an
     * [OutdatedPreviewException] when something else would be searched.
     */
    suspend fun changeMonitoring(
        body: UpdateMonitoringBody,
        requester: Requester,
    ) {
        val changes = findChanges(body, requester)
        previews.check(body.expected) { expect(changes, body, requester) }
        changeMovies(changes.movies, body, requester)
        changeShows(changes, body)
        wantedItems.refresh(changes.movies.titles.map { it.title.metadataId } + changes.showIds)
    }

    private suspend fun changeMovies(
        change: Change,
        body: UpdateMonitoringBody,
        requester: Requester,
    ) {
        change.titles.forEach { title ->
            val added = title.versions.filter { it.id in change.added }
            val (second, first) = added.partition { it.followsId != null }
            val isNew = first.all { wantedDao.add(title.title, it).id == it.id }
            if (isNew) second.forEach { wantedDao.addVersion(title.title, it) }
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
            now = clock.now(),
        )
    }

    private suspend fun changeShows(
        changes: AllChanges,
        body: UpdateMonitoringBody,
    ) {
        val now = clock.now()
        val profile = body.qualityProfileId
        if (profile != null && changes.wantedShows.isNotEmpty()) {
            wantedDao.changeAll(
                ids = changes.wantedShows.flatMap { it.versions }.map { it.id },
                titleIds = emptyList(),
                isMonitored = null,
                qualityProfileId = profile,
                availability = null,
                now = now,
            )
        }
        if (changes.turnedOff.isNotEmpty()) wantedDao.setMonitored(changes.turnedOff, false, now)
        if (changes.shows.isNotEmpty()) wantedItems.changeShows(changes.shows)
        if (changes.addedShows.isNotEmpty()) showChanges.store(changes.addedShows)
    }

    /** Doesn't change anything. */
    suspend fun previewMonitoring(
        body: UpdateMonitoringBody,
        requester: Requester,
    ): MonitoringPreview = previews.describe(expect(findChanges(body, requester), body, requester))

    private suspend fun expect(
        changes: AllChanges,
        body: UpdateMonitoringBody,
        requester: Requester,
    ): MonitoringPreviews.Expected {
        // Another profile alone can replace files as well.
        val changesProfile = changes.shows.isEmpty() && body.qualityProfileId != null && body.isMonitored != false
        val shows = if (changesProfile) findShowChanges(changes.wantedShows, body, requester, isWithoutSettings = true) else changes.shows
        return previews.expectMovies(changes.movies.titles) + previews.expectShows(shows + changes.addedShows.map { it.change })
    }

    private suspend fun findChanges(
        body: UpdateMonitoringBody,
        requester: Requester,
    ): AllChanges {
        val profile = body.qualityProfileId
        if (profile != null && profileDao.find(profile) == null) throw InvalidWantedTitleException("Unknown quality profile")
        val ids = body.metadataIds.distinct()
        if (body.seasons != null && ids.size > 1) throw InvalidWantedTitleException("Seasons of several shows")
        val titles = findVisible(ids, requester.access)
        val movies = titles.filter { it.mediaType == MediaType.MOVIE }.map { it.id }
        val shows = titles.filter { it.mediaType == MediaType.TV_SHOW }.map { it.id }
        val present = wantedDao.findAll(movies + shows, requester.access).associateBy { it.title.metadataId }
        val hasShowSettings = body.rule != null || body.seasons != null
        val missing = titles.filter { title ->
            val isShow = title.mediaType == MediaType.TV_SHOW
            body.isMonitored == true && title.id !in present && (title.mediaType == MediaType.MOVIE || (isShow && hasShowSettings))
        }
        val versions = createVersions(missing, body, requester)
        val second = createSecondVersions(versions, movies.toSet())
        val wantedShows = present.filterKeys { it in shows }.values
        return AllChanges(
            movies = findMovieChange(
                present = present.filterKeys { it in movies }.values,
                added = versions.filter { it.metadataId in movies },
                body = body,
                requester = requester,
                second = second,
            ),
            shows = findShowChanges(wantedShows, body, requester),
            addedShows = versions.filter { it.metadataId in shows }.map { version ->
                val wish = ShowWish(body.rule, body.seasons, includesMissing = body.includesMissing)
                showChanges.findAdded(version.metadataId, version, profile, wish, requester, second[version.metadataId])
            },
            wantedShows = wantedShows,
            turnedOff = if (body.isMonitored == false) wantedShows.flatMap { it.versions }.map { it.id } else emptyList(),
        )
    }

    private suspend fun findShowChanges(
        present: Collection<WantedTitle>,
        body: UpdateMonitoringBody,
        requester: Requester,
        isWithoutSettings: Boolean = false,
    ): List<ShowChange> {
        val changesSettings = body.rule != null || body.seasons != null || !body.keepsChoices
        // The rest is changed without looking at each episode.
        if (present.isEmpty() || (body.isMonitored != true && !changesSettings && !isWithoutSettings)) return emptyList()
        val all = wantedDao.findAll(present.map { it.title.metadataId }).associateBy { it.title.metadataId }
        return present.mapNotNull { visible ->
            val id = visible.title.metadataId
            val before = all[id] ?: return@mapNotNull null
            val isAllVisible = before.versions.isAllVisible(requester.access)
            if (body.seasons != null && !isAllVisible) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
            val visibleIds = visible.versions.map { it.id }.toSet()
            val versions = before.versions.map { version ->
                if (version.id in visibleIds) {
                    version.copy(
                        isMonitored = body.isMonitored ?: (version.isMonitored == true),
                        qualityProfileId = body.qualityProfileId ?: version.qualityProfileId,
                    )
                } else {
                    version
                }
            }
            val rule = body.rule ?: if (body.seasons != null) before.title.rule ?: MonitoringRule.NONE else before.title.rule
            val choices = when {
                !isAllVisible -> MonitoringChange()
                body.seasons != null -> showChanges.chooseOnly(id, body.seasons.orEmpty(), rule, requester.userId)
                else -> MonitoringChange(removesAll = !body.keepsChoices)
            }
            val title = if (isAllVisible) showChanges.changeRule(before.title, rule) else before.title
            showChanges.createChange(before, WantedTitle(title, versions), choices, body.includesMissing)
        }
    }

    private fun findMovieChange(
        present: Collection<WantedTitle>,
        added: List<WantedVersionRow>,
        body: UpdateMonitoringBody,
        requester: Requester,
        second: Map<MetadataId, WantedVersionRow>,
    ): Change {
        val now = clock.now()
        val changed = present.map { title ->
            WantedTitle(
                title.title.copy(availability = body.availability ?: title.title.availability),
                title.versions.map { version ->
                    val isMonitored = body.isMonitored ?: (version.isMonitored == true)
                    version.copy(
                        qualityProfileId = body.qualityProfileId ?: version.qualityProfileId,
                        isMonitored = isMonitored,
                        monitoredAt = if (isMonitored) version.monitoredAt ?: now else version.monitoredAt,
                    )
                },
            )
        }
        val new = added.map { version ->
            val title = WantedTitleRow(version.metadataId, availability = body.availability, addedBy = requester.userId, addedAt = now)
            WantedTitle(title, listOfNotNull(version, second[version.metadataId]))
        }
        return Change(changed + new, new.flatMap { it.versions }.map { it.id }.toSet())
    }

    /** Movies, shows, seasons and episodes. */
    private suspend fun findVisible(
        ids: List<MetadataId>,
        access: ContentAccess,
    ): List<Metadata> =
        if (access.isLimited) {
            ids.mapNotNull { metadataDao.find(it, access) }
        } else {
            ids.chunked(IDS_AT_ONCE).flatMap { metadataDao.findAllByIds(it) }
        }

    /** One for each title. In the library that has its files, or else in the chosen or only one. */
    private suspend fun createVersions(
        titles: List<Metadata>,
        body: UpdateMonitoringBody,
        requester: Requester,
    ): List<WantedVersionRow> {
        if (titles.isEmpty()) return emptyList()
        val (movies, shows) = titles.partition { it.mediaType == MediaType.MOVIE }
        val libraries = libraryDao.fetchLibraries().filter { library ->
            val isNeeded = (library.mediaKind == MediaKind.MOVIE && movies.isNotEmpty()) ||
                (library.mediaKind == MediaKind.TV && shows.isNotEmpty())
            isNeeded && requester.access.allowsLibrary(library.id)
        }
        val chosen = body.libraryId
        if (chosen != null && libraries.none { it.id == chosen }) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
        val profiles = body.qualityProfileId
            ?.let { profile -> titles.associate { it.id to profile } }
            ?: profileDao.findForTitles(titles.map { it.id }).mapValues { it.value.id }
        val now = clock.now()

        suspend fun create(
            ids: List<MetadataId>,
            items: Map<MetadataId, MetadataId>,
            kind: MediaKind,
        ): List<WantedVersionRow> {
            val possible = libraries.filter { it.mediaKind == kind }.map { it.id }
            val withFile = HashMap<MetadataId, LibraryId>()
            // The chosen one comes first, as several can have files of a title.
            possible.sortedByDescending { it == chosen }.forEach { library ->
                items.keys
                    .chunked(IDS_AT_ONCE)
                    .flatMap { releaseDao.findVideos(library, it) }
                    .flatMap { it.titleIds }
                    .mapNotNull(items::get)
                    .forEach { withFile.putIfAbsent(it, library) }
            }
            val usual = chosen?.takeIf { it in possible } ?: possible.singleOrNull()
            return ids.map { id ->
                WantedVersionRow(
                    id = WantedVersionId(ObjectId.next()),
                    metadataId = id,
                    libraryId = withFile[id] ?: usual ?: throw AcquisitionException(AcquisitionProblem.LIBRARY_REQUIRED),
                    qualityProfileId = profiles.getValue(id),
                    createdAt = now,
                    isMonitored = true,
                    monitoredAt = now,
                )
            }
        }

        val movieIds = movies.map { it.id }
        val showIds = shows.map { it.id }
        val episodes = if (showIds.isEmpty()) emptyMap() else wantedDao.findEpisodes(showIds).associate { it.id to it.showId }
        return create(movieIds, movieIds.associateWith { it }, MediaKind.MOVIE) + create(showIds, episodes, MediaKind.TV)
    }

    /** By their titles, see [createSecondVersion]. */
    private suspend fun createSecondVersions(
        versions: List<WantedVersionRow>,
        movies: Set<MetadataId>,
    ): Map<MetadataId, WantedVersionRow> {
        val new = wantedDao.findNew(versions.map { it.metadataId })
        return versions
            .filter { it.metadataId in new }
            .mapNotNull { profileDao.createSecondVersion(it, isShow = it.metadataId !in movies) }
            .associateBy { it.metadataId }
    }

    /**
     * What it means when the server downloads movies and episodes by itself.
     *
     * @param versionIds null for all monitored ones that no other program takes care of.
     * @param without episodes that aren't downloaded although they look like it.
     */
    suspend fun preview(
        access: ContentAccess,
        versionIds: Collection<WantedVersionId>? = null,
        without: Set<WantedKey> = emptySet(),
    ): AutomationPreview {
        val ids = versionIds?.toSet()

        fun isIncluded(version: WantedVersionRow) = if (ids == null) version.managedBy == null else version.id in ids

        val movies = wantedDao.findMovies(access)
        val movieIds = movies.map { it.title.metadataId }.toSet()
        val shows = wantedDao.findAllWanted(access).filter { it.title.metadataId !in movieIds }
        val states = statuses.findStates(movies, access)
        val showVersions = shows.flatMap { it.versions }.filter(::isIncluded)
        val loading = if (showVersions.isEmpty()) emptySet() else statuses.findLoading(showVersions, access)
        val expected = previews.expectMovies(movies) { isIncluded(it) && states[it.id] !in HAS_DOWNLOAD } +
            previews.expectEpisodes(showVersions) { it in loading || it in without }
        return AutomationPreview(
            missingCount = expected.missing.size,
            missingBytes = expected.missingBytes,
            freeBytes = previews.findFreeBytes(expected),
            upgradeCount = expected.upgradeCount,
            missingTitleCount = expected.missing.distinctBy { it.version.metadataId }.size,
        )
    }

    private fun WantedItemRow.isAvailable(now: Instant) = availableAt?.let { it <= now } == true

    /** What a request names, in a version that the user can see. */
    private class Named(
        val key: WantedKey,
        val metadata: Metadata,
    ) {
        /** A season or show stands for its episodes. */
        val isGroup: Boolean get() = metadata.mediaType == MediaType.TV_SEASON || metadata.mediaType == MediaType.TV_SHOW
    }

    /** Searches in the background, without those that aren't available yet or can't be searched. */
    suspend fun search(
        body: SearchWantedBody,
        requester: Requester,
    ): SearchNowResponse {
        val keys = body.items.distinct()
        if (keys.size > WANTED_SEARCH_COUNT_MAX) throw InvalidWantedTitleException("Too many titles")
        val found = findVisible(keys.map { it.metadataId }.distinct(), requester.access).associateBy { it.id }
        val versions = wantedDao
            .findAll(found.values.map { it.titleId }.distinct(), requester.access)
            .flatMap { it.versions }
            .associateBy { it.id }
        val named = keys.mapNotNull { key ->
            val metadata = found[key.metadataId] ?: return@mapNotNull null
            Named(key, metadata).takeIf { versions[key.versionId]?.metadataId == metadata.titleId }
        }
        if (named.isEmpty()) throw titleNotFound()
        // The dates can have changed since the page was loaded.
        wantedItems.refresh(named.map { it.metadata.titleId }.distinct())
        val now = clock.now()
        val (groups, single) = named.partition { it.isGroup }
        val items = itemDao.findAll(single.map { it.metadata.id }).associateBy { it.key }
        val searched = single.map { it.key }.filter { body.ignoresDate || items[it]?.isAvailable(now) == true }
        val episodes = findSearchedEpisodes(groups, versions, now)
        val gone = episodes.filter { it.fileState == WantedFileState.GONE }.map { it.key }
        // The other episodes of a season can have files that a person has chosen, those stay.
        val searchedAgain = if (body.isGroup) searched.filter { items[it]?.fileState == WantedFileState.GONE } else searched
        val again = if (body.downloadsAgain) searchedAgain + gone else emptyList()
        if (again.isNotEmpty()) wantedItems.allowAgain(again)
        val expanded = episodes.map { it.key }.filter { body.downloadsAgain || it !in gone }
        val all = (single.map { it.key } + expanded).distinct()
        val answer = if (all.isEmpty()) {
            SearchNowResponse()
        } else {
            planner.searchNow(all, requester, body.ignoresDate, isNamed = keys.size == 1 && groups.isEmpty() && !body.isGroup)
        }
        val leftOut = if (body.downloadsAgain) emptyList() else gone.filter { it !in all }
        return if (leftOut.isEmpty()) answer else SearchNowResponse(answer.leftOut + describeGone(leftOut))
    }

    private suspend fun describeGone(keys: List<WantedKey>): List<LeftOutItem> {
        val titles = keys
            .map { it.metadataId }
            .distinct()
            .chunked(IDS_AT_ONCE)
            .flatMap { metadataDao.findAllByIds(it) }
            .associate { it.id to it.title.orEmpty() }
        return keys.map { LeftOutItem(it, titles[it.metadataId].orEmpty(), RefusalReason.FILE_GONE) }
    }

    /** What is missing or could be better in these seasons and shows, and what was deleted. */
    private suspend fun findSearchedEpisodes(
        groups: List<Named>,
        versions: Map<WantedVersionId, WantedVersionRow>,
        now: Instant,
    ): List<WantedItemRow> {
        if (groups.isEmpty()) return emptyList()
        val seasons = wantedDao.findEpisodes(groups.map { it.metadata.titleId }.distinct()).associate { it.id to it.season }
        val items = itemDao.findByVersions(groups.map { it.key.versionId }).groupBy { it.versionId }
        return groups
            .flatMap { group ->
                val isSeason = group.metadata.mediaType == MediaType.TV_SEASON
                val own = items[group.key.versionId].orEmpty().filter { item ->
                    val season = seasons[item.metadataId]
                    if (isSeason) season != null && season == group.metadata.index else (season ?: 0) > 0
                }
                val isOn = versions[group.key.versionId]?.isMonitored == true
                val monitored = own.filter { isOn && it.isMonitored == true }
                // Whoever asks for a season that isn't monitored wants all of it.
                if (isSeason && monitored.isEmpty()) own else monitored
            }.distinctBy { it.key }
            .filter { item ->
                item.isAvailable(now) &&
                    when (item.fileState) {
                        WantedFileState.NONE, WantedFileState.GONE -> true
                        WantedFileState.BELOW_TARGET -> !item.keepsFile
                        WantedFileState.COMPLETE, WantedFileState.UNKNOWN_SOURCE, WantedFileState.UNCLEAR -> false
                    }
            }
    }

    /**
     * The file isn't replaced by itself from then on. Throws a [ChooseFileConflictException] when it would be taken away from other
     * episodes.
     */
    suspend fun chooseFile(
        id: MetadataId,
        body: ChooseFileBody,
        access: ContentAccess,
    ) {
        val title = findVisible(listOf(id), access).singleOrNull() ?: throw titleNotFound()
        val itemId = when (title.mediaType) {
            MediaType.MOVIE -> {
                id
            }

            MediaType.TV_SHOW -> {
                val episode = body.itemId ?: throw InvalidWantedTitleException("No episode")
                if (wantedDao.findEpisodes(listOf(id)).none { it.id == episode }) {
                    throw AcquisitionException(AcquisitionProblem.EPISODES_NOT_FOUND)
                }
                episode
            }

            else -> {
                throw titleNotFound()
            }
        }
        val version = wantedDao.find(id, access)?.versions?.find { it.id == body.versionId } ?: throw titleNotFound()
        val file = releaseDao.findVideos(version.libraryId, listOf(itemId)).find { it.link.id == body.mediaLinkId }
            ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        val others = wantedItems.chooseFile(version, itemId, file).toSet()
        if (others.isEmpty()) return
        throw ChooseFileConflictException(
            wantedDao.findEpisodes(listOf(id)).filter { it.id in others }.map { episode ->
                AcquisitionEpisode(episode.id, episode.season ?: 0, episode.number ?: 0, episode.title)
            },
        )
    }
}

private val Metadata.titleId: MetadataId get() = rootId ?: id

private fun Map<WantedState, Int>.toModels(): List<WantedCount> = toSortedMap().map { (state, count) -> WantedCount(state, count) }
