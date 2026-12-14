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

class V52MigrationTest :
    FunSpec({
        test("lists from before are for videos and keep their titles") {
            val connection = SQLiteConnectionPoolDataSource()
                .apply {
                    url = "jdbc:sqlite::memory:"
                    config = SQLiteConfig().apply { enforceForeignKeys(true) }
                }.connection
            val dataSource = SingleConnectionDataSource(connection)

            fun flyway(target: String) =
                Flyway
                    .configure()
                    .dataSource(dataSource)
                    .target(target)
                    .load()
            flyway("50").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute(
                """
                INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source)
                VALUES ('user', 'user', '', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 'INTERNAL')
                """.trimIndent(),
            )
            db.execute(
                """
                INSERT INTO metadata (id, title, media_kind, media_type, created_at, updated_at)
                VALUES ('movie', 'Movie', 'MOVIE', 'MOVIE', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')
                """.trimIndent(),
            )
            db.execute("INSERT INTO user_list (id, user_id, name, created_at) VALUES ('list', 'user', 'List', '2026-01-01T00:00:00Z')")
            db.execute("INSERT INTO user_list (id, user_id, created_at) VALUES ('watchlist', 'user', '2026-01-01T00:00:00Z')")
            db.execute("INSERT INTO user_list_item (list_id, metadata_id, position) VALUES ('list', 'movie', 1)")

            flyway("52").migrate()

            db.fetch("SELECT id, kind FROM user_list ORDER BY id").map { it.intoList() } shouldBe
                listOf(listOf("list", "VIDEO"), listOf("watchlist", "VIDEO"))
            db.fetchCount(DSL.table("user_list_item")) shouldBe 1
            connection.close()
        }
    })
