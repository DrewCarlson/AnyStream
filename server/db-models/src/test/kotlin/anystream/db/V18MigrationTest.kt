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

class V18MigrationTest :
    FunSpec({
        test("sessions belong to the user in their data") {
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
            flyway("14").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            listOf("first", "second").forEach { id ->
                db.execute(
                    "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES (?, ?, '', '', '', 'INTERNAL')",
                    id,
                    id,
                )
            }

            fun data(userId: String) = """{"userId":"$userId","permissions":[],"sessionStarted":1}"""
            listOf(
                Triple("right", "first", data("first")),
                Triple("wrong", "first", data("second")),
                Triple("deleted", "first", data("deleted")),
                Triple("broken", "first", "{"),
            ).forEach { (id, userId, data) ->
                db.execute("INSERT INTO session (id, user_id, data) VALUES (?, ?, ?)", id, userId, data)
            }

            flyway("latest").migrate()

            db
                .fetch("SELECT id, user_id FROM session ORDER BY id")
                .map { it.get(0, String::class.java) to it.get(1, String::class.java) } shouldBe
                listOf("broken" to "first", "right" to "first", "wrong" to "second")
            connection.close()
        }
    })
