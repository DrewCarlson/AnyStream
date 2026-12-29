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

import anystream.acquisition.tracking.Requester
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.PlaybackHistoryDao
import anystream.db.PlaybackStatesDao
import anystream.db.RecycledFileDao
import anystream.db.createTestDatabase
import anystream.library.files.DiskLibraryFiles
import anystream.library.files.LibraryFiles
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.observability.MediaChangeNotifier
import anystream.library.watcher.FileSystemWatcher
import anystream.library.workers.LifecyclePublisher
import anystream.media.scanner.MediaFileScanner
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.FileTransfer
import anystream.models.ImportStep
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.RecycledFileId
import anystream.models.UserId
import anystream.util.ObjectId
import anystream.util.RECYCLE_BIN
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import org.jooq.DSLContext
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.impl.DSL
import org.jooq.impl.DefaultExecuteListenerProvider
import java.nio.file.FileSystems
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

private const val EPISODES_PATH = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E01-E02 - Both.mkv"
private const val VERSION_PATH = "/movies/Quiet River (2024)/Quiet River (2024) - 2160p.mkv"
private val WRITES = Regex("^\\s*(insert|update|delete|replace)\\b", RegexOption.IGNORE_CASE)

/** When the library is scanned after the server was stopped. */
private enum class ScanTime {
    /** The worst case, for example when the disk was disconnected at the start. */
    BEFORE_START,

    /** After the files are completed, but before the import goes on. */
    AFTER_START,

    BOTH,
}

/** Stops before each change of the database, also in the middle of a transaction. */
internal fun DSLContext.stoppedBy(crashes: CrashPoints): DSLContext {
    val listener = object : ExecuteListener {
        override fun executeStart(ctx: ExecuteContext) {
            if (WRITES.containsMatchIn(ctx.sql().orEmpty())) crashes.pass()
        }
    }
    return DSL.using(configuration().deriveAppending(DefaultExecuteListenerProvider(listener)))
}

