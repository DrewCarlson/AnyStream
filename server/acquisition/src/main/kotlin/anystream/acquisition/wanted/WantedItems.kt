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

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.isKnown
import anystream.acquisition.decision.isTargetReached
import anystream.acquisition.decision.toLanguage
import anystream.acquisition.decision.toPresentFile
import anystream.acquisition.importing.encode
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.search.SearchPlan
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReplaceableFile
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.library.files.LibraryFiles
import anystream.library.observability.NotificationBus
import anystream.metadata.core.findAwaitedInterval
import anystream.models.AvailabilityBasis
import anystream.models.LibraryId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.ReleaseDateType
import anystream.models.ReleaseOrigin
import anystream.models.TitleReleaseDateRow
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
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
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val TITLES_AT_ONCE = 500
private const val BUFFERED_CHANGES = 64

/** Scans and downloads change many things shortly after another. */
private val PAUSE = 2.seconds

/** No plan is longer, so a later time comes from a wrong clock. */
private val LONGEST_PLAN = 31.days

/** Files of a better quality are looked for first. */
private val FILE_ORDER = compareBy<PresentVersionFile> { it.present.tier ?: Int.MAX_VALUE }.thenByDescending { it.present.points ?: 0 }

private class PresentVersionFile(
    val file: ReplaceableFile,
    val present: PresentFile,
)

/**
 * What the library has of a version.
 *
 * @property state null without a file.
 * @property importedAt null for a file that the server didn't import.
 * @property unbound the only file, which belongs to the version although that isn't stored yet.
 */
private class VersionFile(
    val state: WantedFileState?,
    val importedAt: Instant? = null,
    val unbound: ReplaceableFile? = null,
)

/** What is the same for all versions of a movie. */
private class MovieFacts(
    val title: WantedTitle,
    val metadata: Metadata,
    val dates: List<TitleReleaseDateRow>,
    val info: TitleSearchInfoRow?,
    val items: Map<WantedVersionId, WantedItemRow>,
    val files: Map<LibraryId, List<ReplaceableFile>>,
)

private class CheckedVersion(
    val movie: MovieFacts,
    val version: WantedVersionRow,
    val profile: QualityProfile?,
    val file: VersionFile,
    /** False when its files can't be seen at the moment, so that nobody knows whether one was deleted. */
    val isConnected: Boolean,
)

