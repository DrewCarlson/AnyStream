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
package anystream.acquisition.importing

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.TestClock
import anystream.acquisition.automation.ClockCheck
import anystream.acquisition.download.ClientFile
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.wanted.SeasonGroups
import anystream.db.AcquisitionDao
import anystream.db.BlockedReleaseDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.RecycledFileDao
import anystream.db.ReleaseOrderDao
import anystream.db.SeasonGroupDao
import anystream.db.ShowOrderDao
import anystream.db.TestLibrary
import anystream.db.TitleSearchDao
import anystream.db.UserDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.createAcquisition
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.library.files.KnownFile
import anystream.library.files.LibraryFiles
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.ColonStyle
import anystream.models.ContentAccess
import anystream.models.Directory
import anystream.models.DownloadProtocol
import anystream.models.EpisodeStyle
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.PresentFileVersion
import anystream.models.RecycledFileRow
import anystream.models.ReleaseOrigin
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.util.RECYCLE_BIN
import io.kotest.matchers.nulls.shouldNotBeNull
import org.jooq.DSLContext
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.writeBytes
import kotlin.streams.asSequence
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

internal const val MOVIE_PATH = "/movies/Quiet River (2024)/Quiet River (2024).mkv"
internal const val EPISODE_PATH = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E01 - Title 1.mkv"

/**
 * A server with one movie, one show of three episodes and the simple patterns.
 *
 * @param folder all paths are below it, and functions here take and return them without it.
 * @param createFiles creates another library than the fake one, each time the server is started.
 */
