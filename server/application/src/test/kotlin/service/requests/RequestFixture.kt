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

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.automation.AutomationState
import anystream.acquisition.automation.ClockCheck
import anystream.acquisition.decision.DiskSpace
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.provider.EnabledReleaseProvider
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.search.SearchPlanner
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.DeletedRequests
import anystream.acquisition.wanted.DeletedTitles
import anystream.acquisition.wanted.RequestedDownloads
import anystream.acquisition.wanted.SeasonGroups
import anystream.acquisition.wanted.WantedDownloads
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.WantedStatuses
import anystream.db.AcquisitionDao
import anystream.db.AutomationStateDao
import anystream.db.DeletedTitleDao
import anystream.db.EndedRequests
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.SeasonGroupDao
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.createAcquisition
import anystream.db.createUserObject
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.library.files.LibraryFiles
import anystream.library.observability.NotificationBus
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.ColonStyle
import anystream.models.ContentAccess
import anystream.models.Directory
import anystream.models.EpisodeStyle
import anystream.models.LibraryId
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.ProviderProblem
import anystream.models.QualityProfileId
import anystream.models.RemoteId
import anystream.models.RequestIssue
import anystream.models.RequestMode
import anystream.models.RequestScope
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.CreateRequestBody
import anystream.models.api.DownloadLibrary
import anystream.models.api.Notification
import anystream.models.api.TitleAcquisition
import anystream.service.acquisition.MonitoringPreviews
import anystream.service.acquisition.TitleImporter
import anystream.settings.ServerSettings
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.jooq.DSLContext
import java.nio.file.FileSystem
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The services of requests with a real database. Sites, clients, disks and the metadata provider are faked, and what is granted is
 * only written down, so nothing starts by itself.
 */
