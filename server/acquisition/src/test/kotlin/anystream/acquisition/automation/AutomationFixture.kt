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
package anystream.acquisition.automation

import anystream.acquisition.importing.createLengthOf
import anystream.acquisition.importing.encode
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.search.GroupStatistics
import anystream.acquisition.search.NextRelease
import anystream.acquisition.search.ReleaseFeeds
import anystream.acquisition.search.ReleaseSearch
import anystream.acquisition.search.ReleaseStarter
import anystream.acquisition.search.SearchPlanner
import anystream.acquisition.search.ShowCheck
import anystream.acquisition.tracking.ReversedSecrets
import anystream.acquisition.tracking.TrackerFixture
import anystream.acquisition.wanted.EpisodeOffers
import anystream.acquisition.wanted.RequestFixture
import anystream.acquisition.wanted.StoredReleases
import anystream.acquisition.wanted.WantedDownloads
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.WantedJudge
import anystream.acquisition.wanted.WantedStarts
import anystream.acquisition.wanted.WantedSuggestions
import anystream.db.AutomationStateDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.ReleaseBlocking
import anystream.db.ReleaseFeedDao
import anystream.db.ReleaseGroupStatsDao
import anystream.db.ReleaseOrderDao
import anystream.db.ReleaseProviderDao
import anystream.db.ReleaseSearchDao
import anystream.db.SeasonGroupDao
import anystream.db.SettingsDao
import anystream.db.StoredReleaseDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.replaceReleaseDates
import anystream.db.replaceTitleSearch
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.ColonStyle
import anystream.models.DownloadClientType
import anystream.models.EpisodeStyle
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.ReleaseSearchRow
import anystream.models.TitleReleaseDateRow
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.DSLContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.fileSize
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Dates of releases have no time. */
internal val START_OF_DAY = Instant.parse("2026-12-27T00:00:00Z")

/** The movie that most tests are about. */
internal const val RIVER = "movie"
internal const val RIVER_720 = "Quiet.River.2026.720p.WEB-DL.x264-GROUP"
internal const val RIVER_1080 = "Quiet.River.2026.1080p.WEB-DL.x264-GROUP"

/**
 * Everything that downloads movies and episodes by itself, with sites whose releases appear at their time. The time jumps from one point at
 * which the server has something to do to the next, so that weeks can pass.
 */
