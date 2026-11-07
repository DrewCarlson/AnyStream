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
package anystream.db

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V11MigrationTest :
    FunSpec({
        test("free-text file errors become problems and run summaries become columns") {
            val connection = SQLiteConnectionPoolDataSource()
                .apply {
                    url = "jdbc:sqlite::memory:"
                    config = SQLiteConfig().apply { enforceForeignKeys(true) }
                }.connection
            val dataSource = SingleConnectionDataSource(connection)

            fun migrate(target: String) =
                Flyway
                    .configure()
                    .dataSource(dataSource)
                    .target(target)
                    .load()
                    .migrate()
            migrate("10")
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute("INSERT INTO library (id, name, media_kind) VALUES ('lib', 'Movies', 'MOVIE')")
            db.execute("INSERT INTO directory (id, library_id, file_path) VALUES ('dir', 'lib', '/movies')")
            val links = mapOf(
                "unmatched" to ("SCANNED" to "No matching title found. Choose a match to continue."),
                "episode" to ("FAILED" to "Choose a season and episode for this file"),
                "broken" to ("FAILED" to "ProcessError"),
                "ready" to ("READY" to null),
            )
            links.forEach { (id, state) ->
                db.execute(
                    """INSERT INTO media_link (id, directory_id, created_at, updated_at, media_kind, type, file_path, descriptor,
                    lifecycle_state, lifecycle_error, lifecycle_updated_at)
                    VALUES (?, 'dir', '', '', 'MOVIE', 'LOCAL', ?, 0, ?, ?, 5)""",
                    id,
                    "/movies/$id.mkv",
                    state.first,
                    state.second,
                )
            }
            db.execute(
                """INSERT INTO library_run (id, library_id, directory_id, target_path, kind, trigger, started_at, completed_at,
                settled_at, state, summary) VALUES (1, 'lib', 'dir', '/movies', 'SCAN', 'MANUAL', 1, 2, 2, 'Partial', ?)""",
                """{"itemsAdded":3,"itemsFailed":1,"failedCount":2,"doneCount":7,"lastError":"boom",
                "perStageProgress":{"IDENTIFY":{"total":4,"done":4,"running":0}}}""",
            )

            migrate("11")

            db
                .fetch("SELECT media_link_id, code, stage FROM media_link_problem ORDER BY media_link_id")
                .map { Triple(it.get(0, String::class.java), it.get(1, String::class.java), it.get(2, String::class.java)) } shouldBe
                listOf(
                    Triple("broken", "INTERNAL", "IDENTIFY"),
                    Triple("episode", "NEEDS_EPISODE", "IDENTIFY"),
                    Triple("unmatched", "NO_MATCH", "IDENTIFY"),
                )
            val run = db.fetchOne("SELECT cause, added, issues, jobs_failed, jobs_done, last_problem_message FROM library_run")!!
            run.get("cause", String::class.java) shouldBe "USER"
            run.get("added", Int::class.java) shouldBe 3
            run.get("issues", Int::class.java) shouldBe 1
            run.get("jobs_failed", Int::class.java) shouldBe 2
            run.get("jobs_done", Int::class.java) shouldBe 7
            run.get("last_problem_message", String::class.java) shouldBe "boom"
            db.fetchOne("SELECT total, finished FROM library_run_stage WHERE stage = 'IDENTIFY'")!!.let {
                it.get(0, Int::class.java) shouldBe 4
                it.get(1, Int::class.java) shouldBe 4
            }
            connection.close()
        }
    })