/** The importer with the real library: real files on a real disk, the database and the scanner. Only `ffprobe` is replaced. */
private class DiskServer(
    private val stored: DSLContext,
    folder: Path,
    crashes: CrashPoints = CrashPoints(),
) {
    private val db = stored.stoppedBy(crashes)
    private val states = PlaybackStatesDao(stored)
    private val plays = PlaybackHistoryDao(stored)
    private lateinit var scanner: MediaFileScanner
    private val notifier = mockk<MediaChangeNotifier>(relaxed = true)
    private val watcher = mockk<FileSystemWatcher> { every { hold(any()) } returns AutoCloseable {} }
    val fixture = ImportFixture(db, FileSystems.getDefault(), folder.toString(), crashes, ::createLibrary)

    /** Without anything that the one before has kept in memory. */
    private fun createLibrary(fixture: ImportFixture): LibraryFiles {
        val fs = FileSystems.getDefault()
        val links = MediaLinkDao(db)
        scanner = MediaFileScanner(links, LibraryDao(db), MetadataDao(db), fs, notifier)
        val library = DiskLibraryFiles(
            mediaLinkDao = links,
            libraryDao = LibraryDao(db),
            metadataDao = MetadataDao(db),
            recycledFileDao = RecycledFileDao(db),
            releaseDao = MediaLinkReleaseDao(db),
            scanner = scanner,
            watcher = watcher,
            analyzer = mockk(),
            queue = SqliteJobQueue(SqliteJobDao(db)),
            lifecycle = LifecyclePublisher(),
            mediaChangeNotifier = notifier,
            fs = fs,
            clock = fixture.clock,
        )
        return object : LibraryFiles by library {
            override suspend fun measure(path: Path) = fixture.library.measure(path)
        }
    }

    /** The recorded calls would keep the whole server in memory. */
    fun close() = clearMocks(notifier, watcher)

    suspend fun scan() {
        scanner.scan(fixture.movies)
        scanner.scan(fixture.shows)
    }

    /** Files that were there for a long time, and were watched. */
    suspend fun prepare() {
        fixture.prepare()
        fixture.metadata.insertMetadata(fixture.createMovie("other", "Other Movie", year = 2020))
        val first = fixture.users.addUser("first")
        val second = fixture.users.addUser("second")
        val movie = fixture.addReplaceable(MOVIE_PATH, ids("movie"))
        val version = fixture.addVersion("movie", 2)
        val release = fixture.releaseOf(version.id, "Quiet.River.2024.2160p.WEB-DL.x265-GROUP")
        val another = fixture.addReplaceable(VERSION_PATH, ids("movie"), createVideo(1.1, 2160, mark = "version"), release)
        // As large as the old one, so that it can only be told apart by more than its size.
        val other = fixture.addReplaceable(
            "/movies/Other Movie (2020)/Other Movie (2020).mkv",
            ids("other"),
            createVideo(1.0, mark = "other"),
        )
        val episode = fixture.addReplaceable(EPISODE_PATH, ids("e1"))
        val next = fixture.addReplaceable(EPISODE_PATH.replace("01 - Title 1", "02 - Title 2"), ids("e2"), createVideo(1.0, mark = "next"))
        listOf(movie to 50, other to 20, episode to 40, next to 10).forEach { (link, minutes) -> watch(first, link, minutes.minutes) }
        watch(second, another, 30.minutes)
        scan()
        makeReady()
    }

    private suspend fun watch(
        user: UserId,
        link: MediaLink,
        position: Duration,
    ) {
        val state = PlaybackState(
            id = PlaybackStateId(ObjectId.next()),
            mediaLinkId = link.id,
            metadataId = checkNotNull(link.metadataId),
            userId = user,
            position = position,
            runtime = 100.minutes,
            createdAt = fixture.clock.now(),
            updatedAt = fixture.clock.now(),
        )
        states.insert(state)
        plays.insert(state, fixture.clock.now(), position)
    }

    suspend fun makeReady() {
        val links = MediaLinkDao(stored)
        links.all().filter { it.lifecycleState != LifecycleState.READY.name }.forEach {
            links.setLifecycleState(
                it.id,
                LifecycleState.READY,
            )
        }
    }

    suspend fun run(id: AcquisitionId) {
        repeat(20) {
            when (fixture.downloads.run(id)) {
                ImportProgress.FINISHED -> return
                ImportProgress.REPEAT -> Unit
                ImportProgress.ANALYZING -> makeReady()
                ImportProgress.WAITING, ImportProgress.FILES_MISSING -> error("Nothing has to wait")
            }
        }
        error("The import never ends")
    }

    /** What the server does before it scans anything. */
    suspend fun start(id: AcquisitionId) {
        fixture.restart()
        fixture.clock.advance(1.minutes)
        fixture.files.finishInterrupted()
        fixture.downloads.finishStarted(id)
        fixture.history.finishInterruptedRestores()
    }

    /** Which record has which path, title, positions and history. None of that changes when a file is replaced at its path. */
    suspend fun describe(): Description {
        val links = MediaLinkDao(stored)
        return Description(
            links = links
                .all()
                .map {
                    listOf(
                        it.id,
                        it.filePath,
                        it.metadataId,
                        it.rootMetadataId,
                        links.findAdditionalEpisodeIds(it.id),
                    )
                }.toSet(),
            positions = states.all().map { listOf(it.userId, it.mediaLinkId, it.metadataId, it.position) }.toSet(),
            history = stored
                .fetch("SELECT user_id, media_link_id, metadata_id, show_id, title, episode FROM playback_history")
                .map { it.intoList() }
                .toSet(),
        )
    }

    data class Description(
        val links: Set<List<Any?>>,
        val positions: Set<List<Any?>>,
        val history: Set<List<Any?>>,
    )

    suspend fun findLink(path: String): MediaLink = fixture.links.findByFilePath(fixture.at(path).toString()).shouldNotBeNull()

    /** What the record says is what the disk has. */
    suspend fun checkRecords() {
        fixture.links.all().forEach { link ->
            withClue(link.filePath) { fixture.fs.getPath(link.filePath!!).fileSize() shouldBe link.sizeBytes }
        }
    }
}

