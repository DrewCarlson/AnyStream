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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.AcquisitionStates
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.findUsualRuntimes
import anystream.acquisition.decision.ownFilesSince
import anystream.acquisition.decision.toLanguage
import anystream.acquisition.importing.TitleLocks
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReplaceableFile
import anystream.db.RequestGrants
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.db.key
import anystream.di.ServerScope
import anystream.library.files.LibraryFiles
import anystream.library.observability.NotificationBus
import anystream.metadata.core.findAwaitedInterval
import anystream.models.AvailabilityBasis
import anystream.models.LibraryId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.ReleaseDateType
import anystream.models.SuggestReason
import anystream.models.TitleReleaseDateRow
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.Notification
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTime

private const val TITLES_AT_ONCE = 500

/** Changes of a person don't wait for all shows then. */
private const val SHOWS_AT_ONCE = 20
private const val BUFFERED_CHANGES = 64

/** Scans and downloads change many things shortly after another. */
private val PAUSE = 2.seconds
private val LONGEST_PAUSE = 30.seconds

/** A large library that changes all the time is only checked for a part of it. */
private const val PAUSE_FACTOR = 5

/** The metadata of a new show can still get more episodes for that long. */
private val TAKES_OLD_FOR = 24.hours

/** What is the same for all versions of a movie. */
private class MovieFacts(
    val title: WantedTitle,
    val metadata: Metadata,
    val dates: List<TitleReleaseDateRow>,
    val info: TitleSearchInfoRow?,
    val items: Map<WantedVersionId, WantedItemRow>,
    val files: Map<LibraryId, List<ReplaceableFile>>,
    val grants: RequestGrants,
)

private class CheckedVersion(
    val movie: MovieFacts,
    val version: WantedVersionRow,
    val profile: QualityProfile?,
    val file: CheckedFile,
)

