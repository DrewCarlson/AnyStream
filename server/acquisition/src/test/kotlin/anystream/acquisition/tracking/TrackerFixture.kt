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
package anystream.acquisition.tracking

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.KnownSecrets
import anystream.acquisition.SecretStore
import anystream.acquisition.TestClock
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.download.DownloadClientFactory
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.download.DownloadFolders
import anystream.acquisition.download.FakeQBittorrent
import anystream.acquisition.download.FakeSabnzbd
import anystream.acquisition.download.FakeTorrent
import anystream.acquisition.download.FakeTorrentFile
import anystream.acquisition.download.LoginGuard
import anystream.acquisition.download.QBITTORRENT_PASSWORD
import anystream.acquisition.download.QBittorrentDownloadClient
import anystream.acquisition.download.QBittorrentVersion
import anystream.acquisition.download.SABNZBD_KEY
import anystream.acquisition.download.SabnzbdDownloadClient
import anystream.acquisition.importing.ClientDownloadContents
import anystream.acquisition.importing.CopyActivity
import anystream.acquisition.importing.CrashPoints
import anystream.acquisition.importing.DiskFileOperations
import anystream.acquisition.importing.DownloadContents
import anystream.acquisition.importing.DownloadFiles
import anystream.acquisition.importing.FakeLibraryFiles
import anystream.acquisition.importing.FakeOperations
import anystream.acquisition.importing.FileInPlace
import anystream.acquisition.importing.ImportEpisode
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.importing.Importer
import anystream.acquisition.importing.RemovalCheck
import anystream.acquisition.importing.TitleLoader
import anystream.acquisition.importing.UnknownEpisodes
import anystream.acquisition.importing.UnknownFiles
import anystream.acquisition.importing.encode
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.release.EpisodeNumbers
import anystream.acquisition.release.NumberedEpisode
import anystream.acquisition.release.NumberedOrder
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.search.ReleaseJudges
import anystream.acquisition.wanted.SeasonGroups
import anystream.db.ACQUISITION_TIME
import anystream.db.AcquisitionDao
import anystream.db.BlockedReleaseDao
import anystream.db.DownloadClientDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.SeasonGroupDao
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.createEpisodeItem
import anystream.db.createReleaseSearch
import anystream.db.createWantedItem
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.library.files.KnownFile
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.BlockedReleaseRow
import anystream.models.ColonStyle
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadClientType
import anystream.models.EpisodeStyle
import anystream.models.ImportStep
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseSearchId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionTarget
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlinx.coroutines.CoroutineScope
import org.jooq.DSLContext
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal const val HASH = "0123456789abcdef0123456789abcdef01234567"
internal const val OTHER_HASH = "89abcdef0123456789abcdef0123456789abcdef"
internal const val MOVIE = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
internal const val MB = 1_000_000L

/** Has a passkey, as private trackers do. */
internal fun magnet(
    hash: String = HASH,
    name: String? = MOVIE,
): DownloadSource =
    DownloadSource.ofMagnetLink("magnet:?xt=urn:btih:$hash${name?.let { "&dn=$it" }.orEmpty()}&tr=https://tracker.test/hidden-passkey")

internal val NZB = DownloadSource.ofNzbFile("""<?xml version="1.0"?><nzb xmlns="x"></nzb>""".encodeToByteArray())

internal fun targetOf(
    id: String,
    vararg episodeIds: String,
) = AcquisitionTarget(MetadataId(id), episodeIds.map(::MetadataId).toSet())

internal object ReversedSecrets : SecretStore {
    override fun encrypt(text: String): String = text.reversed()

    override fun decrypt(text: String): String = text.reversed()
}

internal class FakeImporter : Importer {
    /** With whether a file may be replaced. */
    val requests = mutableListOf<Pair<AcquisitionId, Boolean>>()
    val cancelled = mutableListOf<AcquisitionId>()
    val resumed = mutableListOf<AcquisitionId>()

    /** What happens until an import has stopped. */
    var onCancel: suspend (AcquisitionId) -> Unit = {}
    var onResume: (AcquisitionId) -> Unit = {}

    override suspend fun start() = Unit

