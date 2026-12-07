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

class V44MigrationTest :
    FunSpec({
        test("no library writes NFO files at first, and what files say goes away with their title") {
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
            flyway("43").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute("INSERT INTO library (id, media_kind, name) VALUES ('library', 'MOVIE', 'Movies')")
            db.execute(
                """
                INSERT INTO metadata (id, title, media_kind, media_type, created_at, updated_at)
                VALUES ('movie', 'Movie', 'MOVIE', 'MOVIE', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')
                """.trimIndent(),
            )

            flyway("latest").migrate()

            fun count(table: String): Int = db.fetchCount(DSL.table(table))
            count("library_nfo") shouldBe 0
            db.execute("INSERT INTO library_nfo VALUES ('library')")
            db.execute("INSERT INTO metadata_nfo VALUES ('movie', '/movies/a.nfo', 1, 1, '{}')")
            db.execute("DELETE FROM metadata")
            db.execute("DELETE FROM library")
            count("library_nfo") to count("metadata_nfo") shouldBe (0 to 0)
            connection.close()
        }
    })
