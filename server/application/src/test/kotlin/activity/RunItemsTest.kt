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
package anystream.activity

import anystream.db.ActivityHistoryDao
import anystream.db.LibraryDao
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.WorkTargetDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.integration.awaitValue
import anystream.library.jobs.JobProblem
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.TargetKind
import anystream.library.observability.ActivityQueries
import anystream.models.DirectoryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.Stage
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** With the real queue, whose jobs are gone as soon as their run is over. */
class RunItemsTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val jobs by bindForTest({ SqliteJobDao(db) })
        val history by bindForTest({ ActivityHistory(ActivityHistoryDao(db)) })
        val scope by bindForTest({ CoroutineScope(SupervisorJob() + Dispatchers.Default) }, { it.cancel() })

        fun now() = System.currentTimeMillis()

        fun createSource() =
            RunSource(
                jobDao = jobs,
                activityQueries = ActivityQueries(jobs, mockk(), LibraryDao(db)),
                runQueries = RunQueries(db, SettingsDao(db)),
                problemGroupActions = mockk(),
                history = history,
                targets = WorkTargetDao(db),
                scope = scope,
            )

        suspend fun enqueue(
            stage: Stage,
            targetKind: TargetKind,
            targetId: String,
            kind: MediaKind = MediaKind.MOVIE,
        ) = db.fetchOne("SELECT id FROM directory WHERE library_id = ?", library.libraryId(kind).value)!!.let { directory ->
            jobs.enqueue(
                NewJobRow(
                    stage = stage,
                    targetKind = targetKind,
                    targetId = targetId,
                    targetPath = "/$targetId",
                    libraryId = library.libraryId(kind),
                    directoryId = DirectoryId(directory.get(0, String::class.java)),
                    trigger = JobTrigger.AUTO,
                    nextAttemptAt = now(),
                ),
            )
        }

        test("a title that is refreshed quickly is named in the history, with its kind and library") {
            library.addShow("Northbound", mapOf(1 to 1))
            val source = createSource()
            val job = enqueue(Stage.REFRESH_METADATA, TargetKind.METADATA, "Northbound", MediaKind.TV)
            jobs.claim(Stage.REFRESH_METADATA, "test", now()).shouldNotBeNull()
            jobs.complete(job, now())
            val entry = awaitValue("an entry") { history.find().entries.singleOrNull() }
            entry.kind shouldBe ActivityKind.METADATA
            entry.done to entry.itemCount shouldBe (1 to 1)
            entry.item.shouldNotBeNull().run {
                title shouldBe "Northbound"
                mediaKind shouldBe MediaKind.TV
                libraryName shouldBe "TV"
                state shouldBe ActivityItemState.DONE
            }
            history.findItems(entry.id) shouldBe listOf(entry.item)
            // Nothing is left of it.
            source.findItems(METADATA_TASK) shouldBe null
        }

        test("a task tells what it works on, what has failed and what is done") {
            val source = createSource()
            listOf("done", "running", "broken").forEach { library.addMovie(it) }
            val ids = listOf("done", "broken", "running").associateWith { enqueue(Stage.REFRESH_METADATA, TargetKind.METADATA, it) }
            repeat(3) { jobs.claim(Stage.REFRESH_METADATA, "test", now()) }
            jobs.complete(ids.getValue("done"), now())
            jobs.fail(ids.getValue("broken"), "No answer", now(), terminal = true, problem = JobProblem(ProblemCode.INTERNAL, "No answer"))
            val items = awaitValue("all items") { source.findItems(METADATA_TASK)?.inOrder()?.takeIf { it.size == 3 } }
            items.map { it.title to it.state } shouldBe listOf(
                "running" to ActivityItemState.RUNNING,
                "broken" to ActivityItemState.FAILED,
                "done" to ActivityItemState.DONE,
            )
            items[1].run { problem to message } shouldBe (ProblemCode.INTERNAL to "No answer")
            items.map { it.libraryName }.distinct() shouldBe listOf("Movies")
            source.tasks.value
                .single()
                .currentItems
                .map { it.title } shouldBe listOf("running")
        }

        test("a scan tells about its files") {
            val source = createSource()
            val movie = library.addMovie("Dune")
            val file = db.fetchOne("SELECT id FROM media_link WHERE metadata_id = ?", movie.value)!!.get(0, String::class.java)
            val job = enqueue(Stage.ANALYZE, TargetKind.MEDIA_LINK, file)
            jobs.claim(Stage.ANALYZE, "test", now()).shouldNotBeNull()
            val task = scanTaskId(library.libraryId(MediaKind.MOVIE))
            awaitValue("a running file") { source.findItems(task)?.singleOrNull() }.run {
                title shouldBe "Dune"
                fileName shouldBe MediaLinkId(file).value
                state shouldBe ActivityItemState.RUNNING
            }
            jobs.complete(job, now())
            awaitValue("a finished file") { source.findItems(task)?.singleOrNull { it.state == ActivityItemState.DONE } }.title shouldBe
                "Dune"
        }

        test("a title that can't be loaded yet is known by the file that waits for it") {
            val file = library.addFile(library.addMovie("Dune", hasFile = false))
            db.execute("UPDATE media_link SET metadata_id = NULL, file_path = '/movies/Dune (2021).mkv'")
            val source = createSource()
            val title = enqueue(Stage.REFRESH_METADATA, TargetKind.METADATA, "wire:movie:1")
            val held = enqueue(Stage.IDENTIFY, TargetKind.MEDIA_LINK, file.value)
            db.execute("UPDATE job SET parent_job_id = ? WHERE id = ?", title.value, held.value)
            jobs.claim(Stage.REFRESH_METADATA, "test", now()).shouldNotBeNull()
            awaitValue("a running title") { source.findItems(METADATA_TASK)?.firstOrNull() }.run {
                this.title shouldBe "Dune (2021).mkv"
                libraryName shouldBe "Movies"
            }
            db.execute("UPDATE metadata SET remote_id = 'wire:movie:1' WHERE id = ?", MetadataId("Dune").value)
            jobs.targetLabels(jobs.runningJobs()).values.toList() shouldBe listOf("Dune")
        }
    })
