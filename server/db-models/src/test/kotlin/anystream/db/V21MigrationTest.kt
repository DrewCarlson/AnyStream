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
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V21MigrationTest :
    FunSpec({
        test("files with several episodes get all of them") {
            // Without foreign keys, only the ids matter.
            val connection = SQLiteConnectionPoolDataSource().apply { url = "jdbc:sqlite::memory:" }.connection
            val dataSource = SingleConnectionDataSource(connection)

            fun migrate(target: String) =
                Flyway
                    .configure()
                    .dataSource(dataSource)
                    .target(target)
                    .load()
                    .migrate()
            migrate("19")
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            ((1..12) + (100..101)).forEach { number ->
                db.execute(
                    """INSERT INTO metadata (id, root_id, parent_id, parent_index, "index", created_at, updated_at, media_kind, media_type)
                    VALUES (?, 'show', 'season', 1, ?, '', '', 'TV', 'TV_EPISODE')""",
                    "e$number",
                    number,
                )
            }

            fun addFile(
                path: String,
                episode: String = "e1",
                descriptor: Int = 0,
            ) = db.execute(
                """INSERT INTO media_link (id, metadata_id, directory_id, file_path, created_at, updated_at, media_kind, type, descriptor)
                VALUES (?, ?, 'directory', ?, '', '', 'TV', 'LOCAL', ?)""",
                path,
                episode,
                path,
                descriptor,
            )
            listOf(
                "/tv/Show/Show.S01E01-E03.mkv",
                "/tv/Show/Show S01E01-02 720p.mkv",
                "/tv/Show/Show 1x01-02.mkv",
                "C:\\tv\\Show.S01E01-E02.mkv",
                "/tv/Show S01E01-E02/Show.S01E01.mkv",
                "/tv/Show/Show.S01E01-1080p.mkv",
                "/tv/Show/Show.S01E01-10bit.mkv",
                "/tv/Show/Show.S01E01-E11.mkv",
                "/tv/Show/Show - S01E01-S01E02 - Title.mkv",
                "/tv/Show/Show.S01E01.S01E02.mkv",
                "/tv/Show/Show.S01E01.E02.720p.mkv",
                "/tv/Show/Show.S01E01-E02-E03.mkv",
                "/tv/Show/Show.S01E01-S01E02-S01E03.mkv",
                "/tv/Show/Show.S01E01-02-03-04.mkv",
                "/tv/Show/Show 1x01-02-03.mkv",
                "/tv/Show/Show 1x01-1x02.mkv",
                "/tv/Show/Show.S01E01-02-1080p.mkv",
                "/tv/Show/Show.S01E01.1080p.mkv",
                "/tv/Show/Show.S01E01-S02E02.mkv",
                "/tv/Show/P1 S01E01 S01E02.mkv",
                "/tv/Show/P2 - S01E01 - S01E02 - T.mkv",
                "/tv/Show/P3 S01E01 E02.mkv",
                "/tv/Show/P4 S01E01 & S01E02.mkv",
                "/tv/Show/P5 S01E01+E02.mkv",
                "/tv/Show/P6 1x01 - 1x02.mkv",
                "/tv/Show/P7 S01E01 E02 & E03 720p.mkv",
                "/tv/Show/N1 S01E01 02.mkv",
                "/tv/Show/N2 S01E01 - 02 - Title.mkv",
                "/tv/Show/N3 S01E01 S02E02.mkv",
                "/tv/Show/N4 S01E01 E1080.mkv",
                "/tv/Show/N5 S01E01 & 02.mkv",
            ).forEach(::addFile)
            addFile("/tv/Show/Show.S01E02-E01.mkv", episode = "e2")
            addFile("/tv/Show/Show.S01E100-E101.mkv", episode = "e100")
            // Matched by hand to another one.
            addFile("/tv/Other/Show.S01E01-E02.mkv", episode = "e5")
            addFile("/tv/Show/Show.S01E01-E03.srt", descriptor = 2)

            migrate("21")
            val episodes = db
                .fetch("SELECT media_link_id, metadata_id, position FROM media_link_episode ORDER BY position")
                .groupBy({ it.get("media_link_id") as String }) { it.get("metadata_id") to it.get("position") }
            episodes shouldBe mapOf(
                "/tv/Show/Show.S01E01-E03.mkv" to listOf("e2" to 1, "e3" to 2),
                "/tv/Show/Show S01E01-02 720p.mkv" to listOf("e2" to 1),
                "/tv/Show/Show 1x01-02.mkv" to listOf("e2" to 1),
                "C:\\tv\\Show.S01E01-E02.mkv" to listOf("e2" to 1),
                "/tv/Show/Show - S01E01-S01E02 - Title.mkv" to listOf("e2" to 1),
                "/tv/Show/Show.S01E01.S01E02.mkv" to listOf("e2" to 1),
                "/tv/Show/Show.S01E01.E02.720p.mkv" to listOf("e2" to 1),
                "/tv/Show/Show.S01E01-E02-E03.mkv" to listOf("e2" to 1, "e3" to 2),
                "/tv/Show/Show.S01E01-S01E02-S01E03.mkv" to listOf("e2" to 1, "e3" to 2),
                "/tv/Show/Show.S01E01-02-03-04.mkv" to listOf("e2" to 1, "e3" to 2, "e4" to 3),
                "/tv/Show/Show 1x01-02-03.mkv" to listOf("e2" to 1, "e3" to 2),
                "/tv/Show/Show 1x01-1x02.mkv" to listOf("e2" to 1),
                "/tv/Show/Show.S01E01-02-1080p.mkv" to listOf("e2" to 1),
                "/tv/Show/Show.S01E100-E101.mkv" to listOf("e101" to 1),
                "/tv/Show/P1 S01E01 S01E02.mkv" to listOf("e2" to 1),
                "/tv/Show/P2 - S01E01 - S01E02 - T.mkv" to listOf("e2" to 1),
                "/tv/Show/P3 S01E01 E02.mkv" to listOf("e2" to 1),
                "/tv/Show/P4 S01E01 & S01E02.mkv" to listOf("e2" to 1),
                "/tv/Show/P5 S01E01+E02.mkv" to listOf("e2" to 1),
                "/tv/Show/P6 1x01 - 1x02.mkv" to listOf("e2" to 1),
                "/tv/Show/P7 S01E01 E02 & E03 720p.mkv" to listOf("e2" to 1, "e3" to 2),
            )
            connection.close()
        }
    })
