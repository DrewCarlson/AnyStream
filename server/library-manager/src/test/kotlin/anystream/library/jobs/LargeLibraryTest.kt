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

import anystream.db.TestLibrary
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.JOB
import anystream.db.tables.references.LIBRARY_RUN_ITEM
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.Query
import org.jooq.impl.DSL
import java.util.concurrent.CopyOnWriteArrayList

/** What is done for a whole library may not need statements for each of its files. */
class LargeLibraryTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val queries = CopyOnWriteArrayList<Query>()
        val listener = object : ExecuteListener {
            override fun executeStart(ctx: ExecuteContext) {
                ctx.query()?.let(queries::add)
            }
        }
        val dao by bindForTest({ SqliteJobDao(DSL.using(db.configuration().derive(listener))) })

        suspend fun addFiles(count: Int): List<MediaLinkId> {
            library.addMovie("movie", hasFile = false)
            return (1..count).map { library.addFile(MetadataId("movie")) }
        }

        suspend fun startScan() = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", 0))

        test("the files of a scan are recorded together") {
            val files = addFiles(1100)
            val (known, new) = files.chunked(600)
            val scan = startScan()
            queries.clear()
            dao.recordScanFiles(scan, before = known, current = known.drop(10) + new)
            queries.size shouldBeLessThan 40
            dao.operationSummary(scan).shouldNotBeNull().run {
                filesTotal shouldBe 1100
                filesProcessed shouldBe 600
                itemsSkipped shouldBe 590
                itemsRemoved shouldBe 10
                state shouldBe ScanState.Running
            }
            dao.complete(scan, 1)
            dao.operationSummary(scan).shouldNotBeNull().filesProcessed shouldBe 1100
            db.fetchCount(LIBRARY_RUN_ITEM) shouldBe 0
            db.fetchCount(JOB) shouldBe 0
        }

        test("a scan with many waiting jobs is cancelled at once, with what waits for them in other runs") {
            val files = addFiles(200)
            val scan = startScan()
            dao.claim(Stage.DISCOVER, "worker", 1).shouldNotBeNull()
            val jobs = files.map { file ->
                dao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, file.value, "/movies/$file", 0, rootJobId = scan))
            }
            val waiting = dao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, "other", "/other", 0, parentJobId = jobs[0]))
            queries.clear()
            dao.cancelRun(scan, 2) shouldBe 201
            queries.size shouldBeLessThan 100
            dao.operationSummary(scan).shouldNotBeNull().run {
                cancelledCount shouldBe 200
                runningCount shouldBe 1
                filesProcessed shouldBe 200
            }
            dao.operationSummary(waiting).shouldNotBeNull().state shouldBe ScanState.Failed
            dao.shouldCancel(scan) shouldBe true
            dao.complete(scan, 3)
            db.fetchCount(JOB) shouldBe 0
        }

        test("the next job is found with an index") {
            startScan()
            queries.clear()
            dao.claim(Stage.IDENTIFY, "worker", 1) shouldBe null
            val plans = queries
                .filter { "job" in it.sql && it.sql.startsWith("select") }
                .flatMap { db.fetch("EXPLAIN QUERY PLAN " + db.renderInlined(it)).getValues("detail", String::class.java) }
                .filter { "idx_job_claim" in it || " job " in it }
            plans.shouldNotBeEmpty()
            plans.first() shouldContain "idx_job_claim"
        }
    })
