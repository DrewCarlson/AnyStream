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
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V47MigrationTest :
    FunSpec({
        /** Returns the kinds of the libraries and the states of the files afterwards. */
        fun migrate(kinds: List<String>): Pair<List<String>, Map<String, String>> {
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
            flyway("46").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            kinds.forEach { kind ->
                db.execute("INSERT INTO library (id, name, media_kind) VALUES (?, ?, ?)", kind, kind, kind)
                db.execute("INSERT INTO directory (id, library_id, file_path) VALUES (?, ?, ?)", kind, kind, "/$kind")
                db.execute(
                    """INSERT INTO media_link (id, directory_id, created_at, updated_at, media_kind, type, file_path, descriptor,
                    lifecycle_state)
                    VALUES (?, ?, '', '', ?, 'LOCAL', ?, 'AUDIO', 'FAILED')""",
                    kind,
                    kind,
                    kind,
                    "/$kind/a.mp3",
                )
            }

            flyway("47").migrate()

            val libraries = db.fetch("SELECT media_kind FROM library").map { it.get(0, String::class.java) }
            val states = db
                .fetch("SELECT id, lifecycle_state FROM media_link")
                .associate { it.get(0, String::class.java) to it.get(1, String::class.java) }
            connection.close()
            return libraries to states
        }

        test("a server with libraries gets one for audiobooks, whose files are read again") {
            val (added, states) = migrate(listOf("MOVIE", "MUSIC"))
            added shouldContainExactlyInAnyOrder listOf("MOVIE", "MUSIC", "AUDIOBOOK")
            states shouldBe mapOf("MOVIE" to "FAILED", "MUSIC" to "FAILED")

            val (kept, newStates) = migrate(listOf("MUSIC", "AUDIOBOOK"))
            kept shouldContainExactlyInAnyOrder listOf("MUSIC", "AUDIOBOOK")
            newStates shouldBe mapOf("MUSIC" to "FAILED", "AUDIOBOOK" to "NEW")
        }

        test("a new server creates its libraries later") {
            migrate(emptyList()).first shouldBe emptyList()
        }
    })