class RequestFixture(
    val db: DSLContext,
    fs: FileSystem,
    start: Instant,
) : AutoCloseable {
    /** Changed by tests, everything uses it. */
    @Volatile
    var now: Instant = start
    private val clock = object : Clock {
        override fun now() = this@RequestFixture.now
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** What goes on after an answer of [requests]. */
    private val background = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))

    val library = TestLibrary(db)
    val dao = MediaRequestDao(db)
    val metadata = MetadataDao(db)
    val wanted = WantedTitleDao(db)
    val items = WantedItemDao(db)
    val acquisitions = AcquisitionDao(db)
    val settings = SettingsDao(db)
    val userAccess = UserAccessDao(db)
    private val users = UserDao(db)
    private val libraries = LibraryDao(db)
    private val imports = LibraryImportDao(db)
    private val releases = MediaLinkReleaseDao(db)
    private val profiles = QualityProfileDao(db)

    /** False when all disks are away. */
    var isConnected = true
    var freeBytes = 900_000_000_000
    var hasClient = true
    var hasSite = true
    var isSiteLimited = false

    /** What the metadata provider knows, by the remote id. */
    val known = ConcurrentHashMap<String, RequestLookup.RequestableTitle>()

    /** What the clients say about downloads. */
    val progress = ConcurrentHashMap<MetadataId, TitleAcquisition>()

    /** Runs before a title of the provider is stored. */
    var beforeImport: suspend () -> Unit = {}

    val events = CopyOnWriteArrayList<Notification>()
    val waiting = CopyOnWriteArrayList<MediaRequestRow>()

    private val files = mockk<LibraryFiles> { coEvery { isConnected(any()) } answers { this@RequestFixture.isConnected } }
    private val space = mockk<SpaceCheck> {
        coEvery { find(any()) } answers {
            if (this@RequestFixture.isConnected) DiskSpace("/media", "disk", freeBytes, reservedBytes = 0) else null
        }
    }
    private val clients = mockk<DownloadClients> {
        coEvery { findEnabled() } answers { if (hasClient) listOf(mockk()) else emptyList() }
    }
    private val providers = mockk<ReleaseProviders> {
        coEvery { findEnabled(any()) } answers {
            val site = mockk<EnabledReleaseProvider> {
                every { problem } returns ProviderProblem.LIMIT_REACHED.takeIf { isSiteLimited }
                every { pausedUntil } returns (now + 30.minutes).takeIf { isSiteLimited }
            }
            if (hasSite) listOf(site) else emptyList()
        }
    }
    val queue = mockk<AcquisitionQueue> {
        coEvery { findForTitles(any(), any(), any()) } answers { firstArg<Collection<MetadataId>>().associateWithNotNull(progress::get) }
        coEvery { findLibraries(any()) } coAnswers {
            val access = firstArg<ContentAccess>()
            val setUp = imports.findAll().map { it.libraryId }
            libraries
                .fetchLibraries()
                .filter { access.allowsLibrary(it.id) && (it.mediaKind == MediaKind.MOVIE || it.mediaKind == MediaKind.TV) }
                .map { DownloadLibrary(it.id, it.name, it.mediaKind, isSetUp = it.id in setUp) }
        }
    }
    private val states = AcquisitionStates(acquisitions, clock)
    private val bus = NotificationBus()
    private val deleted = DeletedTitles(DeletedTitleDao(db), libraries, files, fs)
    private val wantedItems = WantedItems(
        wantedDao = wanted,
        requestDao = dao,
        deletedTitles = deleted,
        seasonGroups = SeasonGroups(SeasonGroupDao(db), wanted),
        itemDao = items,
        dateDao = TitleReleaseDateDao(db),
        searchDao = TitleSearchDao(db),
        metadataDao = metadata,
        profileDao = profiles,
        releaseDao = releases,
        mediaLinkDao = MediaLinkDao(db),
        libraryDao = libraries,
        library = files,
        states = states,
        bus = bus,
        titleLocks = TitleLocks(),
        fs = fs,
        clock = clock,
    )
    val automation = AutomationState(AutomationStateDao(db), states, ClockCheck(clock), wantedItems, clock)

    /** Like the real ones for the database, without looking for anything. */
    val downloads = mockk<RequestedDownloads> {
        coEvery { prepare(any(), any(), any(), any()) } coAnswers {
            val titleId = MetadataId(idOf(arg(1))!!)
            val libraryId = LibraryId(idOf(arg(2))!!)
            val present = wanted
                .find(titleId)
                ?.versions
                .orEmpty()
                .find { it.libraryId == libraryId }
            val version = present ?: want(
                titleId,
                libraryId,
                index = 10 + wanted
                    .find(titleId)
                    ?.versions
                    .orEmpty()
                    .size,
            ) {
                it.copy(qualityProfileId = idOf(arg(3))?.let(::QualityProfileId) ?: it.qualityProfileId, isMonitored = false)
            }
            dao.prepare(firstArg<Set<Int>>(), version.id, now)
        }
        coEvery { suspend(any()) } coAnswers { dao.suspend(firstArg<Set<Int>>(), now) }
        coEvery { canChooseQuality(any()) } returns true
        coEvery { isLoading(any()) } coAnswers {
            val id = WantedVersionId(idOf(arg(0))!!)
            val ids = listOf(id) + wanted.findSecondVersions(listOf(id)).map { it.id }
            ids.any { acquisitions.findByVersion(it).any { (row, _) -> !row.state.isFinal } }
        }
        coEvery { grant(any()) } coAnswers {
            val id = firstArg<Int>()
            val request = dao.find(id)
            val versionId = request?.versionId
            request?.grantedAt?.takeIf { versionId != null }?.let { grantedAt ->
                val ids = items.findByVersions(listOf(versionId!!)).map { it.metadataId }
                dao.grant(id, grantedAt, deleted.find(ids), now)
            }
        }
        coEvery { end(any(), any(), any(), any()) } coAnswers {
            val requests = dao.findAll(firstArg<Set<Int>>())
            val results = requests.groupBy { it.metadataId }.flatMap { (titleId, some) ->
                suspend fun end(
                    ids: Collection<Int>,
                    title: MetadataId?,
                ) = dao.end(ids, secondArg(), title, idOf(arg(2))?.let(::UserId), now, arg(3))
                val result = end(some.map { it.id!! }, titleId)
                // Their title was stored meanwhile.
                listOf(result) + result.left.map { id -> end(listOf(id), dao.find(id)?.metadataId) }
            }
            EndedRequests(
                results.flatMap { it.ended },
                results.map { it.failures }.fold(emptyMap()) { all, some -> all + some },
                emptySet(),
            )
        }
        coEvery { reopen(any()) } coAnswers {
            dao
                .move(listOf(firstArg()), setOf(RequestState.STARTING), now) {
                    it.copy(state = RequestState.OPEN, issue = RequestIssue.DOWNLOAD_FAILED)
                }.singleOrNull()
        }
    }
    val lookup = mockk<RequestLookup> {
        coEvery { findTitle(any(), any()) } answers { known[firstArg()] }
        coEvery { findRequestableKinds(any()) } coAnswers {
            val access = firstArg<ContentAccess>()
            val kinds = libraries.fetchLibraries().filter { access.allowsLibrary(it.id) }.map { it.mediaKind }
            setOf(MediaKind.MOVIE, MediaKind.TV).filter { hasClient && hasSite && it in kinds }.toSet()
        }
    }

    /** The first time that a request waits because something was deleted while a release was looked for. */
    val asked = MutableSharedFlow<MediaRequestRow>()
    private val importer = mockk<TitleImporter> {
        coEvery { import(any(), any(), any<suspend (MetadataId) -> Any?>()) } coAnswers {
            beforeImport()
            val title = known.getValue(idOf(arg(0))!!)
            val id = addProviderTitle(title)
            thirdArg<suspend (MetadataId) -> Any?>().invoke(id)
        }
    }

    val locks = RequestLocks()
    val access = RequestAccess(userAccess, users)
    val notifier = RequestNotifier(bus, scope)
    val statuses = RequestStatuses(dao, metadata, wanted, items, acquisitions, queue, automation, clock)
    val starts = RequestStarts(
        dao,
        downloads,
        importer,
        metadata,
        wanted,
        libraries,
        imports,
        releases,
        access,
        notifier,
        clock,
    )
    private val issues =
        RequestIssues(
            automation,
            AutomationStateDao(db),
            clients,
            providers,
            space,
            settings,
            imports,
            libraries,
            releases,
            files,
            fs,
            clock,
        )
    val follower = createFollower(dao)

    fun createFollower(dao: MediaRequestDao) =
        RequestFollower(
            dao = dao,
            metadataDao = metadata,
            downloads = downloads,
            deletedRequests = mockk<DeletedRequests> { every { asked } returns this@RequestFixture.asked },
            statuses = statuses,
            issues = issues,
            starts = starts,
            locks = locks,
            access = access,
            notifier = notifier,
            states = states,
            wantedItems = wantedItems,
            wantedDownloads = mockk<WantedDownloads> { every { changes } returns MutableSharedFlow() },
            planner = mockk<SearchPlanner> { every { searched } returns MutableSharedFlow() },
            automation = automation,
            clock = clock,
        )

    val requests = MediaRequests(
        dao = dao,
        lookup = lookup,
        statuses = statuses,
        starts = starts,
        follower = follower,
        locks = locks,
        access = access,
        notifier = notifier,
        downloads = downloads,
        deletedTitles = deleted,
        libraryDao = libraries,
        metadataDao = metadata,
        settingsDao = settings,
        clock = clock,
        scope = background,
    )
    val reviews = RequestReviews(
        dao = dao,
        statuses = statuses,
        starts = starts,
        lookup = lookup,
        access = access,
        downloads = downloads,
        deletedTitles = deleted,
        previews = MonitoringPreviews(wanted, items, metadata, TitleSearchDao(db), profiles, wantedItems, space, clock),
        wantedStatuses = mockk<WantedStatuses> { coEvery { find(any(), any()) } returns emptyMap() },
        queue = queue,
        metadataDao = metadata,
        wantedDao = wanted,
        profileDao = profiles,
        userDao = users,
        libraryDao = libraries,
        clock = clock,
    )

    init {
        scope.launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { bus.events.collect { events += it } }
        scope.launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { notifier.waiting.collect { waiting += it } }
    }

    suspend fun awaitBackground() =
        background.coroutineContext.job.children
            .forEach { it.join() }

    override fun close() = scope.cancel()

    /** A round of the follower, with what it does afterwards. */
    suspend fun lookAtAll(titleIds: Set<MetadataId>? = null) = follower.lookAtAll(titleIds).forEach { follower.look(it) }

    /** May watch everything, see [limit]. */
    suspend fun addUser(name: String): UserId {
        val user = createUserObject().copy(id = UserId(name), username = name)
        return users.insertUser(user, setOf(Permission.ViewCollection)).id
    }

    suspend fun movies(): LibraryId = library.libraryId(MediaKind.MOVIE)

    suspend fun shows(): LibraryId = library.libraryId(MediaKind.TV)

    /** Its files get names, for the usual libraries without [libraryId]. */
    suspend fun setUp(libraryId: LibraryId? = null) {
        val chosen = libraryId?.let(::listOf) ?: listOf(movies(), shows())
        chosen.forEach {
            imports.save(
                LibraryImportRow(
                    libraryId = it,
                    titleFolderPattern = "{title} ({year})",
                    filePattern = "{title} ({year})",
                    colonStyle = ColonStyle.SMART,
                    episodeStyle = EpisodeStyle.PREFIXED_RANGE,
                ),
            )
        }
    }

    suspend fun useMode(mode: RequestMode) {
        settings.createSettings(listOf(ServerSettings.RequestMode))
        settings.save(mapOf(ServerSettings.RequestMode.key to mode.name.lowercase()))
    }

    /** The user can only use these libraries, up to this age. */
    suspend fun limit(
        user: UserId,
        libraryIds: Set<LibraryId>? = null,
        maxAge: Int? = null,
    ) = userAccess.save(user, ContentAccess(libraryIds, maxAge))

    suspend fun requester(user: UserId) = Requester(user, access.find(user) ?: RequestAccess.NOTHING)

    /** The provider knows it, the server doesn't have it. */
    fun offerMovie(
        number: Int,
        minAge: Int? = null,
        releasedAt: Instant? = now - 900.days,
    ): String {
        val id = "tmdb:movie:$number"
        known[id] = RequestLookup.RequestableTitle(
            remoteId = id,
            mediaKind = MediaKind.MOVIE,
            title = "Movie $number",
            year = 2020,
            posterUrl = null,
            minAge = minAge,
            metadataId = null,
            episodes = emptyList(),
            releasedAt = releasedAt,
        )
        return id
    }

    /** @param seasons how many episodes each season has. */
    fun offerShow(
        number: Int,
        seasons: Map<Int, Int>,
        airsAt: (season: Int, episode: Int) -> Instant? = { _, _ -> now - 900.days },
    ): String {
        val id = "tmdb:tv:$number"
        val episodes = seasons.flatMap { (season, count) -> (1..count).map { EpisodeDate(season, airsAt(season, it)) } }
        known[id] = RequestLookup.RequestableTitle(id, MediaKind.TV, "Show $number", 2020, null, null, null, episodes)
        return id
    }

    private suspend fun addProviderTitle(title: RequestLookup.RequestableTitle): MetadataId {
        metadata.findByRemoteId(title.remoteId)?.let { return it.id }
        val name = title.remoteId.replace(':', '-')
        if (title.mediaKind == MediaKind.MOVIE) return addMovie(name, title.remoteId, title.minAge)
        val seasons = title.episodes.groupBy { it.season }.mapValues { it.value.size }
        return addShow(name, title.remoteId, seasons)
    }

    /** On the server, released long ago and without a file. */
    suspend fun addMovie(
        id: String,
        remoteId: String = "tmdb:movie:$id",
        minAge: Int? = null,
        releasedAt: Instant? = now - 900.days,
    ): MetadataId {
        val movie = library.addMovie(id, hasFile = false, minAge = minAge)
        db
            .update(METADATA)
            .set(METADATA.REMOTE_ID, remoteId)
            .set(METADATA.FIRST_AVAILABLE_AT, releasedAt)
            .where(METADATA.ID.eq(movie))
            .execute()
        known.putIfAbsent(remoteId, RequestLookup.RequestableTitle(remoteId, MediaKind.MOVIE, id, 2020, null, minAge, movie, emptyList()))
        return movie
    }

    suspend fun addShow(
        id: String,
        remoteId: String = "tmdb:tv:$id",
        seasons: Map<Int, Int> = mapOf(0 to 1, 1 to 3, 2 to 2),
        minAge: Int? = null,
    ): MetadataId {
        val airedAt = now - 900.days
        val show = library.addShow(id, seasons, hasFile = { _, _ -> false }, airedAt = airedAt, minAge = minAge)
        db
            .update(METADATA)
            .set(METADATA.REMOTE_ID, remoteId)
            .where(METADATA.ID.eq(show))
            .execute()
        val episodes = seasons.flatMap { (season, count) -> List(count) { EpisodeDate(season, airedAt) } }
        known.putIfAbsent(remoteId, RequestLookup.RequestableTitle(remoteId, MediaKind.TV, id, 2020, null, minAge, show, episodes))
        return show
    }

    fun airsAt(
        episode: String,
        at: Instant?,
    ) {
        db
            .update(METADATA)
            .set(METADATA.FIRST_AVAILABLE_AT, at)
            .where(METADATA.ID.eq(MetadataId(episode)))
            .execute()
    }

    suspend fun want(
        id: MetadataId,
        libraryId: LibraryId,
        index: Int = 1,
        change: (WantedVersionRow) -> WantedVersionRow = { it.copy(isMonitored = false) },
    ): WantedVersionRow {
        val version = change(createWantedVersion(id, libraryId, index))
        wanted.addVersion(createWantedTitle(id), version)
        wantedItems.refresh(listOf(id))
        return version
    }

    suspend fun refresh(id: MetadataId) = wantedItems.refresh(listOf(id))

    /** Has a file since [at]. */
    suspend fun addFile(
        id: String,
        show: String? = null,
        directory: Directory? = null,
        at: Instant = now,
    ): MediaLinkId {
        val file = library.addFile(MetadataId(id), show?.let(::MetadataId), directory = directory)
        db
            .update(MEDIA_LINK)
            .set(MEDIA_LINK.CREATED_AT, at)
            .where(MEDIA_LINK.ID.eq(file))
            .execute()
        return file
    }

    /** A download for the version of the request. */
    suspend fun load(
        request: MediaRequestRow,
        ids: List<String>,
        state: AcquisitionState = AcquisitionState.DOWNLOADING,
        name: String = "download",
        change: (AcquisitionRow) -> AcquisitionRow = { it },
    ): AcquisitionRow {
        val version = checkNotNull(wanted.findVersion(checkNotNull(request.versionId)))
        val row = createAcquisition(name, version.metadataId, version.libraryId, state, infoHash = name)
            .copy(versionId = version.id, createdAt = now)
            .let(change)
        check(acquisitions.insert(row, ids.map(::MetadataId)))
        return row
    }

    fun update(row: AcquisitionRow) {
        val table = anystream.db.tables.references.ACQUISITION
        db
            .update(table)
            .set(table.STATE, row.state)
            .set(table.COMPLETED_AT, row.completedAt)
            .set(table.IMPORTED_AT, row.importedAt)
            .where(table.ID.eq(row.id))
            .execute()
    }

    suspend fun ask(
        user: UserId,
        remoteId: String,
        scope: RequestScope? = null,
        canApprove: Boolean = false,
    ): MediaRequests.CreatedRequest = requests.create(CreateRequestBody(remoteId, scope), requester(user), canApprove)

    /** What happens to a request right before the download of a chosen release is added. */
    suspend fun take(
        id: Int,
        approver: UserId,
    ) {
        dao.move(listOf(id), setOf(RequestState.OPEN), now) {
            it.copy(state = RequestState.STARTING, chosenAt = now, decidedBy = approver, decidedAt = now, issue = null)
        }
    }

    /** The stored request, after what the server does with it in the background. */
    suspend fun stored(id: Int): MediaRequestRow = checkNotNull(dao.find(id))
}

/** Ids are sometimes given as their text. */
private fun idOf(argument: Any?): String? =
    when (argument) {
        is MetadataId -> argument.value
        is LibraryId -> argument.value
        is QualityProfileId -> argument.value
        is UserId -> argument.value
        is WantedVersionId -> argument.value
        is RemoteId -> argument.canonical
        else -> argument as String?
    }

private fun <K, V : Any> Collection<K>.associateWithNotNull(find: (K) -> V?): Map<K, V> =
    mapNotNull { key -> find(key)?.let { key to it } }.toMap()
