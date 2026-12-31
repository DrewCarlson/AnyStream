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

import anystream.acquisition.importing.StoredTitleLoader
import anystream.acquisition.importing.encode
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.release.ReleaseParser
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.MonitoringChange
import anystream.db.ShowOrderDao
import anystream.db.TitleSearchDao
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.replaceTitleSearch
import anystream.db.tables.references.METADATA
import anystream.library.files.KnownFile
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.ChosenBy
import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.MonitoredEpisodeRow
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import anystream.models.ReleaseOrigin
import anystream.models.RemoteId
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionRow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.jooq.DSLContext
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val GB = 1_000_000_000L
private const val MAX_ACTIVE = 5
private const val MAX_OLD_OF_SHOW = 2

/** Of old starts in an hour, a pack or movie counts as four episodes. */
private const val MAX_OLD_POINTS = 8
private const val PACK_POINTS = 4
private const val MAX_SEARCHES_PER_HOUR = 60

/** The most of them in any part of the time that is as long as [time]. */
internal fun List<Instant>.findMost(time: Duration): Int = maxOfOrNull { start -> count { it >= start && it - start < time } } ?: 0

/**
 * Shows whose episodes air and whose releases appear while the time goes on. After every day it checks what must never happen,
 * whatever the test is about.
 */