/** Keeps the date, the file and the next search of each wanted movie up to date. Nothing else writes them. */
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
    private val library: LibraryFiles,
    private val states: AcquisitionStates,
    private val bus: NotificationBus,
    private val fs: FileSystem,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val parser = ReleaseParser(clock)
    private val lock = Mutex()

    private val _changes = MutableSharedFlow<Set<MetadataId>>(
        extraBufferCapacity = BUFFERED_CHANGES,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** The titles whose items or settings have changed, or that aren't wanted anymore. Slow collectors miss the oldest. */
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
                try {
                    if (next.isAll) repair() else updateAll(next.titleIds + findTitles(next.libraryIds))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Everything is checked again regularly.
                    logger.warn("Couldn't update the wanted movies", e)
                }
                delay(PAUSE)
            }
        }
    }

    private suspend fun findTitles(libraryIds: Set<LibraryId>): List<MetadataId> {
        if (libraryIds.isEmpty()) return emptyList()
        return wantedDao
            .findMovies()
            .filter { title -> title.versions.any { it.libraryId in libraryIds } }
            .map { it.title.metadataId }
    }

    /**
     * @param ids of movies whose settings, files or downloads were changed. They're all in [changes] then, so that everybody
     * learns of new settings. Those that aren't wanted are ignored.
     */
    suspend fun refresh(ids: Collection<MetadataId>) {
        updateAll(ids)
        if (ids.isNotEmpty()) _changes.tryEmit(ids.toSet())
    }

    private suspend fun updateAll(ids: Collection<MetadataId>) =
        ids.distinct().chunked(TITLES_AT_ONCE).forEach { some -> lock.withLock { update(wantedDao.findAll(some)) } }

    /** Finds what was missed, for all titles. */
    suspend fun repair() {
        updateAll(wantedDao.findMovies().map { it.title.metadataId })
        // The movies that somebody waits for are known now, they come first.
        val count = dateDao.spreadFirstLoading(clock.now())
        if (count > 0) logger.info("The release dates of {} movies are loaded within a day", count)
    }

    private suspend fun update(titles: List<WantedTitle>) {
        val now = clock.now()
        val changed = mutableSetOf<MetadataId>()
        for (checked in check(titles)) {
            val movie = checked.movie
            checked.file.unbound?.let { itemDao.bindFile(it.toRelease(checked)) }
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
        val monitored = titles.flatMap { it.versions }.filter { it.isMonitored == true }.associateBy { it.id }
        val awaited = itemDao
            .findAll(monitored.values.map { it.metadataId }.distinct())
            .filter { it.versionId in monitored && it.fileState == WantedFileState.NONE }
            .map { it.metadataId }
            .distinct()
        val loaded = searchDao.findInfos(awaited).filter { it.datesLoadedAt != null }.map { it.metadataId }
        val dates = dateDao.findAll(loaded)
        loaded
            .groupBy { findAwaitedInterval(dates[it].orEmpty(), now) }
            .forEach { (interval, ids) -> if (interval != null) dateDao.refreshBy(ids, now + interval) }
    }

    /**
     * What is known about the versions of these movies, without storing anything. They don't have to be stored either.
     *
     * @return without those of shows.
     */
    suspend fun preview(titles: Collection<WantedTitle>): Map<WantedVersionId, WantedItemRow> {
        val now = clock.now()
        return titles
            .chunked(TITLES_AT_ONCE)
            .flatMap { check(it) }
            .associate { it.version.id to it.change(it.movie.items[it.version.id] ?: it.createItem(), now) }
    }

    /**
     * A person wants these movies again, so deleted files count as missing, those that a person had chosen can be replaced, and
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

    /** The [file] is the one of the version from then on, and isn't replaced by itself. */
    suspend fun chooseFile(
        version: WantedVersionRow,
        file: ReplaceableFile,
    ) {
        val profile = profileDao.find(version.qualityProfileId)?.toProfile()
        itemDao.chooseFile(version.metadataId, file.toRelease(version, profile))
        refresh(listOf(version.metadataId))
    }

    private suspend fun check(titles: Collection<WantedTitle>): List<CheckedVersion> {
        val movies = loadMovies(titles)
        val profiles = profileDao.findAll().associate { it.id to it.toProfile() }
        val connected = HashMap<LibraryId, Boolean>()
        return movies.flatMap { movie ->
            movie.title.versions.map { version ->
                val profile = profiles[version.qualityProfileId]
                val file = movie.findFile(version, profile)
                val item = movie.items[version.id]
                val isConnected = when {
                    // Only without a file it makes a difference.
                    file.state != null || item?.fileState == WantedFileState.NONE -> true

                    item == null -> !hasUnseenFile(version)

                    else -> connected.getOrPut(version.libraryId) { isConnected(version.libraryId) } && isMissingFileDeleted(version)
                }
                CheckedVersion(movie, version, profile, file, isConnected)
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
            )
        }
    }

    private fun MovieFacts.findFile(
        version: WantedVersionRow,
        profile: QualityProfile?,
    ): VersionFile {
        // A library of its own tells a version apart as well.
        val others = title.versions
            .filter { it.libraryId == version.libraryId && it.id != version.id }
            .map { it.id }
            .toSet()
        val possible = files.getValue(version.libraryId).filter { it.release?.versionId !in others }
        val bound = possible.filter { it.release?.versionId == version.id }
        if (bound.isEmpty()) {
            val only = possible.singleOrNull()?.takeIf { others.isEmpty() }
            return when {
                possible.isEmpty() -> VersionFile(null)
                only == null -> VersionFile(WantedFileState.UNCLEAR)
                else -> describe(listOf(only), version, profile).let { VersionFile(it.state, it.importedAt, unbound = only) }
            }
        }
        // Nobody knows which one is the better one, so neither is replaced until a person has chosen.
        val hasUnbound = possible.size > bound.size && items[version.id]?.keepsFile != true
        return if (hasUnbound) VersionFile(WantedFileState.UNCLEAR) else describe(bound, version, profile)
    }

    private fun MovieFacts.describe(
        files: List<ReplaceableFile>,
        version: WantedVersionRow,
        profile: QualityProfile?,
    ): VersionFile {
        if (profile == null) return VersionFile(WantedFileState.UNKNOWN_SOURCE)
        val language = toLanguage(info?.originalLanguage)
        val best = files
            .map { PresentVersionFile(it, it.toPresentFile(version.id, profile, language, it.readName())) }
            .minWith(FILE_ORDER)
        val state = when {
            best.present.release
                ?.quality
                ?.isKnown != true -> WantedFileState.UNKNOWN_SOURCE

            profile.targetTier == null || profile.isTargetReached(best.present.tier, best.present.points) -> WantedFileState.COMPLETE

            else -> WantedFileState.BELOW_TARGET
        }
        val release = best.file.release
        return VersionFile(state, release?.importedAt?.takeIf { release.origin == ReleaseOrigin.IMPORTED })
    }

    /** What the name of a file says that nothing else is known about. */
    private fun ReplaceableFile.readName() = fileName.takeIf { release == null }?.let(parser::parseFile)

    private val ReplaceableFile.fileName: String?
        get() = link.filePath?.replace('\\', '/')?.substringAfterLast('/')

    private fun ReplaceableFile.toRelease(checked: CheckedVersion) = toRelease(checked.version, checked.profile)

    /** Only used when nothing is stored about the file yet. */
    private fun ReplaceableFile.toRelease(
        version: WantedVersionRow,
        profile: QualityProfile?,
    ): MediaLinkReleaseRow {
        val present = release
        if (present != null) return present.copy(versionId = version.id)
        val name = readName()
        return MediaLinkReleaseRow(
            mediaLinkId = link.id,
            versionId = version.id,
            origin = ReleaseOrigin.FILE_NAME,
            release = name?.encode(),
            tier = name?.let { profile?.tierOf(it.quality) },
        )
    }

    /** An empty mount point isn't a deleted file. */
    private suspend fun isConnected(libraryId: LibraryId): Boolean {
        val roots = libraryDao.fetchLibraryRootDirectories(libraryId)
        return roots.isNotEmpty() && roots.all { library.isConnected(fs.getPath(it.filePath)) }
    }

    /** A folder of the library can be a disk of its own. */
    private suspend fun isMissingFileDeleted(version: WantedVersionRow): Boolean =
        mediaLinkDao
            .findMissingByMetadataId(version.metadataId)
            .mapNotNull { it.filePath }
            .all { library.isConnected(fs.getPath(it)) }

    /** The same for a version that is new, whose movie would be downloaded again otherwise. */
    private suspend fun hasUnseenFile(version: WantedVersionRow): Boolean =
        releaseDao
            .findMissingVideos(version.libraryId, listOf(version.metadataId))
            .mapNotNull { it.filePath }
            .any { !library.isConnected(fs.getPath(it)) }

    private fun CheckedVersion.createItem() =
        WantedItemRow(
            versionId = version.id,
            metadataId = movie.metadata.id,
            availabilityBasis = AvailabilityBasis.NO_DATE,
            fileState = if (isConnected) WantedFileState.NONE else WantedFileState.UNCLEAR,
            keepsFile = false,
        )

    private fun CheckedVersion.change(
        item: WantedItemRow,
        now: Instant,
    ): WantedItemRow {
        val availability = findAvailability(now)
        val changed = item.copy(
            availableAt = availability.at,
            availabilityBasis = availability.basis,
            fileState = file.state ?: when {
                item.fileState == WantedFileState.NONE -> WantedFileState.NONE
                isConnected -> WantedFileState.GONE
                else -> item.fileState
            },
        )
        val isGone = changed.fileState == WantedFileState.GONE
        return changed.copy(
            nextSearchAt = findNextSearch(item, changed, availability, now),
            // Whoever deleted the file since then doesn't want it back.
            searchRequestedAt = changed.searchRequestedAt.takeUnless { isGone },
            searchRequestedBy = changed.searchRequestedBy.takeUnless { isGone },
        )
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

    private fun CheckedVersion.findNextSearch(
        item: WantedItemRow,
        changed: WantedItemRow,
        availability: Availability,
        now: Instant,
    ): Instant? {
        val isMissing = changed.fileState == WantedFileState.NONE
        val hasOwnFile = changed.fileState == WantedFileState.BELOW_TARGET && file.importedAt != null
        val isSearched = version.isMonitored == true &&
            version.managedBy == null &&
            !changed.keepsFile &&
            changed.availableAt != null &&
            (isMissing || hasOwnFile)
        if (!isSearched) return null
        // The clock can have been wrong.
        val last = changed.lastSearchAt?.coerceAtMost(now)
        // Others choose an earlier time after a promising release, or a later one when no site could be asked.
        val chosen = item.nextSearchAt?.takeIf { next ->
            next <= now + LONGEST_PLAN && (last == null || next > last) && changed.copy(nextSearchAt = next) == item
        }
        if (chosen != null) return chosen
        val monitoredAt = version.monitoredAt ?: version.createdAt
        return SearchPlan.findNext(availability, monitoredAt.coerceAtMost(now), changed.fileState, file.importedAt, last)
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
