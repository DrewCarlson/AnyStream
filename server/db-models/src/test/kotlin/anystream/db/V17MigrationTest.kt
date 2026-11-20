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

class V17MigrationTest :
    FunSpec({
        test("positions belong to the title their file was matched to since") {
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
            migrate("16")
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            mapOf("matched" to "right", "unmatched" to null).forEach { (link, title) ->
                db.execute(
                    """INSERT INTO media_link (id, metadata_id, directory_id, created_at, updated_at, media_kind, type, descriptor)
                    VALUES (?, ?, 'directory', '', '', 'MOVIE', 'LOCAL', 0)""",
                    link,
                    title,
                )
                db.execute(
                    """INSERT INTO playback_state (id, media_link_id, metadata_id, user_id, position, runtime, created_at, updated_at)
                    VALUES (?, ?, 'wrong', 'user', '', '', '', '')""",
                    link,
                    link,
                )
            }

            migrate("17")
            db.fetch("SELECT id, metadata_id FROM playback_state").intoMap("id", "metadata_id") shouldBe
                mapOf("matched" to "right", "unmatched" to "wrong")
            connection.close()
        }
    })