internal class AutomationFixture(
    val db: DSLContext,
) {
    val tracking = TrackerFixture(db)
    val clock = tracking.clock
    val now: Instant get() = clock.now()
    val sites = TimelineSites(clock)
    val stateDao = AutomationStateDao(db)
    val storedDao = StoredReleaseDao(db)
    val searchDao = ReleaseSearchDao(db)
    val feedDao = ReleaseFeedDao(db)
    val itemDao = WantedItemDao(db)
    val providerDao = ReleaseProviderDao(db)
    val orderDao = ReleaseOrderDao(db)
    val orders = FakeShowOrders()
    val statistics = GroupStatistics(ReleaseGroupStatsDao(db), clock)
    val seasonGroupDao = SeasonGroupDao(db)
    val requests = RequestFixture(db, tracking)

    lateinit var providers: ReleaseProviders
        private set
    lateinit var clockCheck: ClockCheck
        private set
    lateinit var items: WantedItems
        private set
    lateinit var automation: AutomationState
        private set
    lateinit var search: ReleaseSearch
        private set
    lateinit var starter: ReleaseStarter
        private set
    lateinit var places: DownloadPlaces
        private set
    lateinit var next: NextRelease
        private set
    lateinit var showCheck: ShowCheck
        private set
    lateinit var downloads: WantedDownloads
        private set
    lateinit var feeds: ReleaseFeeds
        private set
    lateinit var planner: SearchPlanner
        private set

    /** How often everything is looked through. */
    var checkInterval: Duration = 1.hours
    private var checkedAt = Instant.DISTANT_PAST

    /** Called with everything that is loading, each time that something happens. */
    var onDownload: suspend (AcquisitionRow) -> Unit = {}

    /** Called after each step of the planner. */
    var onStep: suspend () -> Unit = {}

    init {
        connect()
    }

    /** Only what was stored is left. */
    fun restart() {
        tracking.restart()
        checkedAt = Instant.DISTANT_PAST
        connect()
    }

    private fun connect() {
        providers = createProviders()
        clockCheck = ClockCheck(clock)
        items = createItems()
        requests.connect(items)
        automation = AutomationState(stateDao, tracking.states, clockCheck, items, clock)
        search = ReleaseSearch(providers, tracking.judges)
        starter = createStarter()
        places = DownloadPlaces(stateDao, SettingsDao(db), clock)
        next = createNextRelease()
        showCheck = createShowCheck()
        downloads = createDownloads()
        feeds = ReleaseFeeds(
            providers = providers,
            clients = tracking.clients,
            automation = automation,
            judges = tracking.judges,
            downloads = downloads,
            feedDao = feedDao,
            wantedDao = tracking.wantedDao,
            itemDao = itemDao,
            metadataDao = MetadataDao(db),
            searchDao = TitleSearchDao(db),
            automationDao = stateDao,
            statistics = statistics,
            clock = clock,
        )
        planner = SearchPlanner(
            search = search,
            providers = providers,
            clients = tracking.clients,
            judges = tracking.judges,
            automation = automation,
            places = places,
            downloads = downloads,
            items = items,
            states = tracking.states,
            titles = { tracking.titles[it] },
            showCheck = showCheck,
            automationDao = stateDao,
            statistics = statistics,
            storedDao = storedDao,
            wantedDao = tracking.wantedDao,
            itemDao = itemDao,
            metadataDao = MetadataDao(db),
            scope = CoroutineScope(EmptyCoroutineContext),
            clock = clock,
        )
    }

    private fun createDownloads(): WantedDownloads {
        val stored = StoredReleases(storedDao, searchDao, tracking.wantedDao, itemDao, providers, ReversedSecrets)
        val judge = WantedJudge(tracking.judges, showCheck, tracking.wantedDao, stored)
        val starts = WantedStarts(automation, stateDao, places, starter, showCheck, stored, tracking.wantedDao, itemDao, clock)
        return WantedDownloads(
            automation = automation,
            judges = tracking.judges,
            judge = judge,
            stored = stored,
            starts = starts,
            episodes = EpisodeOffers(automation, judge, starts, stored, searchDao, clock),
            suggestions = WantedSuggestions(
                stored = stored,
                storedDao = storedDao,
                searchDao = searchDao,
                wantedDao = tracking.wantedDao,
                itemDao = itemDao,
                judges = tracking.judges,
                starter = starter,
                queue = tracking.queue,
                clock = clock,
            ),
            storedDao = storedDao,
            wantedDao = tracking.wantedDao,
            itemDao = itemDao,
            clock = clock,
        )
    }

    /** With a client, and a library whose files get names. */
    suspend fun setUp(mode: AutomationMode = AutomationMode.ON): AutomationFixture {
        tracking.addClient(DownloadClientType.QBITTORRENT)
        LibraryImportDao(db).save(
            LibraryImportRow(
                libraryId = tracking.library.libraryId(MediaKind.MOVIE),
                titleFolderPattern = "{title} ({year})",
                filePattern = "{title} ({year})",
                colonStyle = ColonStyle.SMART,
                episodeStyle = EpisodeStyle.PREFIXED_RANGE,
            ),
        )
        tracking.fs.getPath("/movie").createDirectories()
        stateDao.setMode(mode)
        return this
    }

    /** @param limit of all requests in a day, null for none. */
    suspend fun addSite(
        id: String = "site",
        hasLatest: Boolean = true,
        pageSize: Int = 100,
        limit: Int? = null,
        needsThanks: Boolean = false,
        allowsThanks: Boolean = false,
    ): TimelineSite {
        providerDao.save(
            ReleaseProviderRow(
                id = ReleaseProviderId(id),
                isEnabled = true,
                priority = 25,
                minimumSeeders = 1,
                needsBothGoals = false,
                packNeedsBothGoals = false,
                multiLanguages = "[]",
                searchLimit = limit,
                allowsThanks = allowsThanks,
            ),
        )
        return sites.add(id, hasLatest, pageSize, needsThanks)
    }

    /**
     * A movie that is monitored from now on, and missing.
     *
     * @param availableAt when it can be bought or streamed, null when nobody knows.
     */
    suspend fun addMovie(
        id: String = RIVER,
        title: String = "Quiet River",
        availableAt: Instant? = now,
        change: (WantedVersionRow) -> WantedVersionRow = { it },
    ): WantedVersionRow {
        val movieId = addTitle(id, title, availableAt)
        val version = createWantedVersion(movieId, tracking.library.libraryId(MediaKind.MOVIE)).copy(createdAt = now, monitoredAt = now)
        val stored = tracking.wantedDao.add(createWantedTitle(movieId).copy(addedAt = now), change(version))
        items.refresh(listOf(movieId))
        return stored
    }

    /** A movie that nobody has looked for yet. */
    suspend fun addTitle(
        id: String = RIVER,
        title: String = "Quiet River",
        availableAt: Instant? = now,
    ): MetadataId {
        val movieId = tracking.library.addMovie(id, hasFile = false)
        tracking.addTitle(id, title, availableAt?.year?.coerceAtMost(now.year))
        db
            .update(METADATA)
            .set(METADATA.TITLE, title)
            .where(METADATA.ID.eq(movieId))
            .execute()
        setDate(id, availableAt)
        return movieId
    }

    /** Somebody deletes the files of the movie, which the server only knows after a while. */
    suspend fun deleteMovie(
        id: String = RIVER,
        isNoticed: Boolean = true,
    ) {
        val libraryId = tracking.library.libraryId(MediaKind.MOVIE)
        MediaLinkReleaseDao(db).findVideos(libraryId, listOf(MetadataId(id))).forEach { file ->
            MediaLinkDao(db).deleteById(file.link.id)
            tracking.fs.getPath(file.link.filePath.shouldNotBeNull()).deleteIfExists()
        }
        if (isNoticed) items.refresh(listOf(MetadataId(id)))
    }

    private val Instant.year: Int get() = toLocalDateTime(TimeZone.UTC).year

    /** The metadata has a new date for the movie, or none anymore. */
    suspend fun setDate(
        id: String,
        availableAt: Instant?,
    ) {
        val movieId = MetadataId(id)
        val dates = listOfNotNull(availableAt).map {
            TitleReleaseDateRow(movieId, ReleaseDateType.DIGITAL, "", it.toLocalDateTime(TimeZone.UTC).date)
        }
        db.replaceReleaseDates(movieId, dates)
        db.replaceTitleSearch(TitleSearchInfoRow(movieId, originalLanguage = "en", datesLoadedAt = now), emptyList())
        db
            .update(METADATA)
            // It was in the cinemas before, and its releases have that year.
            .set(METADATA.FIRST_AVAILABLE_AT, availableAt?.coerceAtMost(START_OF_DAY))
            .where(METADATA.ID.eq(movieId))
            .execute()
        items.refresh(listOf(movieId))
    }

    suspend fun item(version: WantedVersionRow): WantedItemRow = itemDao.find(version.id, version.metadataId).shouldNotBeNull()

    suspend fun findStored(version: WantedVersionRow): ReleaseSearchRow? = item(version).storedSearchId?.let { searchDao.find(it) }

    /** The names of the stored releases, the best one first. */
    suspend fun findStoredTitles(version: WantedVersionRow): List<String> =
        item(version).storedSearchId?.let { id -> searchDao.findResults(id).map { it.releaseTitle } }.orEmpty()

    /** All that were ever started, the oldest first. */
    suspend fun findDownloads(): List<AcquisitionRow> =
        tracking.dao
            .findEntries(tracking.everybody.access, AcquisitionState.entries.toSet())
            .map { it.acquisition }
            .sortedBy { it.createdAt }

    suspend fun findDownloaded(): List<String> = findDownloads().map { it.releaseTitle }

    /** Until the [end], or as long as a test wants. */
    suspend fun advanceTo(end: Instant) {
        while (true) {
            work()
            if (now >= end) return
            clock.advance(minOf(findNextTime(), end) - now)
        }
    }

    suspend fun advance(duration: Duration) = advanceTo(now + duration)

    /** What the server does at one point in time. */
    suspend fun work() {
        if (now - checkedAt >= checkInterval) {
            items.repair()
            downloads.check()
            checkedAt = now
        }
        if (feeds.findWait() == Duration.ZERO) feeds.run()
        while (planner.run()) onStep()
        for (download in findDownloads().filter { !it.state.isFinal && it.state != AcquisitionState.SEEDING }) onDownload(download)
        next.run()
        automation.checkFailures()
    }

    private suspend fun findNextTime(): Instant {
        // Something is due, but has to wait.
        val isBlocked = itemDao.findDue(now).isNotEmpty() || storedDao.findDue(now).isNotEmpty()
        val times = listOfNotNull(
            planner.findNextTime(),
            feeds.findWait()?.let { now + it },
            now + if (isBlocked) 10.minutes else checkInterval,
        )
        return times.filter { it > now }.min()
    }

    /** The download has ended, and its movie has a file from then on. */
    suspend fun importMovie(download: AcquisitionRow) {
        endImport(download)
        val movieId = download.metadataId.shouldNotBeNull()
        val libraryId = tracking.library.libraryId(MediaKind.MOVIE)
        val releases = MediaLinkReleaseDao(db)
        val path = tracking.fs.getPath("/movie/$movieId.mkv")
        tracking.writeLibraryFile(download.releaseTitle, path)
        if (releases.findVideos(libraryId, listOf(movieId)).isEmpty()) tracking.registerFile(path.toString(), movieId)
        val file = releases.findVideos(libraryId, listOf(movieId)).single().link
        db
            .update(MEDIA_LINK)
            .set(MEDIA_LINK.SIZE_BYTES, path.fileSize())
            .where(MEDIA_LINK.ID.eq(file.id))
            .execute()
        releases.save(
            MediaLinkReleaseRow(
                mediaLinkId = file.id,
                versionId = download.versionId,
                acquisitionId = download.id,
                releaseTitle = download.releaseTitle,
                origin = ReleaseOrigin.IMPORTED,
                release = ReleaseParser(clock).parse(download.releaseTitle)?.encode(),
                tier = download.tier,
                points = download.points,
                importedAt = now,
            ),
        )
        items.refresh(listOf(movieId))
    }

    /**
     * A file of the version that the server didn't import.
     *
     * @param duration null when it couldn't be measured.
     */
    suspend fun addForeignFile(
        version: WantedVersionRow,
        releaseTitle: String,
        origin: ReleaseOrigin = ReleaseOrigin.FILE_NAME,
        duration: Duration? = 100.minutes,
    ) {
        val path = tracking.fs.getPath("/movie/${version.metadataId}.mkv")
        tracking.writeLibraryFile(releaseTitle, path)
        tracking.registerFile(path.toString(), version.metadataId)
        val releases = MediaLinkReleaseDao(db)
        val file = releases.findVideos(version.libraryId, listOf(version.metadataId)).single().link
        if (duration != null) MediaLinkDao(db).insertStreamDetails(listOf(createLengthOf(file, duration)))
        releases.save(
            MediaLinkReleaseRow(
                mediaLinkId = file.id,
                versionId = version.id,
                releaseTitle = releaseTitle,
                origin = origin,
                release = ReleaseParser(clock).parse(releaseTitle)?.encode(),
                tier = 0,
            ),
        )
        items.refresh(listOf(version.metadataId))
    }

    private suspend fun endImport(download: AcquisitionRow) {
        tracking.states
            .move(download.id, download.state, AcquisitionState.FINISHED) { it.copy(importedAt = now, finishedAt = now) }
            .shouldNotBeNull()
    }

    suspend fun fail(
        download: AcquisitionRow,
        reason: AcquisitionReason,
    ) {
        val blocking = ReleaseBlocking(expiresAt = null).takeIf { reason.isFaultOfRelease }
        tracking.states
            .move(download.id, download.state, AcquisitionState.FAILED, reason, blocking = blocking) { it.copy(finishedAt = now) }
            .shouldNotBeNull()
    }
}
