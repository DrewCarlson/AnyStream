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

class V30MigrationTest :
    FunSpec({
        test("nothing from before is locked or chosen, and the fields of shows have the names of those of movies") {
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
            flyway("29").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            listOf("movie" to "MOVIE", "show" to "TV").forEach { (id, kind) ->
                db.execute(
                    """
                    INSERT INTO metadata (id, title, media_kind, media_type, created_at, updated_at)
                    VALUES (?, ?, ?, ?, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')
                    """.trimIndent(),
                    id,
                    id,
                    kind,
                    if (kind == "TV") "TV_SHOW" else kind,
                )
            }
            listOf(
                "movie" to "title",
                "movie" to "release_date",
                "show" to "first_air_date",
                "show" to "certification",
            ).forEach { (id, field) ->
                db.execute("INSERT INTO metadata_field_source VALUES (?, ?, 'wire', 1, 1)", id, field)
            }
            db.execute(
                "INSERT INTO metadata_image (metadata_id, image_type, content_hash, source, fetched_at) VALUES ('movie', 'POSTER', 'hash', 'wire', 1)",
            )

            flyway("latest").migrate()

            db.fetch("SELECT metadata_id || '.' || field_name FROM metadata_field_source ORDER BY 1").map { it[0] } shouldBe
                listOf("movie.release_date", "movie.title", "show.content_rating", "show.release_date")
            db.fetch("SELECT DISTINCT locked, provider_value FROM metadata_field_source").map { it[0] to it[1] } shouldBe
                listOf(false to null)
            db.fetch("SELECT selected, local_path FROM metadata_image").map { it[0] to it[1] } shouldBe listOf(false to null)
            db.fetch("SELECT DISTINCT sort_title FROM metadata").map { it[0] } shouldBe listOf(null)
            connection.close()
        }
    })