    override fun request(
        id: AcquisitionId,
        replacedFiles: List<FileInPlace>,
    ) {
        requests += id to replacedFiles.isNotEmpty()
    }

    override fun resume(id: AcquisitionId) {
        resumed += id
        onResume(id)
    }

    override suspend fun cancel(id: AcquisitionId) {
        cancelled += id
        onCancel(id)
    }
}

/** The tracker and the queue with both clients, whose downloads go on when a test says so. */
internal class TrackerFixture(
    private val db: DSLContext,
) {
    val clock = TestClock()
    val library = TestLibrary(db)
    val dao = AcquisitionDao(db)
    val states = AcquisitionStates(dao, clock)
    val torrents = FakeQBittorrent(QBittorrentVersion.V5_2)
    val usenet = FakeSabnzbd()
    val importer = FakeImporter()
    val everybody = Requester(userId = null, access = ContentAccess.All)
    val titles = mutableMapOf<MetadataId, ImportTitle>()
    private val clientDao = DownloadClientDao(db)
    val metadataDao = MetadataDao(db)
    private val libraryDao = LibraryDao(db)
    val importDao = LibraryImportDao(db)
    val wantedDao = WantedTitleDao(db)
    val itemDao = WantedItemDao(db)

    /** The disk of the libraries. */
    val libraryDisk = FakeOperations(CrashPoints())
    val fs: FileSystem = Jimfs.newFileSystem(Configuration.unix()).also { it.getPath("/data/anystream").createDirectories() }
    private val links = MediaLinkDao(db)
    val files = FakeLibraryFiles(db, fs, clock, CrashPoints())
    val copies = CopyActivity()
    lateinit var queue: AcquisitionQueue
        private set
    lateinit var tracker: AcquisitionTracker
        private set
    lateinit var scope: CoroutineScope
        private set
    lateinit var clients: DownloadClients
        private set
    lateinit var contents: DownloadContents
        private set
    lateinit var targets: AcquisitionTargets
        private set
    lateinit var judges: ReleaseJudges
        private set

    init {
        torrents.createTorrent = { form ->
            val hash = Regex("btih:([0-9a-f]{40})").find(form.getValue("urls"))!!.groupValues[1]
            FakeTorrent(hash, "metaDL", form.getValue("category"), form.getValue("tags"), savePath = form.getValue("savepath"))
                .apply { isPrivate = false }
        }
        restart()
    }

    /** Everything that wasn't stored is gone. */
    fun restart() {
        val factory = DownloadClientFactory { type, config ->
            when (type) {
                DownloadClientType.QBITTORRENT -> {
                    QBittorrentDownloadClient(config, torrents.engine, LoginGuard(), lookupWait = 1.milliseconds)
                }

                DownloadClientType.SABNZBD -> {
                    SabnzbdDownloadClient(config, usenet.engine, LoginGuard(), lookupWait = 1.milliseconds)
                }
            }
        }
        scope = CoroutineScope(EmptyCoroutineContext)
        val folders = DownloadFolders(libraryDao, importDao, fs, scope)
        clients = DownloadClients(clientDao, ReversedSecrets, KnownSecrets { }, factory, folders, fs)
        val downloads = TrackedDownloads(clients, dao, clock)
        val content = ContentCheck(dao, TitleLoader { titles[it] }, clock)
        contents = ClientDownloadContents(clients, DiskFileOperations())
        val removals =
            RemovalCheck(dao, links, MediaLinkReleaseDao(db), libraryDao, files, DownloadFiles(dao, contents, DiskFileOperations()), fs)
        val space = SpaceCheck(
            acquisitionDao = dao,
            libraryDao = libraryDao,
            importDao = importDao,
            wantedDao = wantedDao,
            releaseDao = MediaLinkReleaseDao(db),
            settingsDao = SettingsDao(db),
            files = files,
            operations = libraryDisk,
            fs = fs,
        )
        val steps = DownloadSteps(dao, states, importer, content, ReversedSecrets, removals, contents, space, wantedDao, clock)
        tracker = AcquisitionTracker(dao, states, clients, downloads, steps, importer, scope)
        targets = AcquisitionTargets(
            metadataDao,
            libraryDao,
            wantedDao,
            itemDao,
            MediaLinkReleaseDao(db),
            QualityProfileDao(db),
            { titles[it] },
            clock,
        )
        judges = ReleaseJudges(
            targets = targets,
            titles = { titles[it] },
            searchDao = TitleSearchDao(db),
            metadataDao = metadataDao,
            wantedDao = wantedDao,
            itemDao = itemDao,
            dateDao = TitleReleaseDateDao(db),
            profileDao = QualityProfileDao(db),
            releaseDao = MediaLinkReleaseDao(db),
            acquisitionDao = dao,
            storedDao = ReleaseSearchDao(db),
            blockedDao = BlockedReleaseDao(db),
            clients = clients,
            space = space,
            seasonGroups = SeasonGroups(SeasonGroupDao(db), wantedDao),
            unknownFiles = UnknownFiles(libraryDao, importDao, links, fs),
            unknownEpisodes = UnknownEpisodes(libraryDao, importDao, links, fs, clock),
            fs = fs,
            clock = clock,
        )
        queue = AcquisitionQueue(
            dao = dao,
            importDao = importDao,
            states = states,
            clients = clients,
            downloads = downloads,
            targets = targets,
            infos = AcquisitionInfos(metadataDao, libraryDao, wantedDao, clientDao, downloads, copies, dao),
            tracker = tracker,
            importer = importer,
            contents = contents,
            secrets = ReversedSecrets,
            blockedDao = BlockedReleaseDao(db),
            itemDao = itemDao,
            clock = clock,
        )
    }

    /** As if the download was chosen from the results of a search. */
    suspend fun addSearch(id: AcquisitionId): ReleaseSearchId {
        val row = row(id)
        val version = wantedDao
            .find(row.metadataId.shouldNotBeNull())
            .shouldNotBeNull()
            .versions
            .single()
        val search = createReleaseSearch(ReleaseSearchId("search"), version)
        ReleaseSearchDao(db).save(search, emptyList())
        dao.update(id) { it.copy(searchId = search.id) }
        return search.id
    }

    /** With short limits, which are 10 minutes for the metadata and the start and 20 later. */
    suspend fun addClient(
        type: DownloadClientType,
        change: (DownloadClientRow) -> DownloadClientRow = { it },
    ): DownloadClientId {
        val isTorrent = type == DownloadClientType.QBITTORRENT
        val row = DownloadClientRow(
            id = DownloadClientId(if (isTorrent) "torrents" else "usenet"),
            type = type,
            protocol = type.protocol,
            name = "Client",
            isEnabled = true,
            url = "http://client.test",
            username = "admin".takeIf { isTorrent },
            secret = ReversedSecrets.encrypt(if (isTorrent) QBITTORRENT_PASSWORD else SABNZBD_KEY),
            category = "anystream",
            folder = null,
            pathMappings = """[{"client":"/downloads","server":"/data"}]""",
            ratioGoal = null,
            seedMinutesGoal = null,
            seeds = true,
            seedsPrivate = true,
            metadataLimitMinutes = 10.0,
            startLimitMinutes = 10.0,
            stalledLimitMinutes = 20.0,
            removesFinished = true,
            createdAt = ACQUISITION_TIME,
        )
        clientDao.save(change(row))
        return row.id
    }

    suspend fun deleteClient(id: DownloadClientId) = clientDao.delete(id)

    suspend fun addMovie(
        id: String = "movie",
        hasFile: Boolean = false,
        title: String = id,
        year: Int? = null,
        imdbId: String? = null,
    ) {
        library.libraryId(MediaKind.MOVIE)
        library.addMovie(id, hasFile)
        addTitle(id, title, year, imdbId)
    }

    /** A monitored version with everything that the server needs to download something by itself. */
    suspend fun addWantedMovie(
        id: String = "movie",
        title: String = "Quiet River",
        year: Int? = 2024,
    ): WantedVersionRow {
        addMovie(id, title = title, year = year)
        val libraryId = library.libraryId(MediaKind.MOVIE)
        fs.getPath("/movie").createDirectories()
        importDao.save(
            LibraryImportRow(
                libraryId = libraryId,
                titleFolderPattern = "{Movie Title}",
                filePattern = "{Movie Title}",
                colonStyle = ColonStyle.SMART,
                episodeStyle = EpisodeStyle.PREFIXED_RANGE,
            ),
        )
        val version = createWantedVersion(MetadataId(id), libraryId)
        wantedDao.add(createWantedTitle(version.metadataId), version)
        itemDao.save(listOf(createWantedItem(version)))
        return version
    }

    /** For a movie that is in the database already. */
    fun addTitle(
        id: String = "movie",
        title: String = "Quiet River",
        year: Int? = 2024,
        imdbId: String? = null,
    ) {
        titles[MetadataId(id)] =
            ImportTitle(MetadataId(id), MediaKind.MOVIE, title, year = year, imdbId = imdbId, runtime = 100.minutes)
    }

    /** One season with episodes like `show-s1e1`. */
    suspend fun addShow(
        id: String = "show",
        episodes: Int = 3,
        title: String = id,
        imdbId: String? = null,
        airedAt: Instant? = null,
    ) {
        library.libraryId(MediaKind.TV)
        library.addShow(id, mapOf(1 to episodes), hasFile = { _, _ -> false }, airedAt = airedAt)
        val numbered = (1..episodes).map { NumberedEpisode(MetadataId("$id-s1e$it"), season = 1, number = it) }
        titles[MetadataId(id)] = ImportTitle(
            id = MetadataId(id),
            kind = MediaKind.TV,
            title = title,
            imdbId = imdbId,
            runtime = 40.minutes,
            episodes = numbered.map { ImportEpisode(it.id, it.season, it.number) },
            numbers = EpisodeNumbers(listOf(NumberedOrder("default", numbered))),
        )
    }

    /** All episodes are monitored and aired long ago, and nothing of the show is there. */
    suspend fun addWantedShow(episodes: Int = 4): WantedVersionRow {
        addShow(title = "Dark Harbor", episodes = episodes, airedAt = clock.now() - 60.days)
        val libraryId = library.libraryId(MediaKind.TV)
        fs.getPath("/tv").createDirectories()
        importDao.save(
            LibraryImportRow(
                libraryId = libraryId,
                titleFolderPattern = "{Series Title}",
                filePattern = "{Series Title} - S{season:00}E{episode:00}",
                colonStyle = ColonStyle.SMART,
                episodeStyle = EpisodeStyle.PREFIXED_RANGE,
            ),
        )
        val version = createWantedVersion(MetadataId("show"), libraryId)
        wantedDao.add(createWantedTitle(version.metadataId), version)
        itemDao.save((1..episodes).map { createEpisodeItem(version, MetadataId("show-s1e$it")) })
        return version
    }

    /** Of a file that belongs to the [version]. */
    fun releaseOf(
        version: WantedVersionRow,
        name: String,
    ) = MediaLinkReleaseRow(
        mediaLinkId = MediaLinkId("none"),
        versionId = version.id,
        releaseTitle = name,
        origin = ReleaseOrigin.IMPORTED,
        release = ReleaseParser(clock).parse(name)?.encode(),
    )

    /** In the library, for these episodes. */
    suspend fun registerEpisodes(
        path: String,
        vararg episodes: String,
        release: MediaLinkReleaseRow? = null,
    ) {
        writeLibraryFile("an episode", fs.getPath(path))
        files.register(KnownFile(fs.getPath(path), library.libraryId(MediaKind.TV), episodes.map(::MetadataId), release))
    }

    suspend fun poll(after: Duration = 5.seconds) {
        clock.advance(after)
        tracker.poll()
    }

    /** More time in one step wouldn't count. */
    suspend fun pollFor(duration: Duration) {
        repeat((duration / 5.minutes).toInt() + 1) { poll(5.minutes) }
    }

    /** Can't be read anymore. */
    suspend fun forgetSource(id: AcquisitionId) {
        db.execute("DELETE FROM acquisition_source WHERE acquisition_id = ?", id.value)
    }

    suspend fun row(id: AcquisitionId): AcquisitionRow = dao.find(id).shouldNotBeNull()

    suspend fun add(
        target: AcquisitionTarget?,
        source: DownloadSource = magnet(),
        name: String? = null,
    ): AcquisitionId = queue.add(source, name, target, everybody).id

    /** As if a person had moved it in the client. */
    fun moveTo(folder: String) {
        torrent().savePath = folder
        torrent().folder = folder
    }

    fun torrent(hash: String = HASH): FakeTorrent = torrents.torrents.first { it.hash == hash }

    /** Until the data of the movie is loading. */
    suspend fun startMovie(isPrivate: Boolean = false): AcquisitionId {
        addMovie()
        val id = add(targetOf("movie"))
        poll()
        torrent().isPrivate = isPrivate
        torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
        poll()
        return id
    }

    /** What the importer does when all files are in the library. */
    suspend fun finishImport(
        id: AcquisitionId,
        state: AcquisitionState = AcquisitionState.SEEDING,
    ) {
        states.move(id, AcquisitionState.IMPORTING, state) { it.copy(importedAt = clock.now()) }.shouldNotBeNull()
    }

    private val libraryFile = fs.getPath("/movie/Quiet River.mkv")

    /** The movie is in the library, linked or copied, and nothing is left to do for the importer. */
    suspend fun importMovie(id: AcquisitionId) {
        addToLibrary(id)
        finishImport(id)
    }

    suspend fun addToLibrary(id: AcquisitionId) {
        val content = "all of the movie"
        val path = "$MOVIE/movie.mkv"
        fs.getPath("/data/anystream/$path").createParentDirectories().writeText(content)
        writeLibraryFile(content)
        val file = AcquisitionFileRow(
            acquisitionId = id,
            fileIndex = 0,
            kind = AcquisitionFileKind.VIDEO,
            sourcePath = path,
            sizeBytes = content.length.toLong(),
            metadataIds = listOf(MetadataId("movie")),
            isAssigned = false,
            step = ImportStep.PLANNED,
        )
        dao.saveFiles(id, listOf(file))
        val release = MediaLinkReleaseRow(MediaLinkId("none"), origin = ReleaseOrigin.IMPORTED)
        val link = files.register(KnownFile(libraryFile, library.libraryId(MediaKind.MOVIE), file.metadataIds, release))
        dao.changeFile(id, 0, ImportStep.PLANNED) { it.copy(step = ImportStep.DONE, mediaLinkId = link.id) }
    }

    fun writeLibraryFile(
        content: String,
        path: Path = libraryFile,
    ) {
        path.createParentDirectories().writeText(content)
        path.setLastModifiedTime(FileTime.fromMillis(1_000))
    }

    fun hasLibraryFile(): Boolean = libraryFile.exists()

    suspend fun findBlocked(
        id: AcquisitionId,
        title: String,
    ): BlockedReleaseRow? {
        val row = row(id)
        return BlockedReleaseDao(db).findBlocking(MetadataId(title), row.protocol, row.infoHash, row.releaseTitle, clock.now())
    }

    /** Where the server sees the files of the clients. */
    fun writeFile(path: String) {
        fs.getPath("/data/$path").createParentDirectories().writeText("small")
    }

    fun writeLink(path: String) {
        Files.createLink(fs.getPath("/data/$path").createParentDirectories(), libraryFile)
    }

    suspend fun registerFile(
        path: String,
        movieId: MetadataId = MetadataId("movie"),
    ) {
        val titles = listOf(movieId)
        files.register(KnownFile(fs.getPath(path), library.libraryId(MediaKind.MOVIE), titles))
    }

    /** The same for one that a client has, as if a folder of downloads was a part of the library. */
    suspend fun registerDownloaded(path: String) {
        writeLibraryFile("a movie")
        registerFile(libraryFile.toString())
        db.execute("UPDATE media_link SET file_path = ?", "/data/$path")
        deleteLibraryFile()
    }

    fun replaceLibraryFileWithLink(path: String) {
        deleteLibraryFile()
        Files.createSymbolicLink(libraryFile, fs.getPath(path))
    }

    fun renameLibraryFile(name: String) {
        Files.move(libraryFile, libraryFile.resolveSibling(name))
    }

    fun deleteLibraryFile() = libraryFile.deleteExisting()

    fun hasFile(path: String): Boolean = fs.getPath("/data/$path").exists()

    /** Names of requests that change a torrent. */
    fun changes(name: String): List<Map<String, String>> = torrents.changes.filter { it.first == "torrents/$name" }.map { it.second }
}
