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
package anystream.library.workers

import anystream.commands.JobId
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobProblem
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobResult
import anystream.library.jobs.JobRow
import anystream.library.jobs.JobState
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testMediaChangeNotifier
import anystream.library.watcher.FileSystemWatcher
import anystream.media.createMovieDirectory
import anystream.media.scanner.MediaFileScanner
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.testing.testPicture
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.Stage
import anystream.models.api.ItemVerbState
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.jooq.DSLContext
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteRecursively
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration

class DiscovererTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val fs by bindFileSystem()
        val watcher by bindForTest({ mockk<FileSystemWatcher>(relaxed = true) })

        test("discovers files, marks SCANNED, enqueues IDENTIFY jobs")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()

                val movieLibrary = libraryDao
                    .fetchLibraries()
                    .firstOrNull { it.mediaKind == MediaKind.MOVIE }
                    .shouldNotBeNull()

                val (moviesRoot, movieFolders) = fs.createMovieDirectory()
                val rootDir = libraryDao.insertDirectory(
                    parentId = null,
                    libraryId = movieLibrary.id,
                    path = moviesRoot.absolutePathString(),
                )

                val scanner = MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, testMediaChangeNotifier())
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val publisher = LifecyclePublisher()
                val discoverer = Discoverer(
                    scanner,
                    libraryDao,
                    mediaLinkDao,
                    queue,
                    publisher,
                    fs,
                    watcher,
                    testLocalArtwork(db, fs),
                    mockk(),
                    testNfoFiles(db, fs),
                    mockk(),
                )

                val rootJobId = queue.submit(
                    testNewJobRow(
                        stage = Stage.DISCOVER,
                        targetKind = TargetKind.DIRECTORY,
                        targetId = rootDir.id.value,
                        targetPath = "/${movieLibrary.id.value}/${rootDir.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue
                    .claimNext(Stage.DISCOVER, "test")
                    .shouldNotBeNull()
                claimed.row.id shouldBe rootJobId

                val outcome = discoverer.run(claimed)
                outcome.shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                // All discovered links in SCANNED state
                val expectedFileCount = movieFolders.values.sumOf { it.size }
                val links = mediaLinkDao.all().shouldHaveSize(expectedFileCount)
                links.forEach { link ->
                    link.lifecycleState shouldBe LifecycleState.SCANNED.name
                }

                // One IDENTIFY job per link
                val identifyJobs: List<JobRow> = links
                    .flatMap { link ->
                        jobDao.listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    }.filter { it.stage == Stage.IDENTIFY }
                identifyJobs.shouldHaveSize(expectedFileCount)
                identifyJobs.forEach { job ->
                    job.state shouldBe JobState.PENDING
                }
            }

        test("a file whose job couldn't be stored is found by the next scan")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val (moviesRoot, movieFolders) = fs.createMovieDirectory()
                val dir = libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
                val scanner = MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, testMediaChangeNotifier())
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val discoverer = Discoverer(
                    scanner,
                    libraryDao,
                    mediaLinkDao,
                    queue,
                    LifecyclePublisher(),
                    fs,
                    watcher,
                    testLocalArtwork(db, fs),
                    mockk(),
                    testNfoFiles(db, fs),
                    mockk(),
                )

                suspend fun scan(): WorkerOutcome<*> {
                    queue.submit(
                        testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, dir.id.value, "/${library.id.value}/${dir.id.value}", 0),
                    )
                    return discoverer.run(queue.claimNext(Stage.DISCOVER, "test").shouldNotBeNull())
                }
                // Like a server that stops there.
                db.execute(
                    "CREATE TRIGGER stop BEFORE INSERT ON job WHEN NEW.stage = 'IDENTIFY' BEGIN SELECT RAISE(ABORT, 'stopped'); END",
                )
                runCatching { scan() }
                val count = movieFolders.values.sumOf { it.size }
                mediaLinkDao.all().map { it.lifecycleState } shouldBe List(count) { LifecycleState.NEW.name }

                db.execute("DROP TRIGGER stop")
                scan().shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                mediaLinkDao.all().forEach { link ->
                    link.lifecycleState shouldBe LifecycleState.SCANNED.name
                    jobDao.listByTarget(TargetKind.MEDIA_LINK.name, link.id.value).count { it.stage == Stage.IDENTIFY } shouldBe 1
                }
            }

        test("returns Cancelled when shouldCancel is set")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()

                val library = libraryDao
                    .fetchLibraries()
                    .first { it.mediaKind == MediaKind.MOVIE }
                val (moviesRoot, _) = fs.createMovieDirectory()
                val dir = libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())

                val scanner = MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, testMediaChangeNotifier())
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val publisher = LifecyclePublisher()
                val discoverer = Discoverer(
                    scanner,
                    libraryDao,
                    mediaLinkDao,
                    queue,
                    publisher,
                    fs,
                    watcher,
                    testLocalArtwork(db, fs),
                    mockk(),
                    testNfoFiles(db, fs),
                    mockk(),
                )

                val jobId = queue.submit(
                    testNewJobRow(
                        stage = Stage.DISCOVER,
                        targetKind = TargetKind.DIRECTORY,
                        targetId = dir.id.value,
                        targetPath = "/x/${dir.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue
                    .claimNext(Stage.DISCOVER, "test")
                    .shouldNotBeNull()
                queue.markShouldCancel(jobId)

                val outcome = discoverer.run(ClaimedJob(claimed.row))
                outcome.shouldBeInstanceOf<WorkerOutcome.Failure.Cancelled>()
            }

        suspend fun discover(
            targetKind: TargetKind,
            targetId: String,
            payload: String? = null,
            fileSystem: FileSystem = fs,
        ): WorkerOutcome<*> {
            val scanner = MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fileSystem, testMediaChangeNotifier())
            val queue = SqliteJobQueue(SqliteJobDao(db))
            queue.submit(
                testNewJobRow(
                    stage = Stage.DISCOVER,
                    targetKind = targetKind,
                    targetId = targetId,
                    targetPath = "/x/$targetId",
                    nextAttemptAt = 0,
                    payload = payload,
                ),
            )
            val claimed = queue.claimNext(Stage.DISCOVER, "test").shouldNotBeNull()
            return Discoverer(
                scanner,
                libraryDao,
                mediaLinkDao,
                queue,
                LifecyclePublisher(),
                fileSystem,
                watcher,
                testLocalArtwork(db, fileSystem),
                mockk(),
                testNfoFiles(db, fileSystem),
                mockk(),
            ).run(claimed)
        }

        test("removing a library root deletes its records whether or not it is available")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val (moviesRoot, _) = fs.createMovieDirectory()
                val available = libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
                val missing = libraryDao.insertDirectory(null, library.id, "/missing")
                discover(TargetKind.DIRECTORY, available.id.value).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

                val payload = JobPayload.RemoveLibraryRoot.encode()
                listOf(available, missing).forEach { directory ->
                    discover(TargetKind.DIRECTORY, directory.id.value, payload).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                    libraryDao.fetchDirectory(directory.id) shouldBe null
                }
                mediaLinkDao.all().shouldHaveSize(0)
                libraryDao.fetchRemovedFolders().toSet() shouldBe setOf(available.filePath, missing.filePath)
            }

        test("a title loses the pictures that were in a removed library root")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val folder = fs.getPath("/movies/Movie").createDirectories()
                folder.resolve("Movie.mkv").writeText("movie")
                val directory = libraryDao.insertDirectory(null, library.id, "/movies")
                val movie = TestLibrary(db).addMovie("Movie", hasFile = false)
                discover(TargetKind.DIRECTORY, directory.id.value)
                mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(mediaLinkDao.all().single().id, movie, movie))
                folder.resolve("poster.jpg").writeBytes(testPicture())
                discover(TargetKind.DIRECTORY, directory.id.value)
                val store = MetadataImageStore(fs.getPath("/data"), db)
                store.findAll(movie).shouldHaveSize(1)

                discover(TargetKind.DIRECTORY, directory.id.value, JobPayload.RemoveLibraryRoot.encode())
                store.findAll(movie).shouldHaveSize(0)
            }

        test("copies that take over the titles of a removed library root are processed again")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val (old, new) = listOf("/old", "/new").map { path ->
                    val folder = fs.getPath(path).createDirectory()
                    listOf("Movie.mkv", "Movie.srt").forEach { name ->
                        folder.resolve(name).apply {
                            writeText(name)
                            setLastModifiedTime(FileTime.fromMillis(name.hashCode().toLong()))
                        }
                    }
                    libraryDao.insertDirectory(null, library.id, path)
                }
                val movie = TestLibrary(db).addMovie("Movie", hasFile = false)
                discover(TargetKind.DIRECTORY, old.id.value)
                mediaLinkDao.all().forEach { mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(it.id, movie, movie)) }
                discover(TargetKind.DIRECTORY, new.id.value)
                SqliteJobDao(db).run {
                    mediaLinkDao.all().flatMap { listByTarget(TargetKind.MEDIA_LINK.name, it.id.value) }.forEach { cancel(it.id, 1) }
                }

                discover(TargetKind.DIRECTORY, old.id.value, JobPayload.RemoveLibraryRoot.encode())
                    .shouldBeInstanceOf<WorkerOutcome.Success<*>>()

                mediaLinkDao.all().map { it.metadataId } shouldBe listOf(movie, movie)
                val copy = mediaLinkDao.findByFilePath("/new/Movie.mkv").shouldNotBeNull()
                SqliteJobDao(db)
                    .listByTarget(TargetKind.MEDIA_LINK.name, copy.id.value)
                    .single { it.state == JobState.PENDING }
                    .run {
                        stage shouldBe Stage.IDENTIFY
                        directoryId shouldBe new.id
                    }
                mediaLinkDao.findByFilePath("/new/Movie.srt").shouldNotBeNull().lifecycleState shouldBe LifecycleState.READY.name
            }

        test("library roots are watched from their first scan until they are removed")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val root = fs.getPath("/movies").createDirectory()
                root.resolve("Movie (2000)").createDirectory()

                discover(TargetKind.LIBRARY, library.id.value, JobPayload.AddLibraryRoot("/movies").encode())
                    .shouldBeInstanceOf<WorkerOutcome.Success<*>>()

                val directory = libraryDao.fetchDirectoryByPath("/movies").shouldNotBeNull()
                val nested = libraryDao.fetchDirectoryByPath("/movies/Movie (2000)").shouldNotBeNull()
                discover(TargetKind.DIRECTORY, nested.id.value)
                verify(exactly = 1) { watcher.watch(any()) }
                verify { watcher.watch(directory) }

                discover(TargetKind.DIRECTORY, directory.id.value, JobPayload.RemoveLibraryRoot.encode())
                coVerify(exactly = 1) { watcher.unwatch(directory.id) }
            }

        test("a folder is only added once, however its path is written")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                fs.getPath("/movies").createDirectory()
                listOf("/movies/../movies/", "/movies/", "/movies").forEach { path ->
                    discover(TargetKind.LIBRARY, library.id.value, JobPayload.AddLibraryRoot(path).encode())
                        .shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                }
                libraryDao.fetchLibraryRootDirectories(library.id).map { it.filePath } shouldBe listOf("/movies")
            }

        test("an unavailable root is reported without skipping the other roots")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val missing = libraryDao.insertDirectory(null, library.id, "/missing")
                val (moviesRoot, _) = fs.createMovieDirectory()
                libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())

                discover(TargetKind.LIBRARY, library.id.value).shouldBeInstanceOf<WorkerOutcome.Failure.IoFailure>()

                libraryDao.fetchDirectory(missing.id).shouldNotBeNull()
                mediaLinkDao.all().shouldNotBeEmpty()
            }

        test("folders that can't be read are reported, everything else is added")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val root = Files.createTempDirectory("discoverer").toRealPath()
                val unreadable = listOf("A", "C").map { root.resolve(it).createDirectory() }
                try {
                    root
                        .resolve("B")
                        .createDirectory()
                        .resolve("B.mkv")
                        .createFile()
                    unreadable.forEach { Files.setPosixFilePermissions(it, emptySet()) }
                    val directory = libraryDao.insertDirectory(null, library.id, root.absolutePathString())
                    val problem = JobProblem(ProblemCode.PATH_UNAVAILABLE, "Couldn't read $root/A and 1 more")

                    listOf(TargetKind.DIRECTORY to directory.id.value, TargetKind.LIBRARY to library.id.value).forEach { (kind, id) ->
                        discover(kind, id, fileSystem = root.fileSystem)
                            .shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                            .value shouldBe JobResult(problem = problem)
                    }
                    mediaLinkDao.all().map { it.filePath } shouldBe listOf("$root/B/B.mkv")
                } finally {
                    unreadable.forEach { Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rwx------")) }
                    root.deleteRecursively()
                }
            }

        test("a rescan links late subtitles, repairs wrong links and leaves correct ones alone")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val root = fs.getPath("/movies").createDirectory()
                val directory = libraryDao.insertDirectory(null, library.id, root.absolutePathString())

                suspend fun find(name: String) = mediaLinkDao.findByFilePath(root.resolve(name).absolutePathString()).shouldNotBeNull()

                val names = listOf("Movie.mkv", "Movie 2.mkv", "Movie.srt", "Movie 2.srt", "English.srt")
                names.forEach { root.resolve(it).createFile() }
                discover(TargetKind.DIRECTORY, directory.id.value).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

                val (movie, movie2) = listOf("Movie", "Movie 2").map { title ->
                    val now = Clock.System.now()
                    val id = MetadataId(ObjectId.next())
                    MetadataDao(db).insertMetadata(
                        Metadata(
                            id = id,
                            title = title,
                            mediaKind = MediaKind.MOVIE,
                            mediaType = MediaType.MOVIE,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                    id
                }
                mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(find("Movie.mkv").id, movie, movie))
                // Every subtitle was linked to the video enriched last.
                listOf("Movie 2.mkv", "Movie.srt", "Movie 2.srt", "English.srt").forEach { name ->
                    mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(find(name).id, movie2, movie2))
                }
                names.forEach { mediaLinkDao.setLifecycleState(find(it).id, LifecycleState.READY) }
                val correctLink = find("Movie 2.srt")

                root.resolve("Movie.en.srt").createFile()
                discover(TargetKind.DIRECTORY, directory.id.value).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

                listOf("Movie.srt", "Movie.en.srt").forEach { name ->
                    val link = find(name)
                    link.metadataId shouldBe movie
                    link.rootMetadataId shouldBe movie
                    link.lifecycleState shouldBe LifecycleState.READY.name
                }
                find("Movie 2.srt") shouldBe correctLink
                find("English.srt").metadataId shouldBe null
                // An unlinked subtitle is not a problem the user has to fix.
                find("English.srt").lifecycleState shouldBe LifecycleState.READY.name
                mediaLinkDao.countsByBasePath(directory.filePath).unmatched shouldBe 0
                mediaLinkDao.countMatchedUnmatchedByDirectoryIds(listOf(directory.id)).second shouldBe 0
                SqliteJobDao(db).listItems(verbState = ItemVerbState.ATTENTION).map { it.mediaLinkId } shouldNotContain
                    find("English.srt").id
            }

        test("deleted files are reported as removed once, replaced and interrupted ones are processed again")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val root = fs.getPath("/movies").createDirectory()
                val directory = libraryDao.insertDirectory(null, library.id, root.absolutePathString())
                val files = listOf("A", "BB", "CCC").map { root.resolve("$it.mkv").apply { writeText(it) } }
                val scanner = MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, testMediaChangeNotifier())
                val queue = mockk<JobQueue>(relaxed = true)
                val discoverer = Discoverer(
                    scanner,
                    libraryDao,
                    mediaLinkDao,
                    queue,
                    LifecyclePublisher(),
                    fs,
                    watcher,
                    testLocalArtwork(db, fs),
                    mockk(),
                    testNfoFiles(db, fs),
                    mockk(),
                )
                val job = ClaimedJob(
                    mockk(relaxed = true) {
                        every { targetKind } returns TargetKind.DIRECTORY
                        every { targetId } returns directory.id.value
                        every { payload } returns null
                        every { rootJobId } returns JobId(1)
                    },
                )
                // Stopped before the files were processed.
                scanner.scan(directory)
                discoverer.run(job).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                val (a, b, c) = files.map { mediaLinkDao.findByFilePath(it.absolutePathString()).shouldNotBeNull() }
                coVerify(exactly = 1) { queue.recordScanFiles(JobId(1), emptyList(), match { it.toSet() == setOf(a.id, b.id, c.id) }) }
                coVerify(exactly = 3) { queue.submit(match { it.stage == Stage.IDENTIFY }, any()) }

                listOf(a, b, c).forEach { mediaLinkDao.setLifecycleState(it.id, LifecycleState.READY) }
                files[0].deleteExisting()
                files[1].writeText("a better version")
                discoverer.run(job).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                // Known files that aren't there anymore are the removed ones, those that aren't known are finished later.
                coVerify(exactly = 1) {
                    queue.recordScanFiles(JobId(1), match { it.toSet() == setOf(a.id, c.id) }, match { it.toSet() == setOf(b.id, c.id) })
                }
                coVerify(exactly = 4) { queue.submit(match { it.stage == Stage.IDENTIFY }, any()) }

                mediaLinkDao.setLifecycleState(b.id, LifecycleState.READY)
                discoverer.run(job).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                coVerify(exactly = 1) {
                    queue.recordScanFiles(JobId(1), match { it.toSet() == setOf(b.id, c.id) }, match { it.toSet() == setOf(b.id, c.id) })
                }
            }

        test("subtitles in their own directories are linked to the videos above")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
                val root = fs.getPath("/tv").createDirectory()
                val directory = libraryDao.insertDirectory(null, library.id, root.absolutePathString())
                val season = root
                    .resolve("Show")
                    .createDirectory()
                    .resolve("Season 01")
                    .createDirectory()
                val subtitles = season.resolve("Subs").createDirectory()

                suspend fun find(path: Path) = mediaLinkDao.findByFilePath(path.absolutePathString()).shouldNotBeNull()

                val videos = List(2) { season.resolve("Show.S01E0${it + 1}.1080p.mkv").createFile() }
                val named = subtitles.resolve("Show.S01E02.en.srt").createFile()
                val generic = subtitles.resolve("English.srt").createFile()
                val inDirectory = subtitles
                    .resolve("Show.S01E01.1080p")
                    .createDirectory()
                    .resolve("2_English.srt")
                    .createFile()
                discover(TargetKind.DIRECTORY, directory.id.value).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                val episodes = videos.map { video ->
                    val now = Clock.System.now()
                    val id = MetadataId(ObjectId.next())
                    MetadataDao(db).insertMetadata(
                        Metadata(id = id, mediaKind = MediaKind.TV, mediaType = MediaType.TV_EPISODE, createdAt = now, updatedAt = now),
                    )
                    mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(find(video).id, id, id))
                    id
                }

                discover(TargetKind.DIRECTORY, directory.id.value).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

                find(inDirectory).metadataId shouldBe episodes[0]
                find(named).metadataId shouldBe episodes[1]
                find(generic).metadataId shouldBe null
            }
    })
