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
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.library.jobs.testNewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.media.analyzer.MediaFileAnalyzer
import anystream.models.Descriptor
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.time.Duration

/**
 * The Analyzer worker delegates to [MediaFileAnalyzer]. Real `FFprobe` work
 * is gated by `VIDEO_EXTENSIONS.contains(<ext>)`; using a non-video file
 * extension means the analyzer short-circuits with `ErrorNothingToImport`
 * (which the worker treats as success: there is simply no stream data to
 * import) and the lifecycle still advances to `ANALYZED`. This keeps the
 * test free of FFmpeg dependencies.
 */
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
    })