internal class ImportFixture(
    private val db: DSLContext,
    val fs: FileSystem,
    private val folder: String = "",
    val crashes: CrashPoints = CrashPoints(),
    private val createFiles: (ImportFixture) -> LibraryFiles = { it.library },
) {
    val clock = TestClock()
    val clockCheck = ClockCheck(clock)
    val dao = AcquisitionDao(db)
    val links = MediaLinkDao(db)
    val releases = MediaLinkReleaseDao(db)
    val recycled = RecycledFileDao(db)
    val metadata = MetadataDao(db)
    val libraries = LibraryDao(db)
    val imports = LibraryImportDao(db)
    val wanted = WantedTitleDao(db)
    val wantedItems = WantedItemDao(db)
    val orders = ShowOrderDao(db)
    val states = AcquisitionStates(dao, clock)
    val library = FakeLibraryFiles(db, fs, clock, crashes)
    val operations = FakeOperations(crashes)
    val contents = FakeContents(fs, folder)
    val playing = mutableSetOf<MediaLinkId>()
    val copies = CopyActivity()
    val releaseOrders = ReleaseOrderDao(db)
    val titles = StoredTitleLoader(metadata, orders, wanted, imports, releaseOrders, TitleSearchDao(db))
    val planner = ImportPlanner(clock)
    private val downloadFiles = DownloadFiles(dao, contents, operations)
    val targets =
        ImportTargets(
            acquisitionDao = dao,
            libraryDao = libraries,
            wantedTitleDao = wanted,
            wantedItemDao = wantedItems,
            mediaLinkDao = links,
            releaseDao = releases,
            searchDao = TitleSearchDao(db),
            seasonGroups = SeasonGroups(SeasonGroupDao(db), wanted),
            downloadFiles = downloadFiles,
            operations = operations,
            fs = fs,
            clock = clock,
        )
    val users = TestLibrary(db)
    lateinit var files: LibraryFiles
        private set
    lateinit var movies: Directory
    lateinit var shows: Directory
    lateinit var downloads: DownloadImport
        private set
    lateinit var removals: RemovalCheck
        private set
    lateinit var history: AcquisitionHistory
        private set

    private val agreedFiles = mutableListOf<PresentFileVersion>()

    init {
        restart()
    }

    /** Everything that wasn't stored is gone. */
    fun restart() {
        crashes.reset()
        files = createFiles(this)
        removals = RemovalCheck(dao, links, releases, libraries, files, downloadFiles, fs)
        val locks = TitleLocks()
        val importer = FileImporter(
            dao = dao,
            mediaLinkDao = links,
            releaseDao = releases,
            recycledFileDao = recycled,
            library = files,
            downloadFiles = downloadFiles,
            targets = targets,
            locks = locks,
            operations = operations,
            playing = { playing },
            copies = copies,
            fs = fs,
            clock = clock,
        )
        downloads = DownloadImport(
            dao = dao,
            states = states,
            importDao = imports,
            wantedTitleDao = wanted,
            profileDao = QualityProfileDao(db),
            titles = titles,
            contents = contents,
            planner = planner,
            targets = targets,
            files = importer,
            library = files,
            removals = removals,
            locks = locks,
            fs = fs,
            clock = clock,
        )
        history = AcquisitionHistory(
            dao = dao,
            recycledFileDao = recycled,
            blockedReleaseDao = BlockedReleaseDao(db),
            releaseDao = releases,
            mediaLinkDao = links,
            metadataDao = metadata,
            wantedTitleDao = wanted,
            wantedItemDao = wantedItems,
            userDao = UserDao(db),
            library = files,
            downloads = downloads,
            operations = operations,
            playing = { playing },
            locks = locks,
            fs = fs,
            clockCheck = clockCheck,
            clock = clock,
        )
    }

    suspend fun prepare(
        movieSettings: (LibraryImportRow) -> LibraryImportRow = { it },
        showSettings: (LibraryImportRow) -> LibraryImportRow = { it },
    ): ImportFixture {
        movies = addLibrary(MediaKind.MOVIE, "/movies")
        shows = addLibrary(MediaKind.TV, "/tv")
        imports.save(movieSettings(createSettings(movies, "{Movie Title} ({Release Year})", "{Movie Title} ({Release Year})")))
        val episode = "{Series Title} - S{season:00}E{episode:00} - {Episode Title}"
        imports.save(showSettings(createSettings(shows, "{Series Title}", episode)))
        metadata.insertMetadata(createMovie("movie", "Quiet River", year = 2024))
        addShow()
        return this
    }

    fun createMovie(
        id: String,
        title: String,
        year: Int,
    ) = createTitle(id, MediaType.MOVIE, title).copy(firstAvailableAt = Instant.parse("$year-05-01T00:00:00Z"))

    private suspend fun addLibrary(
        kind: MediaKind,
        path: String,
    ): Directory {
        at(path).createDirectories()
        return libraries.insertDirectory(null, libraries.insertLibrary(kind).id, at(path).toString())
    }

    private fun createSettings(
        directory: Directory,
        folder: String,
        file: String,
    ) = LibraryImportRow(
        libraryId = checkNotNull(directory.libraryId),
        titleFolderPattern = folder,
        filePattern = file,
        colonStyle = ColonStyle.SMART,
        episodeStyle = EpisodeStyle.PREFIXED_RANGE,
    )

    private suspend fun addShow() {
        val show = createTitle("show", MediaType.TV_SHOW, "Dark Harbor").copy(firstAvailableAt = Instant.parse("2020-01-01T00:00:00Z"))
        val season = createTitle("show-s1", MediaType.TV_SEASON, "Season 1").copy(rootId = show.id, parentId = show.id, index = 1)
        val episodes = (1..3).map { number ->
            createTitle("e$number", MediaType.TV_EPISODE, "Title $number").copy(
                rootId = show.id,
                parentId = season.id,
                parentIndex = 1,
                index = number,
                remoteId = "tmdb:tv:7-1-$number",
                firstAvailableAt = Instant.parse("2020-01-03T00:00:00Z"),
            )
        }
        metadata.insertMetadata(listOf(show, season) + episodes)
    }

    private fun createTitle(
        id: String,
        type: MediaType,
        title: String,
    ) = Metadata(
        id = MetadataId(id),
        title = title,
        runtime = 1.minutes.takeIf { type != MediaType.TV_SEASON },
        createdAt = clock.now(),
        updatedAt = clock.now(),
        mediaKind = if (type == MediaType.MOVIE) MediaKind.MOVIE else MediaKind.TV,
        mediaType = type,
    )

    private suspend fun directoryOf(titleId: String): Directory =
        if (metadata.find(MetadataId(titleId))?.mediaKind == MediaKind.MOVIE) movies else shows

    /** A complete download. Its [files] are written into its folder. */
    suspend fun addDownload(
        release: String,
        titleId: String,
        items: List<MetadataId>,
        files: Map<String, ByteArray>,
        id: String = "download",
        change: (AcquisitionRow) -> AcquisitionRow = { it },
    ): AcquisitionId {
        val directory = directoryOf(titleId)
        val row = createAcquisition(id, MetadataId(titleId), directory.libraryId, AcquisitionState.IMPORTING).copy(
            releaseTitle = release,
            release = ReleaseParser(clock).parse(release)?.encode(),
            completedAt = clock.now(),
            createdAt = clock.now(),
            presentFiles = agreedFiles.toList(),
        )
        states.add(change(row), items)
        contents.files[id] = files.entries.mapIndexed { index, (path, bytes) ->
            contents
                .folderOf(row)
                .resolve(path)
                .createParentDirectories()
                .writeBytes(bytes)
            ClientFile(index, path, bytes.size.toLong())
        }
        return row.id
    }

    suspend fun addMovieDownload(
        video: ByteArray = createVideo(mark = "new"),
        id: String = "download",
        change: (AcquisitionRow) -> AcquisitionRow = { it },
    ): AcquisitionId {
        val name = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
        return addDownload(name, "movie", ids("movie"), mapOf("$name/$name.mkv" to video), id, change)
    }

    /** Files like `S01E01` for these numbers. */
    suspend fun addEpisodeDownload(
        vararg numbers: String,
        items: List<MetadataId>,
        id: String = "download",
        change: (AcquisitionRow) -> AcquisitionRow = { it },
    ): AcquisitionId {
        val files = numbers.associate { "Dark.Harbor.$it.1080p.WEB-DL.x264-GROUP.mkv" to createVideo(megabytes = 3.5, mark = "new $it") }
        val number = if (numbers.size == 1) numbers.single() else "S01"
        return addDownload("Dark.Harbor.$number.1080p.WEB-DL.x264-GROUP", "show", items, files, id, change)
    }

    /** In the library since before. */
    suspend fun addPresent(
        path: String,
        titleIds: List<MetadataId>,
        bytes: ByteArray = createVideo(megabytes = 1.0, height = 720, mark = "old"),
        release: MediaLinkReleaseRow? = null,
    ): MediaLink {
        val file = at(path).createParentDirectories().also { it.writeBytes(bytes) }
        val directory = if (path.startsWith("/movies")) movies else shows
        return files.register(KnownFile(file, checkNotNull(directory.libraryId), titleIds, release))
    }

    /** One that the person agrees to replace with each download that is added after it. */
    suspend fun addReplaceable(
        path: String,
        titleIds: List<MetadataId>,
        bytes: ByteArray = createVideo(megabytes = 1.0, height = 720, mark = "old"),
        release: MediaLinkReleaseRow? = null,
    ): MediaLink = addPresent(path, titleIds, bytes, release).also { agreedFiles += it.asPresent() }

    suspend fun addVersion(
        titleId: String,
        index: Int = 1,
        change: (WantedVersionRow) -> WantedVersionRow = { it },
    ): WantedVersionRow {
        val directory = directoryOf(titleId)
        val version = change(createWantedVersion(MetadataId(titleId), checkNotNull(directory.libraryId), index))
        val present = wanted.find(version.metadataId)
        if (present == null) {
            wanted.add(createWantedTitle(version.metadataId), version)
        } else {
            wanted.saveVersions(version.metadataId, present.versions + version)
        }
        return version
    }

    fun releaseOf(
        versionId: WantedVersionId?,
        name: String,
        tier: Int? = null,
    ) = MediaLinkReleaseRow(
        mediaLinkId = MediaLinkId("none"),
        versionId = versionId,
        releaseTitle = name,
        origin = ReleaseOrigin.IMPORTED,
        release = ReleaseParser(clock).parse(name)?.encode(),
        tier = tier,
    )

    /** Until nothing is left to do, or something has to come back first. */
    suspend fun run(
        id: AcquisitionId,
        replacesFile: Boolean = false,
    ): ImportProgress {
        val replacedFiles = if (replacesFile) targets.findInPlace(row(id)) else emptyList()
        repeat(20) {
            val progress = downloads.run(id, replacedFiles)
            if (progress == ImportProgress.FINISHED || progress == ImportProgress.WAITING) return progress
        }
        error("The import never ends")
    }

    /** After a crash, like at the start of the server. */
    suspend fun recover(id: AcquisitionId): ImportProgress {
        restart()
        files.finishInterrupted()
        downloads.finishStarted(id)
        history.finishInterruptedRestores()
        return run(id)
    }

    suspend fun row(id: AcquisitionId): AcquisitionRow = dao.find(id).shouldNotBeNull()

    suspend fun file(
        id: AcquisitionId,
        index: Int = 0,
    ): AcquisitionFileRow = dao.findFiles(id).first { it.fileIndex == index }

    suspend fun recycledFiles(): List<RecycledFileRow> = recycled.findAll(ContentAccess.All)

    fun at(path: String): Path = fs.getPath(folder + path)

    /** The paths of all files below a folder, without what is in the recycle bin. */
    fun filesIn(path: String): List<String> = walk(path).filter { RECYCLE_BIN !in it.toString() }.map { it.toString().removePrefix(folder) }

    /** What was written at the start of a video. */
    fun markOf(path: String): String = markOf(at(path))

    /** Of all videos in the library and its recycle bin. */
    fun marksIn(path: String): List<String> = walk(path).map { markOf(it) }

    fun markOf(path: Path): String =
        Files
            .newInputStream(path)
            .use { it.readNBytes(100) }
            .decodeToString()
            .substringBefore('\n')
            .split(' ')
            .drop(3)
            .joinToString(" ")

    private fun walk(path: String): List<Path> =
        Files.walk(at(path)).use { paths ->
            paths
                .asSequence()
                .filter { it.isRegularFile() }
                .sorted()
                .toList()
        }

    /** All that a client has of a download. */
    fun downloaded(id: AcquisitionId): List<String> = filesIn("/downloads/$id")
}

internal fun AcquisitionRow.fromUsenet(): AcquisitionRow = copy(protocol = DownloadProtocol.USENET)

/** As it was when a download was started, and whether it may be replaced. */
internal fun MediaLink.asPresent(
    isAgreed: Boolean = true,
    wasKept: Boolean = false,
) = PresentFileVersion(id, filePath, sizeBytes, modifiedAt, isAgreed, wasKept)

/** Of a file that is in the library, when only its length is known. */
internal fun createLengthOf(
    link: MediaLink,
    duration: Duration,
) = createStream(link, height = 0).copy(codecName = "unknown", width = null, height = null, duration = duration)

/** What was measured in a file that is in the library. */
internal fun createStream(
    link: MediaLink,
    height: Int,
) = StreamEncoding(
    id = StreamEncodingId("video-${link.id}"),
    codecName = "h264",
    width = height * 16 / 9,
    height = height,
    type = StreamEncodingType.VIDEO,
    mediaLinkId = link.id,
    default = true,
)
