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
package anystream.library.jobs

import anystream.commands.CommandAcceptance
import anystream.commands.LibraryCommand
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.TestLibrary
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.CommandCoordinator
import anystream.library.NoOpPolicyResolver
import anystream.models.MediaKind
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.time.Duration

/**
 * Coverage for the unified-operation queries that replace the old
 * scan-only history. Operations of any kind (scan / refresh-meta /
 * refetch-images) flow through the same shape and the same row.
 */
class OperationQueriesTest :
    FunSpec({
        val testTimeout = Duration.parse("10s")

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val fs by bindFileSystem()

        fun coordinator() =
            CommandCoordinator(
                jobDao = SqliteJobDao(db),
                policyResolver = NoOpPolicyResolver(),
                scopeResolver = DaoJobScopeResolver(libraryDao, mediaLinkDao, metadataDao, WantedTitleDao(db)),
            )

        suspend fun seedLibraryAndRoot(): Pair<anystream.models.LibraryId, String> {
            libraryDao.insertDefaultLibraries().shouldBeTrue()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
            return library.id to rootPath
        }

        test("live activity includes concurrent nested operations and unfinished artwork but excludes settled runs") {
            val (libraryId, rootPath) = seedLibraryAndRoot()
            val root = libraryDao.insertDirectory(null, libraryId, rootPath)
            val nested = libraryDao.insertDirectory(root.id, libraryId, "$rootPath/nested")
            val dao = SqliteJobDao(db)
            val queries = anystream.library.observability.ActivityQueries(dao, SqliteJobQueue(dao), libraryDao)

            suspend fun enqueue(
                stage: anystream.models.Stage,
                parent: anystream.commands.JobId? = null,
            ) = dao.enqueue(
                testNewJobRow(
                    stage,
                    TargetKind.DIRECTORY,
                    nested.id.value,
                    "$rootPath/nested",
                    0,
                    libraryId,
                    nested.id,
                    parentJobId = parent,
                    rootJobId = parent,
                ),
            )
            val scan = enqueue(anystream.models.Stage.DISCOVER)
            val images = enqueue(anystream.models.Stage.FETCH_IMAGE, scan)
            val refresh = enqueue(anystream.models.Stage.REFRESH_METADATA)
            queries.activeOperations().map { it.rootJobId }.toSet() shouldBe setOf(scan, refresh)
            dao.complete(scan, System.currentTimeMillis())
            dao.operationSummary(scan)!!.state shouldBe ScanState.Completed
            queries.activeOperations().map { it.rootJobId }.toSet() shouldBe setOf(scan, refresh)
            dao.complete(images, System.currentTimeMillis())
            queries.activeOperations().map { it.rootJobId } shouldBe listOf(refresh)
            dao.complete(refresh, System.currentTimeMillis())
            queries.activeOperations() shouldBe emptyList()
            listOf(scan, images, refresh).mapNotNull { dao.get(it) } shouldBe emptyList()
        }

        test("listOperations returns scan roots with their kind and trigger")
            .config(timeout = testTimeout) {
                val (libraryId, rootPath) = seedLibraryAndRoot()

                // Two manual scans on the same library to verify ordering and shape.
                val first = coordinator().submit(
                    LibraryCommand.AddLibraryRoot(libraryId, rootPath),
                    trigger = JobTrigger.MANUAL,
                )
                first.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                val second = coordinator().submit(
                    LibraryCommand.RescanDirectory(libraryDao.fetchLibraryRootDirectories(libraryId).single().id),
                    trigger = JobTrigger.AUTO,
                )
                second.shouldBeInstanceOf<CommandAcceptance.Accepted>()

                val ops = SqliteJobDao(db).listOperations()

                ops shouldHaveSize 2
                // Newest-first by created_at desc, id desc.
                ops.first().rootJobId.value shouldBe second.jobId.value
                ops.first().kind shouldBe OperationKind.SCAN
                ops.first().trigger shouldBe JobTrigger.AUTO
                ops.last().rootJobId.value shouldBe first.jobId.value
                ops.last().trigger shouldBe JobTrigger.MANUAL
            }

        test("listOperations filters by kind via stage mapping")
            .config(timeout = testTimeout) {
                val (libraryId, rootPath) = seedLibraryAndRoot()

                coordinator().submit(LibraryCommand.AddLibraryRoot(libraryId, rootPath))

                val scans = SqliteJobDao(db).listOperations(kind = OperationKind.SCAN)
                scans shouldHaveSize 1
                scans.single().kind shouldBe OperationKind.SCAN

                val refreshes = SqliteJobDao(db).listOperations(kind = OperationKind.REFRESH_METADATA)
                refreshes shouldHaveSize 0
            }

        test("a refresh that fetches the images again is listed as one of images")
            .config(timeout = testTimeout) {
                val titles = TestLibrary(db)
                val images = coordinator().submit(LibraryCommand.RefetchImages(MetadataTarget.Movie(titles.addMovie("first"))))
                val refresh = coordinator().submit(
                    LibraryCommand.RefreshMetadata(MetadataTarget.Movie(titles.addMovie("second")), RefreshDepth.SELF_ONLY),
                )
                images.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                refresh.shouldBeInstanceOf<CommandAcceptance.Accepted>()

                val dao = SqliteJobDao(db)
                dao.listOperations(kind = OperationKind.REFETCH_IMAGES).map { it.rootJobId } shouldBe listOf(images.jobId)
                dao.listOperations(kind = OperationKind.REFRESH_METADATA).map { it.rootJobId } shouldBe listOf(refresh.jobId)
            }

        test("listOperations filters by library and directory scope")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val movie = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val tv = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
                val moviePath = fs.getPath("/movies").createDirectory().absolutePathString()
                val tvPath = fs.getPath("/tv").createDirectory().absolutePathString()

                val movieOp = coordinator().submit(LibraryCommand.AddLibraryRoot(movie.id, moviePath))
                val tvOp = coordinator().submit(LibraryCommand.AddLibraryRoot(tv.id, tvPath))
                movieOp.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                tvOp.shouldBeInstanceOf<CommandAcceptance.Accepted>()

                val byMovie = SqliteJobDao(db).listOperations(libraryId = movie.id)
                byMovie.map { it.rootJobId.value } shouldContainExactly listOf(movieOp.jobId.value)

                val byTv = SqliteJobDao(db).listOperations(libraryId = tv.id)
                byTv.map { it.rootJobId.value } shouldContainExactly listOf(tvOp.jobId.value)
            }

        test("operationSummary surfaces kind and trigger")
            .config(timeout = testTimeout) {
                val (libraryId, rootPath) = seedLibraryAndRoot()

                val acceptance = coordinator().submit(
                    LibraryCommand.AddLibraryRoot(libraryId, rootPath),
                    trigger = JobTrigger.MANUAL,
                )
                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()

                val summary = SqliteJobDao(db).operationSummary(acceptance.jobId)
                summary!!.kind shouldBe OperationKind.SCAN
                summary.trigger shouldBe JobTrigger.MANUAL
            }
    })