/** Keeps the date, the file and the next search of each wanted movie and episode up to date. Nothing else writes them. */
@SingleIn(ServerScope::class)
@Inject
class WantedItems(
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val dateDao: TitleReleaseDateDao,
    private val searchDao: TitleSearchDao,
    private val metadataDao: MetadataDao,
    private val profileDao: QualityProfileDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val requestDao: MediaRequestDao,
    private val deletedTitles: DeletedTitles,
    private val seasonGroups: SeasonGroups,
    private val library: LibraryFiles,
    private val states: AcquisitionStates,
    private val bus: NotificationBus,
    private val titleLocks: TitleLocks,
    private val fs: FileSystem,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val versionFiles = VersionFiles(clock)
    private val shows = ShowItems(
        wantedDao,
        itemDao,
        dateDao,
        searchDao,
        profileDao,
        releaseDao,
        libraryDao,
        requestDao,
        deletedTitles,
        seasonGroups,
        library,
        fs,
        clock,
    )
    private val lock = Mutex()

    private val _changes = MutableSharedFlow<Set<MetadataId>>(
        extraBufferCapacity = BUFFERED_CHANGES,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** The movies and shows whose items or settings have changed, or that aren't wanted anymore. Slow collectors miss the oldest. */
    val changes: SharedFlow<Set<MetadataId>> = _changes.asSharedFlow()

    /** Checks everything, and follows changes of downloads, files and metadata from then on. */
    fun start(scope: CoroutineScope) {
        val changed = ChangedTitles()
        // Nothing gets lost between the check and the first change.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            states.changes.collect { change -> change.acquisition.metadataId?.let(changed::add) }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { event ->
                when (event) {
                    is Notification.MediaChanged -> changed.add(event.libraryId)
                    is Notification.MediaProcessingEnded -> changed.add(event.metadataId)
                    Notification.ResyncRequired -> changed.addAll()
                    else -> Unit
                }
            }
        }
        scope.launch {
            changed.addAll()
            while (true) {
                val next = changed.await()
                var time = Duration.ZERO
                try {
                    time = measureTime {
                        if (next.isAll) repair() else updateAll(next.titleIds + findTitles(next.libraryIds))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Everything is checked again regularly.
                    logger.warn("Couldn't update the wanted titles", e)
                }
                delay((time * PAUSE_FACTOR).coerceIn(PAUSE, LONGEST_PAUSE))
            }
        }
    }

    private suspend fun findTitles(libraryIds: Set<LibraryId>): List<MetadataId> {
        if (libraryIds.isEmpty()) return emptyList()
        return wantedDao
            .findAllWanted()
            .filter { title -> title.versions.any { it.libraryId in libraryIds } }
            .map { it.title.metadataId }
    }

    /**
     * @param ids of movies, shows, seasons or episodes whose settings, files or downloads were changed. Their movies and shows are all
     * in [changes] then, so that everybody learns of new settings. Those that aren't wanted are ignored.
     */
    suspend fun refresh(ids: Collection<MetadataId>) {
        val titleIds = updateAll(ids)
        if (titleIds.isNotEmpty()) _changes.tryEmit(titleIds)
    }

    /** Finds the files for which nobody looks for a better one anymore, as nothing else happens then. */
    internal suspend fun refreshImproved() {
        val titleIds = itemDao.takeImproved(clock.now())
        if (titleIds.isNotEmpty()) refresh(titleIds)
    }

    /** The same for shows whose choices are stored already. Ends when their items are up to date. */
    suspend fun refreshAll(shows: Collection<MetadataId>) = refresh(shows)

    /** @return the movies and shows of the [ids]. */
    private suspend fun updateAll(ids: Collection<MetadataId>): Set<MetadataId> {
        val titleIds = wantedDao.findTitleIds(ids)
        val showIds = titleIds.chunked(TITLES_AT_ONCE).flatMap { some ->
            lock.withLock {
                val (movies, others) = wantedDao.findAll(some).splitByType()
                updateMovies(movies)
                others.map { it.title.metadataId }
            }
        }
        showIds.chunked(SHOWS_AT_ONCE).forEach { some ->
            lock.withLock {
                val changed = shows.update(wantedDao.findAll(some), clock.now())
                if (changed.isNotEmpty()) _changes.tryEmit(changed)
            }
            yield()
        }
        return titleIds
    }

    /** Movies and shows. */
    private suspend fun List<WantedTitle>.splitByType(): Pair<List<WantedTitle>, List<WantedTitle>> {
        val types = metadataDao.findAllByIds(map { it.title.metadataId }).associate { it.id to it.mediaType }
        return filter { types[it.title.metadataId] == MediaType.MOVIE } to filter { types[it.title.metadataId] == MediaType.TV_SHOW }
    }

    /** Finds what was missed, for all titles. */
    suspend fun repair() {
        updateAll(wantedDao.findAllWanted().map { it.title.metadataId })
        // The movies that somebody waits for are known now, they come first.
        val count = dateDao.spreadFirstLoading(clock.now())
        if (count > 0) logger.info("The release dates of {} movies are loaded within a day", count)
    }

    private suspend fun updateMovies(titles: List<WantedTitle>) {
        val now = clock.now()
        val changed = mutableSetOf<MetadataId>()
        for (checked in check(titles)) {
            val movie = checked.movie
            checked.file.found.unbound
                ?.let { itemDao.bindFile(versionFiles.toRelease(it, checked.version, checked.profile)) }
            if (checked.version.id !in movie.items) itemDao.add(listOf(checked.createItem()))
            var isChanged = false
            itemDao.update(checked.version.id, movie.metadata.id) { present ->
                checked.change(present, now).also { isChanged = it != present }
            }
            if (isChanged || checked.version.id !in movie.items) changed += movie.metadata.id
        }
        refreshAwaited(titles, now)
        if (changed.isNotEmpty()) _changes.tryEmit(changed)
    }

    /** A movie that nobody has waited for until now can have dates that are months old. */
    private suspend fun refreshAwaited(
        titles: List<WantedTitle>,
        now: Instant,
    ) {
        val versions = titles.flatMap { it.versions }.associateBy { it.id }
        val awaited = itemDao
            .findAll(versions.values.map { it.metadataId }.distinct())
            .filter { item -> item.fileState == WantedFileState.NONE && versions[item.versionId]?.let { isWanted(it, item) } == true }
            .map { it.metadataId }
            .distinct()
        val loaded = searchDao.findInfos(awaited).filter { it.datesLoadedAt != null }.map { it.metadataId }
        val dates = dateDao.findAll(loaded)
        loaded
            .groupBy { findAwaitedInterval(dates[it].orEmpty(), now) }
            .forEach { (interval, ids) -> if (interval != null) dateDao.refreshBy(ids, now + interval) }
    }

    /** What is known about the versions of these movies and shows, without storing anything. They don't have to be stored either. */
    suspend fun preview(titles: Collection<WantedTitle>): Map<WantedKey, WantedItemRow> {
        val now = clock.now()
        return titles
            .chunked(TITLES_AT_ONCE)
            .flatMap { some ->
                val (movies, others) = some.splitByType()
                check(movies).map { checked -> checked.change(checked.movie.items[checked.version.id] ?: checked.createItem(), now) } +
                    others.chunked(SHOWS_AT_ONCE).flatMap { shows.preview(it, now) }
            }.associateBy { it.key }
    }

    /** What a person turns on with the [change], without storing anything. */
    suspend fun previewChange(change: ShowChange): ShowOutlook = shows.plan(change, clock.now()).outlook

    /**
     * Changes what is monitored of shows. All that decides about searches changes at once, so that nothing old looks like a new episode
     * in between. The versions have to be stored already, new ones without being monitored. Shows that aren't wanted are left out.
     */
    suspend fun changeShows(changes: Collection<ShowChange>) {
        changes.forEach { change -> lock.withLock { changeShow(change) } }
        refresh(changes.map { it.title.title.metadataId })
    }

    private suspend fun changeShow(change: ShowChange) {
        val id = change.title.title.metadataId
        val present = wantedDao.find(id) ?: return
        val now = clock.now()
        // Only items that exist can be changed together with the show.
        shows.update(listOf(present), now)
        val plan = shows.plan(change, now)
        wantedDao.turnOn(
            metadataId = id,
            versionIds = change.versionIds,
            now = now,
            takesOldUntil = if (change.includesMissing) now + TAKES_OLD_FOR else null,
            choices = change.choices,
            changeTitle = { title ->
                title.copy(
                    rule = change.title.title.rule,
                    ruleSetAt = change.title.title.ruleSetAt,
                    numbering = change.title.title.numbering,
                )
            },
        ) { _, item -> plan.change(item, now) }
        wantedDao.forgetRequests(plan.turnedOff)
        if (change.includesMissing) wantedDao.decideAgain(plan.missing, now)
    }

    /**
     * A person wants these movies or episodes again, so deleted files count as missing, those that a person had chosen can be replaced, and
     * releases that were downloaded before may come again.
     */
    suspend fun allowAgain(items: Collection<WantedKey>) {
        val now = clock.now()
        for (key in items) {
            itemDao.update(key.versionId, key.metadataId) { item ->
                item.copy(
                    fileState = if (item.fileState == WantedFileState.GONE) WantedFileState.NONE else item.fileState,
                    keepsFile = false,
                    releasesResetAt = now,
                )
            }
        }
        refresh(items.map { it.metadataId })
    }

    /**
     * The [file] is the one of the version from then on, and isn't replaced by itself.
     *
     * @param itemId the movie or episode that it's chosen for.
     * @return see [WantedItemDao.chooseFile]. Throws an [AcquisitionException] when the [file] was replaced meanwhile.
     */
    suspend fun chooseFile(
        version: WantedVersionRow,
        itemId: MetadataId,
        file: ReplaceableFile,
    ): List<MetadataId> {
        val profile = profileDao.find(version.qualityProfileId)?.let { profileDao.read(it) }
        val others = titleLocks.withChoices(version.metadataId) {
            // A better one can have taken its path, which has the same record then.
            val present = mediaLinkDao.findById(file.link.id)
            val isSame = present != null && present.sizeBytes == file.link.sizeBytes && present.modifiedAt == file.link.modifiedAt
            if (!isSame) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
            itemDao.chooseFile(itemId, versionFiles.toRelease(file, version, profile))
        }
        if (others.isNotEmpty()) return others
        // The person knows which episode is in it.
        file.titleIds.forEach { id ->
            itemDao.update(version.id, id) { it.copy(suggestsBecause = it.suggestsBecause.takeUnless { SuggestReason.RENUMBERED == it }) }
        }
        refresh(listOf(version.metadataId))
        return others
    }

    private suspend fun check(titles: Collection<WantedTitle>): List<CheckedVersion> {
        val movies = loadMovies(titles)
        val runtimes = wantedDao.findUsualRuntimes(titles)
        val profiles = profileDao.findAll().associate { it.id to profileDao.read(it) }
        val disks = CheckedDisks(libraryDao, library, fs)
        return movies.flatMap { movie ->
            movie.title.versions.map { version ->
                val profile = profiles[version.qualityProfileId]
                val item = movie.items[version.id]
                val file = versionFiles.find(
                    files = movie.files.getValue(version.libraryId),
                    version = version,
                    versions = movie.title.versions,
                    keepsFile = item?.keepsFile == true,
                    profile = profile,
                    language = toLanguage(movie.info?.originalLanguage),
                    ownFilesSince = movie.title.title.ownFilesSince,
                    runtimes = runtimes,
                )
                val checked = disks.check(file, item?.fileState, version.libraryId) { findMissingFiles(version, isNew = item == null) }
                CheckedVersion(movie, version, profile, checked)
            }
        }
    }

    private suspend fun loadMovies(titles: Collection<WantedTitle>): List<MovieFacts> {
        val metadata = metadataDao
            .findAllByIds(titles.map { it.title.metadataId })
            .filter { it.mediaType == MediaType.MOVIE }
            .associateBy { it.id }
        val movies = titles.filter { it.title.metadataId in metadata }
        val ids = movies.map { it.title.metadataId }
        val dates = dateDao.findAll(ids)
        val infos = searchDao.findInfos(ids).associateBy { it.metadataId }
        val items = itemDao.findAll(ids).groupBy { it.metadataId }
        val files = movies
            .flatMap { title -> title.versions.map { it.libraryId to it.metadataId } }
            .distinct()
            .groupBy({ it.first }, { it.second })
            .mapValues { (libraryId, inLibrary) -> releaseDao.findVideos(libraryId, inLibrary) }
        val requests = requestDao.findGrants(movies.flatMap { it.versions }.map { it.id }).values.flatten()
        val deleted = deletedTitles.findOf(requests, ids)
        return movies.map { title ->
            val id = title.title.metadataId
            MovieFacts(
                title = title,
                metadata = metadata.getValue(id),
                dates = dates[id].orEmpty(),
                info = infos[id],
                items = items[id].orEmpty().associateBy { it.versionId },
                files = title.versions.map { it.libraryId }.distinct().associateWith { libraryId ->
                    files.getValue(libraryId).filter { id in it.titleIds }
                },
                grants = RequestGrants(requests.filter { it.metadataId == id }, deleted = deleted),
            )
        }
    }

    /** A movie that is there already is also held back by its files in other libraries, and by other kinds of files. */
    private suspend fun findMissingFiles(
        version: WantedVersionRow,
        isNew: Boolean,
    ): List<String> {
        val missing = if (isNew) {
            releaseDao.findMissingVideos(version.libraryId, listOf(version.metadataId))
        } else {
            mediaLinkDao.findMissingByMetadataId(version.metadataId)
        }
        return missing.mapNotNull { it.filePath }
    }

    private fun CheckedVersion.createItem() =
        WantedItemRow(
            versionId = version.id,
            metadataId = movie.metadata.id,
            availabilityBasis = AvailabilityBasis.NO_DATE,
            // Whoever adds a movie wants it, also when it was deleted before.
            fileState = file.findFirstState(staysDeleted = false),
            keepsFile = false,
            isMonitored = true,
        )

    private fun CheckedVersion.change(
        item: WantedItemRow,
        now: Instant,
    ): WantedItemRow =
        item.refreshed(version, findAvailability(now), file, now) { changed ->
            changed.copy(requestGrantedAt = movie.grants.find(changed, season = null))
        }

    private fun CheckedVersion.findAvailability(now: Instant): Availability {
        val firstDate = movie.metadata.firstAvailableAt
            ?.toLocalDateTime(TimeZone.UTC)
            ?.date
        // Nobody knows what kind of date it is as long as the others weren't loaded.
        val dates = if (movie.info?.datesLoadedAt != null) {
            movie.dates
        } else {
            listOfNotNull(firstDate?.let { TitleReleaseDateRow(movie.metadata.id, ReleaseDateType.OTHER, "", it) })
        }
        return Availability.find(movie.title.title.availability, dates, firstDate?.year, movie.title.title.addedAt, now)
    }
}

private class ChangedTitles {
    class Changes(
        val isAll: Boolean,
        val titleIds: Set<MetadataId>,
        val libraryIds: Set<LibraryId>,
    )

    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val titleIds = mutableSetOf<MetadataId>()
    private val libraryIds = mutableSetOf<LibraryId>()
    private var isAll = false

    fun add(id: MetadataId) = change { titleIds += id }

    fun add(id: LibraryId) = change { libraryIds += id }

    fun addAll() = change { isAll = true }

    private fun change(action: () -> Unit) {
        synchronized(this, action)
        signal.trySend(Unit)
    }

    suspend fun await(): Changes {
        signal.receive()
        return synchronized(this) {
            Changes(isAll, titleIds.toSet(), libraryIds.toSet()).also {
                titleIds.clear()
                libraryIds.clear()
                isAll = false
            }
        }
    }
}