internal class ShowSimulation(
    private val database: DSLContext,
) {
    val base = AutomationFixture(database)
    private val tracking = base.tracking
    private val metadataDao = MetadataDao(database)
    private val links = MediaLinkDao(database)
    private val releases = MediaLinkReleaseDao(database)
    private val parser = ReleaseParser(base.clock)
    private val titles = StoredTitleLoader(
        metadataDao = metadataDao,
        showOrderDao = ShowOrderDao(database),
        wantedTitleDao = tracking.wantedDao,
        importDao = LibraryImportDao(database),
        releaseOrderDao = base.orderDao,
        searchDao = TitleSearchDao(database),
    )
    val now: Instant get() = base.now

    /** The shows by the number of their id in the metadata. */
    private val shows = mutableListOf<MetadataId>()
    private val names = mutableMapOf<MetadataId, String>()
    private var orderRequests = 0

    /** The files that a person has added, with what is in them. */
    private val filesOfPerson = mutableMapOf<String, String>()

    /** When a person has deleted the file of each episode. */
    private val deletedAt = mutableMapOf<MetadataId, Instant>()
    private val sites = mutableListOf<TimelineSite>()

    /** The downloads that were checked when they were new. */
    private val checked = mutableSetOf<AcquisitionId>()

    /** Those that were looked at after something was deleted. */
    private val judged = mutableSetOf<AcquisitionId>()

    /** Whether a person searches, too. Otherwise the server has to have started everything by itself. */
    var hasRequests = false
    private var releaseCount = 1_000

    /** How long a download takes. */
    var loadTime: Duration = 30.minutes

    /** Why a download fails, null when it's imported. */
    var findProblem: (AcquisitionRow) -> AcquisitionReason? = { null }

    suspend fun setUp(mode: AutomationMode = AutomationMode.ON): ShowSimulation {
        base.setUp(mode)
        LibraryImportDao(database).save(
            LibraryImportRow(
                libraryId = tracking.library.libraryId(MediaKind.TV),
                titleFolderPattern = "{Series Title}",
                filePattern = "{Series Title} - S{season:00}E{episode:00}",
                colonStyle = ColonStyle.SMART,
                episodeStyle = EpisodeStyle.PREFIXED_RANGE,
            ),
        )
        tracking.fs.getPath("/tv").createDirectories()
        base.sites.onAnswer = ::loadNewOrders
        base.onStep = ::loadNewOrders
        base.onDownload = { download ->
            if (checked.add(download.id)) checkStart(download)
            checkLimits()
            if (now - download.createdAt >= loadTime) end(download)
        }
        return this
    }

    suspend fun addSite(
        id: String = "site",
        hasLatest: Boolean = true,
        needsThanks: Boolean = false,
        allowsThanks: Boolean = false,
    ): TimelineSite = base.addSite(id, hasLatest, needsThanks = needsThanks, allowsThanks = allowsThanks).also { sites += it }

    fun restart() {
        base.restart()
    }

    /** The judges only know the order of the sites from the title, which is loaded for every search in the server. */
    private suspend fun loadNewOrders() {
        if (base.orders.requests.size == orderRequests) return
        orderRequests = base.orders.requests.size
        shows.forEach { loadTitle(it) }
    }

    private suspend fun loadTitle(showId: MetadataId) {
        tracking.titles[showId] = titles.load(showId).shouldNotBeNull()
    }

    /** What a scan or a refresh of the metadata leads to. */
    suspend fun refresh(showId: MetadataId) {
        loadTitle(showId)
        base.items.refresh(listOf(showId))
    }

    /**
     * A show that somebody turns on now with all of its episodes.
     *
     * @param seasons when each episode airs, null when nobody knows. Episodes get ids like `show-s1e2`.
     * @param includesMissing whether those that have aired already are downloaded, too.
     * @param offSeasons that a person doesn't want.
     */
    suspend fun addShow(
        id: String,
        title: String,
        seasons: Map<Int, List<Instant?>>,
        year: Int = 2026,
        language: String = "en",
        includesMissing: Boolean = false,
        offSeasons: Set<Int> = emptySet(),
        change: (WantedTitleRow) -> WantedTitleRow = { it },
    ): WantedVersionRow {
        val showId = addTitle(id, title, seasons, year, language)
        val libraryId = tracking.library.libraryId(MediaKind.TV)
        val version = createWantedVersion(showId, libraryId).copy(createdAt = now, isMonitored = false, monitoredAt = null)
        val wanted = createWantedTitle(showId).copy(addedAt = now, rule = MonitoringRule.ALL, ruleSetAt = now)
        tracking.wantedDao.add(change(wanted), version)
        refresh(showId)
        tracking.wantedDao.turnOn(
            metadataId = showId,
            versionIds = listOf(version.id),
            now = now,
            takesOldUntil = if (includesMissing) now + 1.days else null,
            choices = MonitoringChange(
                seasons = offSeasons.map { MonitoredSeasonRow(showId, it, episodeOrder = "", isMonitored = false, chosenAt = now) },
                episodes = offSeasons.flatMap { season ->
                    seasons.getValue(season).indices.map { index ->
                        MonitoredEpisodeRow(MetadataId("$id-s${season}e${index + 1}"), showId, isMonitored = false, chosenAt = now)
                    }
                },
            ),
        ) { _, item ->
            val isMonitored = (offSeasons + 0).none { item.metadataId.value.startsWith("$id-s${it}e") }
            val isMissing = isMonitored && item.fileState == WantedFileState.NONE && item.availableAt?.let { it <= now } == true
            item.copy(
                isMonitored = isMonitored,
                suggestsBecause = SuggestReason.EXISTING.takeIf { isMissing && !includesMissing },
            )
        } shouldBe true
        refresh(showId)
        return tracking.wantedDao.findVersion(version.id).shouldNotBeNull()
    }

    /** A show that nobody has looked for yet, see [addShow]. */
    suspend fun addTitle(
        id: String,
        title: String,
        seasons: Map<Int, List<Instant?>>,
        year: Int = 2026,
        language: String = "en",
    ): MetadataId {
        val showId = MetadataId(id)
        shows += showId
        names[showId] = title
        metadataDao.insertMetadata(
            createMetadata(id, title, MediaType.TV_SHOW).copy(
                remoteId = remoteIdOf(showId).canonical,
                firstAvailableAt = Instant.parse("$year-01-10T00:00:00Z"),
                runtime = 40.minutes,
            ),
        )
        for ((season, dates) in seasons) dates.forEachIndexed { index, airsAt -> insertEpisode(showId, season, index + 1, airsAt) }
        database.replaceTitleSearch(TitleSearchInfoRow(showId, originalLanguage = language), emptyList())
        refresh(showId)
        return showId
    }

    private fun createMetadata(
        id: String,
        title: String?,
        type: MediaType,
    ) = Metadata(MetadataId(id), title = title, createdAt = now, updatedAt = now, mediaKind = MediaKind.TV, mediaType = type)

    fun remoteIdOf(showId: MetadataId): RemoteId = RemoteId("wire:tv:${shows.indexOf(showId) + 1}")

    private suspend fun insertEpisode(
        showId: MetadataId,
        season: Int,
        number: Int,
        airsAt: Instant?,
    ): MetadataId {
        val seasonId = MetadataId("$showId-s$season")
        if (metadataDao.find(seasonId) == null) {
            metadataDao.insertMetadata(
                createMetadata(seasonId.value, "Season $season", MediaType.TV_SEASON)
                    .copy(rootId = showId, parentId = showId, index = season),
            )
        }
        return metadataDao.insertMetadata(
            createMetadata("${seasonId}e$number", if (airsAt == null) null else titleOf(season, number), MediaType.TV_EPISODE).copy(
                rootId = showId,
                parentId = seasonId,
                parentIndex = season,
                index = number,
                firstAvailableAt = airsAt,
                remoteId = "${remoteIdOf(showId)}-$season-$number",
            ),
        )
    }

    /** The metadata has got more episodes, each with its season, number and date. */
    suspend fun addEpisodes(
        version: WantedVersionRow,
        vararg episodes: Triple<Int, Int, Instant?>,
    ) {
        episodes.forEach { (season, number, airsAt) -> insertEpisode(version.metadataId, season, number, airsAt) }
        refresh(version.metadataId)
    }

    /** The metadata says something else about these episodes, and can have [added] others at the same time. */
    suspend fun setDates(
        version: WantedVersionRow,
        dates: Map<MetadataId, Instant?>,
        added: List<Triple<Int, Int, Instant?>> = emptyList(),
    ) {
        added.forEach { (season, number, airsAt) -> insertEpisode(version.metadataId, season, number, airsAt) }
        for ((id, airsAt) in dates) {
            database
                .update(METADATA)
                .set(METADATA.FIRST_AVAILABLE_AT, airsAt)
                .where(METADATA.ID.eq(id))
                .execute()
        }
        refresh(version.metadataId)
    }

    fun nameOf(version: WantedVersionRow): String = names.getValue(version.metadataId).replace(' ', '.')

    /** Of one episode, or of a season when [content] is like `S01`. */
    fun TimelineSite.publishShow(
        version: WantedVersionRow,
        content: String,
        at: Instant = now,
        episodes: Int = 1,
        quality: String = "1080p",
        group: String = "GROUP",
    ): String {
        val title = "${nameOf(version)}.$content.$quality.WEB-DL.x264-$group"
        publishShow(title, at, episodes)
        return title
    }

    fun TimelineSite.publishShow(
        title: String,
        at: Instant = now,
        episodes: Int = 1,
        category: ReleaseCategory = ReleaseCategory.SHOWS,
    ) = publish(title, releaseCount++, at, category) { sizeBytes = episodes * GB }

    suspend fun items(version: WantedVersionRow): Map<String, WantedItemRow> =
        base.itemDao.findByVersions(listOf(version.id)).associateBy { it.metadataId.value.removePrefix("${version.metadataId}-") }

    /** What the server has started, the oldest first. */
    suspend fun findDownloads(version: WantedVersionRow): List<AcquisitionRow> = base.findDownloads().filter { it.versionId == version.id }

    /** The episodes of each download, like `s1e2`. */
    suspend fun findEpisodes(download: AcquisitionRow): Set<String> =
        tracking.dao
            .findItems(download.id)
            .map { it.metadataId.value.substringAfterLast('-') }
            .toSet()

    /** The episodes of all downloads that didn't fail, each as often as it was downloaded. */
    suspend fun findDownloaded(version: WantedVersionRow): List<String> =
        findDownloads(version).filter { it.state != AcquisitionState.FAILED }.flatMap { findEpisodes(it) }.sorted()

    suspend fun end(download: AcquisitionRow) {
        val problem = findProblem(download)
        if (problem != null) return base.fail(download, problem)
        if (download.metadataId !in shows) return base.importMovie(download)
        tracking.states
            .move(download.id, download.state, AcquisitionState.FINISHED) { it.copy(importedAt = now, finishedAt = now) }
            .shouldNotBeNull()
        for (item in tracking.dao.findItems(download.id)) saveFile(item.metadataId, download)
        refresh(download.metadataId.shouldNotBeNull())
    }

    private suspend fun saveFile(
        episodeId: MetadataId,
        download: AcquisitionRow,
    ) {
        val release = MediaLinkReleaseRow(
            mediaLinkId = MediaLinkId("none"),
            versionId = download.versionId,
            acquisitionId = download.id,
            releaseTitle = download.releaseTitle,
            origin = ReleaseOrigin.IMPORTED,
            release = parser.parse(download.releaseTitle)?.encode(),
            tier = download.tier,
            points = download.points,
            importedAt = now,
        )
        val libraryId = tracking.library.libraryId(MediaKind.TV)
        val path = tracking.fs.getPath(pathOf(episodeId))
        filesOfPerson[path.toString()].shouldBeNullFor(download)
        tracking.writeLibraryFile(download.releaseTitle, path)
        val present = releases.findVideos(libraryId, listOf(episodeId)).singleOrNull()
        if (present == null) {
            tracking.files.register(KnownFile(path, libraryId, listOf(episodeId), release))
        } else {
            releases.save(release.copy(mediaLinkId = present.link.id))
        }
    }

    private fun String?.shouldBeNullFor(download: AcquisitionRow) =
        withClue("${download.releaseTitle} would replace a file of a person") { this shouldBe null }

    private suspend fun pathOf(episodeId: MetadataId): String {
        val episode = metadataDao.find(episodeId).shouldNotBeNull()
        val title = names.getValue(episode.rootId.shouldNotBeNull())
        val (season, number) = episodeId.value
            .substringAfterLast("-s")
            .split('e')
            .map { it.padStart(2, '0') }
        return "/tv/$title/Season $season/${title.replace(' ', '.')}.S${season}E$number.1080p.WEB-DL.x264-GROUP.mkv"
    }

    /** Somebody has put a file into the library that no version has. */
    suspend fun addFileOfPerson(episodeId: MetadataId) {
        val path = pathOf(episodeId)
        tracking.writeLibraryFile("a video of a person", tracking.fs.getPath(path))
        filesOfPerson[path] = "a video of a person"
        val libraryId = tracking.library.libraryId(MediaKind.TV)
        tracking.files.register(KnownFile(tracking.fs.getPath(path), libraryId, listOf(episodeId)))
        refresh(metadataDao.find(episodeId)?.rootId.shouldNotBeNull())
    }

    /** The same for one that they have added themselves. */
    suspend fun deleteFileOfPerson(episodeId: MetadataId) {
        filesOfPerson -= pathOf(episodeId)
        deleteFile(episodeId)
    }

    /** A person doesn't want the episode anymore. */
    suspend fun deleteFile(episodeId: MetadataId) {
        val libraryId = tracking.library.libraryId(MediaKind.TV)
        for (file in releases.findVideos(libraryId, listOf(episodeId))) {
            links.deleteById(file.link.id)
            tracking.fs.getPath(file.link.filePath.shouldNotBeNull()).deleteIfExists()
        }
        deletedAt[episodeId] = now
        refresh(metadataDao.find(episodeId)?.rootId.shouldNotBeNull())
    }

    /** The database is older than the file, which is still on the disk. */
    suspend fun forgetFile(episodeId: MetadataId) {
        val libraryId = tracking.library.libraryId(MediaKind.TV)
        releases.findVideos(libraryId, listOf(episodeId)).forEach { links.deleteById(it.link.id) }
        database.execute(
            "DELETE FROM acquisition WHERE id IN (SELECT acquisition_id FROM acquisition_item WHERE metadata_id = ?)",
            episodeId.value,
        )
        database.execute("UPDATE wanted_item SET file_state = 'NONE', last_search_at = NULL WHERE metadata_id = ?", episodeId.value)
        refresh(metadataDao.find(episodeId)?.rootId.shouldNotBeNull())
    }

    /** Goes on for so many days, and checks each of them. */
    suspend fun live(days: Int) =
        repeat(days) {
            base.advance(1.days)
            base.requests.follow()
            checkDay()
        }

    private suspend fun checkDay() {
        for ((path, content) in filesOfPerson) withClue(path) { tracking.fs.getPath(path).readText() shouldBe content }
        val downloads = if (deletedAt.isEmpty()) emptyList() else base.findDownloads()
        for (download in downloads) {
            if (!judged.add(download.id)) continue
            val broughtBack = tracking.dao.findItems(download.id).filter { item ->
                val since = deletedAt[item.metadataId]?.takeIf { it <= download.createdAt } ?: return@filter false
                val row = base.itemDao.find(download.versionId.shouldNotBeNull(), item.metadataId).shouldNotBeNull()
                // Somebody has said yes to it since.
                !base.requests.hasPersonAllowed(row, since)
            }
            withClue("${download.releaseTitle} has episodes that were deleted") { broughtBack.shouldBeEmpty() }
        }
        checkLimits()
        checkOldStarts()
        for (site in sites) {
            val today = site.findRequests(SiteRequestKind.SEARCH).filter { now - it <= 1.days }
            withClue("Searches of ${site.name}") { today.findMost(1.hours) shouldBeLessThanOrEqualTo MAX_SEARCHES_PER_HOUR }
        }
    }

    /** When nobody has asked for it, everything it brings has to be wanted. */
    private suspend fun checkStart(download: AcquisitionRow) {
        if (hasRequests && download.chosenBy == ChosenBy.SEARCH_NOW) return
        download.chosenBy shouldBe ChosenBy.SERVER
        val versionId = download.versionId.shouldNotBeNull()
        for (item in tracking.dao.findItems(download.id)) {
            withClue("${download.releaseTitle} for ${item.metadataId}") {
                val row = base.itemDao.find(versionId, item.metadataId).shouldNotBeNull()
                val version = tracking.wantedDao.findVersion(versionId).shouldNotBeNull()
                val isMonitored = version.isMonitored == true && row.isMonitored == true
                if (row.requestGrantedAt != null) {
                    base.requests.findFor(row).shouldNotBeEmpty()
                } else {
                    isMonitored shouldBe true
                }
                row.suggestsBecause.shouldBeNull()
                row.fileState shouldNotBe WantedFileState.GONE
                // The day begins earlier in the east.
                row.availableAt.shouldNotBeNull() shouldBeLessThanOrEqualTo download.createdAt + 14.hours
            }
        }
    }

    /** Counted here from the downloads and dates, and not by what the server itself counts. */
    private suspend fun checkLimits() {
        val loading = base.findDownloads().filter { !it.state.isFinal && it.state != AcquisitionState.SEEDING && !it.isSuperseded }
        loading.size shouldBeLessThanOrEqualTo MAX_ACTIVE
        val old = loading.filter { it.metadataId in shows && !isRequested(it) && isOld(it) }.groupingBy { it.metadataId }.eachCount()
        withClue("Old episodes that load at once: $old") { (old.values.maxOrNull() ?: 0) shouldBeLessThanOrEqualTo MAX_OLD_OF_SHOW }
        val items = loading.flatMap { download -> tracking.dao.findItems(download.id).map { download.versionId to it.metadataId } }
        withClue("Episodes that are in several downloads") { items.shouldHaveNoRepetition() }
    }

    /** Whether somebody waits for it. */
    private suspend fun isRequested(download: AcquisitionRow): Boolean =
        download.startedBy == AcquisitionStart.REQUEST ||
            download.previousId?.let { tracking.dao.find(it) }?.let { isRequested(it) } == true

    /** Whether everything that it brings was out for long when it was started. */
    private suspend fun isOld(download: AcquisitionRow): Boolean {
        val versionId = download.versionId.shouldNotBeNull()
        val dates = tracking.dao.findItems(download.id).map { base.itemDao.find(versionId, it.metadataId)?.availableAt }
        return dates.all { it != null && it < download.createdAt - 30.days }
    }

    private suspend fun checkOldStarts() {
        val points = base
            .findDownloads()
            .filter { now - it.createdAt <= 25.hours && it.startedBy != AcquisitionStart.NEXT_RELEASE && !isRequested(it) && isOld(it) }
            .flatMap { download ->
                val count = if (download.metadataId in shows) tracking.dao.findItems(download.id).size else PACK_POINTS
                List(count.coerceAtMost(PACK_POINTS)) { download.createdAt }
            }
        withClue("Old starts in an hour") { points.findMost(1.hours) shouldBeLessThanOrEqualTo MAX_OLD_POINTS }
    }

    /** The episodes that were found and wait for a person, like `s1e2`. */
    suspend fun findSuggested(version: WantedVersionRow): Set<String> =
        base.storedDao
            .findAll()
            .filter { it.versionId == version.id && it.purpose == StoredSearchPurpose.SUGGESTED }
            .flatMap { search -> search.itemIds.map { it.value.substringAfterLast('-') } }
            .toSet()

    private fun <T> List<T>.shouldHaveNoRepetition() =
        groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
            .shouldBeEmpty()
}

internal fun titleOf(
    season: Int,
    number: Int,
) = "Chapter $season x $number"
