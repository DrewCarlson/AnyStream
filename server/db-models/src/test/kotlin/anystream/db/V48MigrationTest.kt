/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V48MigrationTest :
    FunSpec({
        listOf(true, false).forEach { hasLibraries ->
            test("a server ${if (hasLibraries) "with" else "without"} libraries is updated") {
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
                flyway("47").migrate()
                val db = DSL.using(dataSource, SQLDialect.SQLITE)
                if (hasLibraries) db.execute("INSERT INTO library (id, media_kind, name) VALUES ('movies', 'MOVIE', 'Films')")
                flyway("48").migrate()

                val libraries = db.fetch("SELECT media_kind FROM library ORDER BY rowid").map { it[0] }
                if (hasLibraries) {
                    libraries shouldBe listOf("MOVIE", "BOOK")
                } else {
                    // They are created together when the server starts.
                    libraries.shouldBeEmpty()
                }
                connection.close()
            }
        }
    })
