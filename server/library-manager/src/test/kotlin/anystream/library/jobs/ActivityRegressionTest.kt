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

import anystream.db.*
import anystream.db.pojos.toMediaLink
import anystream.db.tables.references.MEDIA_LINK
import anystream.library.observability.ActivityQueries
import anystream.models.*
import anystream.models.api.ItemVerbState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.io.path.createFile

class ActivityRegressionTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val fs by bindFileSystem()

        for (stage in Stage.entries) {
            test("cancellation includes root and descendants for $stage") {
                val dao = SqliteJobDao(db)
                val root = dao.enqueue(
                    testNewJobRow(
                        stage,
                        TargetKind.METADATA,
                        "root",
                        "/root",
                        0,
                    ),
                )
                val pending = dao.enqueue(
                    testNewJobRow(
                        Stage.FETCH_IMAGE,
                        TargetKind.METADATA,
                        "child",
                        "/root/child",
                        0,
                        rootJobId = root,
                    ),
                )
                val finished = dao.enqueue(
                    testNewJobRow(
                        Stage.ENRICH,
                        TargetKind.MEDIA_LINK,
                        "done",
                        "/root/done",
                        0,
                        rootJobId = root,
                    ),
                )
                dao.complete(finished, 10)
                dao.claim(stage, "worker", 20)!!.row.id shouldBe root
                ActivityQueries(dao, SqliteJobQueue(dao), LibraryDao(db)).cancelOperation(root) shouldBe 2
                dao.shouldCancel(root) shouldBe true
                dao.get(pending)!!.state shouldBe JobState.CANCELLED
                dao.get(finished)!!.state shouldBe JobState.DONE
            }
        }

        test("status filtering finds older matching operations before applying the page limit") {
            val dao = SqliteJobDao(db)
            val running = dao.enqueue(
                testNewJobRow(
                    Stage.REFRESH_METADATA,
                    TargetKind.METADATA,
                    "active",
                    "/active",
                    0,
                ),
            )
            repeat(7) { index ->
                val id = dao.enqueue(
                    testNewJobRow(
                        Stage.DISCOVER,
                        TargetKind.DIRECTORY,
                        "$index",
                        "/$index",
                        index + 1L,
                        directoryId = DirectoryId("folder-$index"),
                    ),
                )
                dao.complete(id, 100)
            }
            dao.listOperations(status = ScanState.Running, limit = 1).map { it.rootJobId } shouldContainExactly listOf(running)
            val first = dao.listOperations(status = ScanState.Completed, limit = 2)
            val second = dao.listOperations(status = ScanState.Completed, limit = 2, beforeJobId = first.last().rootJobId)
            (first + second).map { it.rootJobId }.distinct().size shouldBe 4
        }

        test("operation cursor follows timestamp order even when IDs and timestamps disagree") {
            val dao = SqliteJobDao(db)
            val newest = dao.enqueue(
                testNewJobRow(
                    Stage.DISCOVER,
                    TargetKind.DIRECTORY,
                    "a",
                    "/a",
                    300,
                ),
            )
            val oldest = dao.enqueue(
                testNewJobRow(
                    Stage.DISCOVER,
                    TargetKind.DIRECTORY,
                    "b",
                    "/b",
                    100,
                ),
            )
            val middle = dao.enqueue(
                testNewJobRow(
                    Stage.DISCOVER,
                    TargetKind.DIRECTORY,
                    "c",
                    "/c",
                    200,
                ),
            )
            dao.listOperations(limit = 1).single().rootJobId shouldBe newest
            dao.listOperations(limit = 1, beforeJobId = newest).single().rootJobId shouldBe middle
            dao.listOperations(limit = 1, beforeJobId = middle).single().rootJobId shouldBe oldest
        }

        test("folder progress belongs only to its active operation, even behind newer completed roots") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val dao = SqliteJobDao(db)
            val active = dao.enqueue(
                testNewJobRow(
                    Stage.DISCOVER,
                    TargetKind.DIRECTORY,
                    directory.id.value,
                    "/movies",
                    0,
                    library.id,
                    directory.id,
                ),
            )
            repeat(7) { index ->
                val old = dao.enqueue(
                    testNewJobRow(
                        Stage.DISCOVER,
                        TargetKind.DIRECTORY,
                        directory.id.value,
                        "/movies",
                        index + 1L,
                        library.id,
                        directory.id,
                    ),
                )
                dao.complete(old, 100)
            }
            val folder = ActivityQueries(dao, SqliteJobQueue(dao), libraries)
                .folderList()
                .flatMap { it.folders }
                .single()
            folder.activeOperation!!.rootJobId shouldBe active
            folder.activeOperation!!.totalDescendants shouldBe 1
            folder.rollup!!.totalJobs shouldBe 1
        }

        test("unmatched and broken categories exclude files being processed") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val links = MediaLinkDao(db)
            val dao = SqliteJobDao(db)
            val states = listOf(LifecycleState.SCANNED, LifecycleState.FAILED)
            val ids = states.mapIndexed { index, state ->
                val link = fs
                    .getPath("/status-$index.mkv")
                    .createFile()
                    .toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                links.insertLink(link)
                links.setLifecycleState(link.id, state)
                link.id
            }
            dao.listItems(verbState = ItemVerbState.UNMATCHED).map { it.mediaLinkId } shouldBe listOf(ids[0])
            dao.listItems(verbState = ItemVerbState.BROKEN).map { it.mediaLinkId } shouldBe listOf(ids[1])
            ids.forEach { id ->
                dao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, id.value, "/${id.value}", 0))
            }
            dao.listItems(verbState = ItemVerbState.UNMATCHED).size shouldBe 0
            dao.listItems(verbState = ItemVerbState.BROKEN).size shouldBe 0
            dao.listItems(verbState = ItemVerbState.ATTENTION).size shouldBe 0
            dao.listItems(verbState = ItemVerbState.IN_FLIGHT).size shouldBe 2
        }

        test("unmatched migration repairs only known no-match failures") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val links = MediaLinkDao(db)
            val errors = listOf(
                "no provider match for movie 'Unknown'",
                "ParserFailure(reason=no provider match for show 'Unknown')",
                "ProviderFailure(providerId=wire)",
                "File is corrupt",
            )
            val ids = errors.mapIndexed { index, error ->
                val link = fs
                    .getPath("/migration-$index.mkv")
                    .createFile()
                    .toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                links.insertLink(link)
                links.setLifecycleState(link.id, LifecycleState.FAILED, error)
                link.id
            }
            val migration = checkNotNull(javaClass.getResource("/db/migration/V7__Unmatched_files.sql")).readText()
            db.execute(migration)
            ids.map { links.getLifecycleState(it) } shouldBe listOf(
                LifecycleState.SCANNED,
                LifecycleState.SCANNED,
                LifecycleState.FAILED,
                LifecycleState.FAILED,
            )
        }

        test("item cursor retains timestamp ties and applies category and directory filters before paging") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val sibling = libraries.insertDirectory(null, library.id, "/movies-other")
            val links = MediaLinkDao(db)
            val expected = (0..3)
                .map { index ->
                    val link = fs
                        .getPath("/file-$index.mkv")
                        .createFile()
                        .toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                        .copy(filePath = "/movies/file-$index.mkv")
                    links.insertLink(link)
                    links.setLifecycleState(link.id, LifecycleState.FAILED)
                    link.id
                }.sortedByDescending { it.value }
            val other = fs
                .getPath("/other.mkv")
                .createFile()
                .toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, sibling.id)
                .copy(filePath = "/movies-other/file.mkv")
            links.insertLink(other)
            links.setLifecycleState(other.id, LifecycleState.FAILED)
            db.update(MEDIA_LINK).set(MEDIA_LINK.LIFECYCLE_UPDATED_AT, 123L).execute()
            val dao = SqliteJobDao(db)
            val first = dao.listItems(limit = 2, verbState = ItemVerbState.BROKEN, directoryId = directory.id)
            val second = dao.listItems(
                limit = 2,
                beforeUpdatedAt = 123,
                beforeMediaLinkId = first.last().mediaLinkId,
                verbState = ItemVerbState.BROKEN,
                directoryId = directory.id,
            )
            (first + second).map { it.mediaLinkId } shouldContainExactly expected
            dao.listItems(verbState = ItemVerbState.HEALTHY).size shouldBe 0
        }
    })
