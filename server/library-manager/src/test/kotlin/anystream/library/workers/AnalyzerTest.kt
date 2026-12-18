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

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkVersion
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.db.tables.references.MEDIA_LINK
import anystream.library.jobs.JobResult
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.testNewJobRow
import anystream.media.analyzer.MediaFileAnalyzer
import anystream.models.Descriptor
import anystream.models.ItemChangeKind
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.ProblemCode
import anystream.models.Stage
import com.github.kokorin.jaffree.JaffreeException
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffprobe.FFprobe
import com.github.kokorin.jaffree.ffprobe.Stream
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jooq.DSLContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.moveTo
import kotlin.io.path.writeText
import kotlin.time.Duration

/**
 * The Analyzer worker delegates to [MediaFileAnalyzer]. Real `FFprobe` work
 * is gated by `VIDEO_EXTENSIONS.contains(<ext>)`; using a non-video file
 * extension means the analyzer short-circuits with `ErrorNothingToImport`
 * (which the worker treats as success: there is simply no stream data to
 * import) and the lifecycle still advances to `ANALYZED`. This keeps the
 * test free of FFmpeg dependencies.
 */
@OptIn(ExperimentalPathApi::class)
class AnalyzerTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val fs by bindFileSystem()

        test("MEDIA_LINK target advances to ANALYZED and queues ENRICH")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val moviesRoot = fs.getPath("/movies").createDirectory()
                val rootDir = libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
                // Use a non-video extension so the analyzer's VIDEO_EXTENSIONS
                // filter excludes the file before it ever reaches FFprobe.
                val moviePath = moviesRoot.resolve("placeholder.placeholder").createFile()
                val link = moviePath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, rootDir.id)
                mediaLinkDao.insertLink(link).shouldBeTrue()
                mediaLinkDao.setLifecycleState(link.id, LifecycleState.MATCHED)

                val analyzer = MediaFileAnalyzer({ error("ffprobe should not be called") }, mediaLinkDao)
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val publisher = LifecyclePublisher()
                val worker = Analyzer(analyzer, mediaLinkDao, queue, publisher)

                queue.submit(
                    testNewJobRow(
                        stage = Stage.ANALYZE,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/x/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.ANALYZE, "test")!!
                val outcome = worker.run(claimed)
                outcome.shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.ANALYZED

                val enrichJobs = jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ENRICH }
                enrichJobs.shouldHaveSize(1)
            }

        test("non-MEDIA_LINK target rejected as UnsupportedMediaKind")
            .config(timeout = Duration.parse("10s")) {
                val analyzer = MediaFileAnalyzer({ error("unused") }, mediaLinkDao)
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val publisher = LifecyclePublisher()
                val worker = Analyzer(analyzer, mediaLinkDao, queue, publisher)

                // Build a synthetic claimed row pointing at a LIBRARY target
                queue.submit(
                    testNewJobRow(
                        stage = Stage.ANALYZE,
                        targetKind = TargetKind.LIBRARY,
                        targetId = "lib-x",
                        targetPath = "/lib-x",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.ANALYZE, "test")!!
                val outcome = worker.run(claimed)
                outcome shouldBe WorkerOutcome.Failure.UnsupportedMediaKind
            }

        /** Analyzes a video file that ffprobe can't read, or that doesn't exist. */
        suspend fun analyzeBroken(exists: Boolean): Pair<WorkerOutcome<*>, LifecycleState?> {
            libraryDao.insertDefaultLibraries().shouldBeTrue()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val folder = createTempDirectory("analyzer-test-")
            try {
                val root = libraryDao.insertDirectory(null, library.id, folder.absolutePathString())
                val file = folder.resolve("Movie (2000).mkv")
                if (exists) file.writeText("no video")
                val link = file.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, root.id)
                mediaLinkDao.insertLink(link).shouldBeTrue()
                mediaLinkDao.setLifecycleState(link.id, LifecycleState.MATCHED)
                val ffprobe = mockk<FFprobe>(relaxed = true)
                every { ffprobe.execute() } throws JaffreeException("Process execution has ended with non-zero status: 1")
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                queue.submit(
                    testNewJobRow(
                        stage = Stage.ANALYZE,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/x/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val outcome = Analyzer(MediaFileAnalyzer({ ffprobe }, mediaLinkDao), mediaLinkDao, queue, LifecyclePublisher())
                    .run(queue.claimNext(Stage.ANALYZE, "test")!!)
                jobDao.listByTarget(TargetKind.MEDIA_LINK.name, link.id.value).filter { it.stage == Stage.ENRICH }.shouldHaveSize(0)
                return outcome to mediaLinkDao.getLifecycleState(link.id)
            } finally {
                folder.deleteRecursively()
            }
        }

        test("a file that ffprobe can't read is FAILED") {
            val (outcome, state) = analyzeBroken(exists = true)
            outcome.shouldBeInstanceOf<WorkerOutcome.Failure.Problem>().code shouldBe ProblemCode.PROBE_FAILED
            state shouldBe LifecycleState.FAILED
        }

        test("a file that was ready before is reported as updated, and read again when it is replaced meanwhile") {
            libraryDao.insertDefaultLibraries().shouldBeTrue()
            val folder = createTempDirectory("analyzer-test-")
            try {
                val root = libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first().id, folder.absolutePathString())
                val file = folder.resolve("Movie (2000).mkv").apply { writeText("video") }
                val link = file.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, root.id).copy(sizeBytes = 5, modifiedAt = 1)
                mediaLinkDao.insertLink(link).shouldBeTrue()
                mediaLinkDao.setLifecycleState(link.id, LifecycleState.READY)
                val ffprobe = mockk<FFprobe>(relaxed = true)
                val stream = mockk<Stream>(relaxed = true) {
                    every { codecType } returns StreamType.VIDEO
                    every { codecName } returns "h264"
                }
                val queue = SqliteJobQueue(SqliteJobDao(db))
                val worker = Analyzer(MediaFileAnalyzer({ ffprobe }, mediaLinkDao), mediaLinkDao, queue, LifecyclePublisher())

                val isReplaced = AtomicBoolean()
                every { ffprobe.execute() } answers {
                    if (!isReplaced.getAndSet(true)) runBlocking { mediaLinkDao.replaceFile(MediaLinkVersion(link.id, 6, 2)) }
                    mockk(relaxed = true) { every { streams } returns listOf(stream) }
                }
                queue.submit(
                    testNewJobRow(
                        stage = Stage.ANALYZE,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/x/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val outcome = worker.run(queue.claimNext(Stage.ANALYZE, "test")!!)

                outcome
                    .shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
                    .value.change
                    ?.kind shouldBe ItemChangeKind.ANALYZED
                // Video, audio and subtitles of both files.
                verify(exactly = 6) { ffprobe.execute() }
                mediaLinkDao.countStreamDetails(link.id) shouldBe 1
            } finally {
                folder.deleteRecursively()
            }
        }

        /** Analyzes a video file, [onRead] is called whenever ffprobe reads it. */
        suspend fun analyzeVideo(
            onRead: (MediaLink) -> Unit,
            block: suspend (link: MediaLink, analyze: suspend () -> WorkerOutcome<JobResult>) -> Unit,
        ) {
            libraryDao.insertDefaultLibraries().shouldBeTrue()
            val folder = createTempDirectory("analyzer-test-")
            try {
                val root = libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first().id, folder.absolutePathString())
                val file = folder.resolve("Movie (2000).mkv").apply { writeText("video") }
                val link = file.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, root.id)
                mediaLinkDao.insertLink(link).shouldBeTrue()
                mediaLinkDao.setLifecycleState(link.id, LifecycleState.MATCHED)
                val ffprobe = mockk<FFprobe>(relaxed = true)
                every { ffprobe.execute() } answers {
                    onRead(link)
                    mockk(relaxed = true) { every { streams } returns emptyList() }
                }
                val queue = SqliteJobQueue(SqliteJobDao(db))
                queue.submit(
                    testNewJobRow(
                        stage = Stage.ANALYZE,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/x/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val job = queue.claimNext(Stage.ANALYZE, "test")!!
                val worker = Analyzer(MediaFileAnalyzer({ ffprobe }, mediaLinkDao), mediaLinkDao, queue, LifecyclePublisher())
                block(link) { worker.run(job) }
            } finally {
                folder.deleteRecursively()
            }
        }

        test("a file that is renamed before it could be read is read at its new path") {
            val isRenamed = AtomicBoolean()
            val rename = { link: MediaLink ->
                if (!isRenamed.getAndSet(true)) {
                    val old = Path(link.filePath!!)
                    val new = old.moveTo(old.resolveSibling("Movie (2001).mkv"))
                    db
                        .update(MEDIA_LINK)
                        .set(MEDIA_LINK.FILE_PATH, new.absolutePathString())
                        .where(MEDIA_LINK.ID.eq(link.id))
                        .execute()
                    throw JaffreeException("No such file or directory")
                }
            }
            analyzeVideo(rename) { link, analyze ->
                analyze().shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.ANALYZED
            }
        }

        test("a file doesn't become FAILED when the server is stopped while it is read") {
            lateinit var running: Job
            analyzeVideo(onRead = { running.cancel() }) { link, analyze ->
                coroutineScope {
                    running = launch(start = CoroutineStart.LAZY) { analyze() }
                    running.join()
                }
                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED
            }
        }

        test("a missing file is FAILED") {
            val (outcome, state) = analyzeBroken(exists = false)
            outcome.shouldBeInstanceOf<WorkerOutcome.Failure.Problem>().code shouldBe ProblemCode.FILE_UNREADABLE
            state shouldBe LifecycleState.FAILED
        }
    })
