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

private const val TIME = "2026-12-28T10:00:00Z"

class V94MigrationTest :
    FunSpec({
        test("titles with files are refreshed one after the other, and not later than before") {
            SQLiteConnectionPoolDataSource()
                .apply {
                    url = "jdbc:sqlite::memory:"
                    config = SQLiteConfig().apply { enforceForeignKeys(true) }
                }.connection
                .use { connection ->
                    val dataSource = SingleConnectionDataSource(connection)

                    fun migrate(target: String) =
                        Flyway
                            .configure()
                            .dataSource(dataSource)
                            .target(target)
                            .load()
                            .migrate()
                    migrate("93")
                    val db = DSL.using(dataSource, SQLDialect.SQLITE)
                    db.execute("INSERT INTO library (id, name, media_kind) VALUES ('movies', 'Movies', 'MOVIE')")
                    db.execute("INSERT INTO directory (id, library_id, file_path) VALUES ('folder', 'movies', '/movies')")
                    listOf("drama", "comedy", "early", "wanted").forEach { id ->
                        val refresh = if (id == "early") "5" else "NULL"
                        db.execute(
                            "INSERT INTO metadata (id, remote_id, media_kind, media_type, title, created_at, updated_at, " +
                                "next_refresh_at) VALUES ('$id', 'wire:movie:$id', 'MOVIE', 'MOVIE', '$id', '$TIME', '$TIME', $refresh)",
                        )
                    }
                    listOf("drama", "comedy", "early").forEach { id ->
                        db.execute(
                            "INSERT INTO media_link (id, metadata_id, root_metadata_id, directory_id, descriptor, media_kind, type, " +
                                "created_at, updated_at) VALUES ('$id', '$id', '$id', 'folder', 0, 'MOVIE', 'LOCAL', '$TIME', '$TIME')",
                        )
                    }
                    db.execute("INSERT INTO tag (id, name, type) VALUES ('genre', 'Comedy', 'GENRE')")
                    db.execute("INSERT INTO metadata_genre (metadata_id, genre_id) VALUES ('comedy', 'genre')")

                    migrate("94")

                    val due = db
                        .fetch("SELECT metadata_id, due_ms FROM metadata_refill ORDER BY due_ms")
                        .associate { it.get(0, String::class.java) to it.get(1, Long::class.java) }
                    due.keys.toList() shouldBe listOf("comedy", "drama", "early")
                    due.values.zipWithNext { first, second -> second - first } shouldBe listOf(20_000L, 20_000L)
                    db
                        .fetch("SELECT id, next_refresh_at FROM metadata")
                        .associate { it.get(0, String::class.java) to it.get(1, Long::class.javaObjectType) } shouldBe
                        due + mapOf("early" to 5L, "wanted" to null)
                }
        }
    })