/** Imports with the real [DiskLibraryFiles], as the present files of a user mostly have the path of the new ones. */
class DiskImportTest :
    FunSpec({
        suspend fun withServer(action: suspend DiskServer.(CrashPoints) -> Unit) {
            val (connection, db) = createTestDatabase()
            val folder = createTempDirectory("anystream-import").toRealPath()
            try {
                connection.use {
                    val crashes = CrashPoints()
                    val server = DiskServer(db, folder, crashes)
                    try {
                        server.prepare()
                        server.action(crashes)
                    } finally {
                        server.close()
                    }
                }
            } finally {
                folder.toFile().deleteRecursively()
            }
        }

        /** Stops the server at one point after the other, each time with a new library, until [action] runs through. */
        suspend fun checkEveryPoint(
            scanTime: ScanTime,
            start: suspend DiskServer.() -> AcquisitionId,
            action: suspend DiskServer.(AcquisitionId) -> Unit,
            whileStopped: suspend DiskServer.() -> Unit,
            check: suspend DiskServer.(AcquisitionId, isStopped: Boolean) -> Unit,
        ) {
            var point = 0
            var isStopped = true
            while (isStopped) {
                withServer { crashes ->
                    withClue("Stopped at point $point, scan ${scanTime.name}") {
                        val id = start()
                        val before = describe()
                        crashes.crashAt(point)
                        val error = runCatching { action(id) }.exceptionOrNull()
                        isStopped = crashes.isStopped
                        if (!isStopped && error != null) throw error
                        crashes.reset()
                        if (isStopped) {
                            whileStopped()
                            if (scanTime != ScanTime.AFTER_START) {
                                fixture.restart()
                                scan()
                                whileStopped()
                                describe() shouldBe before
                            }
                            start(id)
                            whileStopped()
                            if (scanTime != ScanTime.BEFORE_START) scan()
                            describe() shouldBe before
                            run(id)
                        }
                        scan()
                        describe() shouldBe before
                        checkRecords()
                        fixture.recycled.findUnfinished().shouldBeEmpty()
                        check(id, isStopped)
                    }
                }
                point++
            }
            // Every change of the database and every file has its own.
            point shouldBeGreaterThan 15
        }

        suspend fun DiskServer.checkReplaced(
            id: AcquisitionId,
            path: String,
            mark: String,
            canLink: Boolean,
        ) {
            fixture.markOf(path) shouldBe mark
            val old = fixture.recycledFiles().single()
            fixture.markOf(fixture.fs.getPath(old.path)) shouldBe "old"
            old.mediaLinkId shouldBe findLink(path).id
            fixture.row(id).state shouldBe AcquisitionState.SEEDING
            fixture.file(id).run { step to transfer } shouldBe
                (ImportStep.DONE to if (canLink) FileTransfer.LINK else FileTransfer.COPY)
            fixture.releases.find(findLink(path).id)?.acquisitionId shouldBe id
            val source = fixture.at(fixture.downloaded(id).single())
            isSameFile(source, fixture.at(path)) shouldBe canLink
            val events = fixture.dao.findEvents(ContentAccess.All, 50, acquisitionId = id).events
            events.map { it.kind }.sorted() shouldContainExactly
                listOf(AcquisitionEventKind.STARTED, AcquisitionEventKind.IMPORTED, AcquisitionEventKind.REPLACED).sorted()
            events.single { it.kind == AcquisitionEventKind.REPLACED }.recycledId shouldBe old.id
            // Nothing is left over next to it.
            fixture.filesIn("/movies").none { it.endsWith(".tmp") || ".anystream-" in it } shouldBe true
            fixture.filesIn("/tv").none { it.endsWith(".tmp") || ".anystream-" in it } shouldBe true
        }

        for (canLink in listOf(true, false)) {
            val way = if (canLink) "a hard link" else "a copy"
            for (scanTime in ScanTime.entries) {
                test("a movie at the path of the old one with $way, stopped at every step, scan ${scanTime.name}") {
                    checkEveryPoint(
                        scanTime = scanTime,
                        start = {
                            fixture.operations.canLink = canLink
                            fixture.addMovieDownload()
                        },
                        action = { run(it) },
                        whileStopped = {
                            fixture.marksIn("/movies") shouldContain "old"
                            fixture.marksIn("/downloads") shouldContain "new"
                        },
                    ) { id, _ -> checkReplaced(id, MOVIE_PATH, "new", canLink) }
                }
            }

            test("an episode at the path of the old one with $way, stopped at every step") {
                checkEveryPoint(
                    scanTime = ScanTime.BOTH,
                    start = {
                        fixture.operations.canLink = canLink
                        fixture.addEpisodeDownload("S01E01", items = ids("e1"))
                    },
                    action = { run(it) },
                    whileStopped = {
                        fixture.marksIn("/tv") shouldContain "old"
                        fixture.marksIn("/downloads") shouldContain "new S01E01"
                    },
                ) { id, _ -> checkReplaced(id, EPISODE_PATH, "new S01E01", canLink) }
            }
        }

        test("a scan at every step of an import finds nothing to change") {
            for (canLink in listOf(true, false)) {
                withServer {
                    fixture.operations.canLink = canLink
                    val id = fixture.addMovieDownload()
                    val before = describe()
                    var scans = 0
                    fixture.operations.onChange = {
                        scan()
                        describe() shouldBe before
                        scans++
                    }
                    run(id)
                    fixture.operations.onChange = {}
                    scan()
                    describe() shouldBe before
                    scans shouldBeGreaterThan 3
                    checkReplaced(id, MOVIE_PATH, "new", canLink)
                }
            }
        }

        test("a Usenet file that is moved, stopped at every step") {
            for (canLink in listOf(true, false)) {
                checkEveryPoint(
                    scanTime = ScanTime.BOTH,
                    start = {
                        fixture.operations.canLink = canLink
                        fixture.contents.isRemoved = true
                        fixture.addMovieDownload { it.fromUsenet() }
                    },
                    action = { run(it) },
                    whileStopped = {
                        fixture.marksIn("/movies") shouldContain "old"
                        fixture.marksIn("/movies") + fixture.marksIn("/downloads") shouldContain "new"
                    },
                ) { id, _ ->
                    fixture.markOf(MOVIE_PATH) shouldBe "new"
                    fixture.markOf(fixture.fs.getPath(fixture.recycledFiles().single().path)) shouldBe "old"
                    fixture.downloaded(id).shouldBeEmpty()
                    fixture.row(id).state shouldBe AcquisitionState.FINISHED
                }
            }
        }

        test("restoring the old file at the same path, stopped at every step") {
            for (scanTime in ScanTime.entries) {
                checkEveryPoint(
                    scanTime = scanTime,
                    start = { fixture.addMovieDownload().also { run(it) } },
                    action = { fixture.history.restore(fixture.recycledFiles().single().id, EVERYBODY) },
                    whileStopped = {
                        fixture.marksIn("/movies") shouldContain "old"
                        fixture.marksIn("/movies") shouldContain "new"
                    },
                ) { _, isStopped ->
                    val expected = if (isStopped) setOf("old", "new") else setOf("old")
                    expected shouldContain fixture.markOf(MOVIE_PATH)
                    val inBin = fixture.recycledFiles().single()
                    setOf(fixture.markOf(MOVIE_PATH), fixture.markOf(fixture.fs.getPath(inBin.path))) shouldBe setOf("old", "new")
                    // It can still be put back.
                    fixture.restoreShown(inBin.id)
                    fixture.recycledFiles().single().mediaLinkId shouldBe findLink(MOVIE_PATH).id
                }
            }
        }

        test("restoring a file with another name, stopped at every step") {
            var point = 0
            var isStopped = true
            while (isStopped) {
                withServer { crashes ->
                    withClue("Stopped at point $point") {
                        val oldPath = "/movies/Other Movie (2020)/Other Movie (2020).avi"
                        val first = fixture.fs.getPath(fixture.at(oldPath.replace(".avi", ".mkv")).toString())
                        fixture.links
                            .findByFilePath(first.toString())
                            .shouldNotBeNull()
                            .let { fixture.links.deleteById(it.id) }
                        first.deleteExisting()
                        fixture.addReplaceable(oldPath, ids("other"), createVideo(1.0, 720, mark = "old"))
                        makeReady()
                        val name = "Other.Movie.2020.1080p.WEB-DL.x264-GROUP"
                        val id = fixture.addDownload(name, "other", ids("other"), mapOf("$name.mkv" to createVideo(mark = "new")))
                        run(id)
                        fixture.clock.advance(1.minutes)
                        val recycled = fixture.recycledFiles().single { it.originalPath.endsWith(".avi") }
                        crashes.crashAt(point)
                        val error = runCatching { fixture.history.restore(recycled.id, EVERYBODY) }.exceptionOrNull()
                        isStopped = crashes.isStopped
                        if (!isStopped && error != null) throw error
                        crashes.reset()
                        // A second start changes nothing.
                        repeat(2) { start(id) }
                        val files = listOf(oldPath, oldPath.replace(".avi", ".mkv")).filter { fixture.at(it).exists() }
                        files.size shouldBe 1
                        scan()
                        checkRecords()
                        val restored = fixture.history
                            .find(ContentAccess.All)
                            .events
                            .count { it.kind == AcquisitionEventKind.RESTORED }
                        // What a person asked for isn't lost once it has begun.
                        if (files.single() == oldPath) restored shouldBe 1
                        if (!isStopped) {
                            // Changing one's mind leaves one file as well.
                            for (ending in listOf(".mkv", ".avi", ".mkv")) {
                                val other = fixture.recycledFiles().single {
                                    it.originalPath ==
                                        fixture.at(oldPath.replace(".avi", ending)).toString()
                                }
                                fixture.restoreShown(other.id)
                                listOf(".avi", ".mkv").filter { fixture.at(oldPath.replace(".avi", it)).exists() } shouldBe listOf(ending)
                            }
                            checkRecords()
                        }
                    }
                }
                point++
            }
            point shouldBeGreaterThan 5
        }

        test("a file with two episodes makes place for two files, stopped at every step") {
            var point = 0
            var isStopped = true
            while (isStopped) {
                withServer { crashes ->
                    withClue("Stopped at point $point") {
                        // Watched up to the first episode.
                        val both = fixture.addReplaceable(EPISODES_PATH, ids("e1", "e2"), createVideo(1.2, 720, mark = "both"))
                        scan()
                        makeReady()
                        val positions = describe().positions
                        val id = fixture.addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"))
                        crashes.crashAt(point)
                        val error = runCatching { run(id) }.exceptionOrNull()
                        isStopped = crashes.isStopped
                        if (!isStopped && error != null) throw error
                        crashes.reset()
                        if (isStopped) {
                            fixture.marksIn("/tv").filter { "new" !in it }.toSet() shouldBe
                                setOf("both", "next", "old")
                            start(id)
                            scan()
                            run(id)
                        }
                        scan()
                        checkRecords()
                        fixture.links.findById(both.id) shouldBe null
                        fixture.filesIn("/tv").map { fixture.markOf(it) } shouldContainExactly listOf("new S01E01", "new S01E02")
                        fixture.recycledFiles().map { fixture.markOf(fixture.fs.getPath(it.path)) }.toSet() shouldBe
                            setOf("both", "next", "old")
                        describe().positions shouldBe positions
                    }
                }
                point++
            }
            point shouldBeGreaterThan 20
        }

        test("a file at another path, stopped at every step") {
            var point = 0
            var isStopped = true
            while (isStopped) {
                withServer { crashes ->
                    withClue("Stopped at point $point") {
                        val present = findLink("/movies/Other Movie (2020)/Other Movie (2020).mkv")
                        val release = "Other.Movie.2020.1080p.WEB-DL.x264-GROUP"
                        // Another extension is another path.
                        val id = fixture.addDownload(release, "other", ids("other"), mapOf("$release.mp4" to createVideo(mark = "new")))
                        val before = describe()
                        crashes.crashAt(point)
                        val error = runCatching { run(id) }.exceptionOrNull()
                        isStopped = crashes.isStopped
                        if (!isStopped && error != null) throw error
                        crashes.reset()
                        if (isStopped) {
                            fixture.marksIn("/movies") shouldContain "other"
                            start(id)
                            scan()
                            run(id)
                        }
                        scan()
                        checkRecords()
                        val new = findLink("/movies/Other Movie (2020)/Other Movie (2020).mp4")
                        fixture.links.findById(present.id) shouldBe null
                        new.metadataId shouldBe MetadataId("other")
                        fixture.markOf(fixture.fs.getPath(fixture.recycledFiles().single().path)) shouldBe "other"
                        // The position goes to the new file, and nothing else moves.
                        describe().positions shouldBe before.positions.map { it.replace(present.id, new.id) }.toSet()
                        (describe().links - before.links) shouldHaveSize 1
                    }
                }
                point++
            }
            point shouldBeGreaterThan 15
        }

        test("the old file stays when its title is removed in the middle of the import") {
            withServer {
                val id = fixture.addMovieDownload()
                var changes = 0
                fixture.operations.onChange = {
                    // The new one is next to the old one.
                    if (changes++ == 0) fixture.metadata.deleteById(MetadataId("movie"))
                }
                val progress = runCatching { run(id) }
                withClue(progress.toString()) {
                    fixture.marksIn("/movies") shouldContain "old"
                    fixture.marksIn("/downloads") shouldContain "new"
                }
                // Not even when its time in the recycle bin is over.
                fixture.clock.advance(8.days)
                fixture.history.cleanUp()
                fixture.marksIn("/movies") shouldContain "old"
            }
        }

        test("the bin isn't found by a scan, and an empty one is removed") {
            withServer {
                val id = fixture.addMovieDownload()
                run(id)
                val bin = fixture.at("/movies").resolve(RECYCLE_BIN)
                bin.exists() shouldBe true
                scan()
                fixture.links.all().none { RECYCLE_BIN in it.filePath!! } shouldBe true
                fixture.files.deleteRecycled(fixture.recycledFiles().single().id)
                bin.exists() shouldBe false
                fixture.markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        test("a download that was saved in the library keeps its own files") {
            withServer {
                val inLibrary = "/movies/Quiet.River.2024.1080p.WEB-DL.x264-GROUP.mkv"
                fixture.contents.folders["download"] = "/movies"
                val name = inLibrary.substringAfterLast('/')
                val id = fixture.addDownload(
                    name.removeSuffix(".mkv"),
                    "movie",
                    ids("movie"),
                    mapOf(name to createVideo(mark = "new")),
                )
                // The library knows it already, like one that somebody imports from the client.
                scan()
                val path = fixture.at(inLibrary).toString()
                val found = fixture.links.findByFilePath(path).shouldNotBeNull()
                fixture.links.updateMetadataIds(MediaLinkMetadataUpdate(found.id, MetadataId("movie"), MetadataId("movie")))
                makeReady()
                run(id)
                fixture.row(id).state shouldBe AcquisitionState.SEEDING
                fixture.markOf(inLibrary) shouldBe "new"
                fixture.markOf(MOVIE_PATH) shouldBe "new"
                fixture.recycledFiles().map { it.originalPath } shouldBe listOf(fixture.at(MOVIE_PATH).toString())
            }
        }
    })

private suspend fun ImportFixture.restoreShown(id: RecycledFileId) =
    history.restore(id, EVERYBODY, history.findInTheWay(id, ContentAccess.All).files)

private val EVERYBODY = Requester(userId = null, access = ContentAccess.All)

private fun List<Any?>.replace(
    old: MediaLinkId,
    new: MediaLinkId,
): List<Any?> = map { if (it == old) new else it }
