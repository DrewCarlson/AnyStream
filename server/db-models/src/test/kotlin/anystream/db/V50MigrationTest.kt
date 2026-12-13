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
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V50MigrationTest :
    FunSpec({
        val db by bindTestDatabase()

        test("known titles stay in the search index, which follows their changes") {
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
            migrate("49")
            val old = DSL.using(dataSource, SQLDialect.SQLITE)

            fun add(
                id: String,
                title: String,
                parent: String? = null,
            ) = old.execute(
                "INSERT INTO metadata (id, parent_id, root_id, title, created_at, updated_at, media_kind, media_type) " +
                    "VALUES (?, ?, ?, ?, 0, 0, 'TV', 'TV_SHOW')",
                id,
                parent,
                parent,
                title,
            )

            fun search(word: String) =
                old
                    .fetch(
                        "SELECT s.id, m.id FROM searchable_content s JOIN metadata m ON m.rowid = s.rowid WHERE content MATCH ?",
                        word,
                    ).map { it.get(0, String::class.java) to it.get(1, String::class.java) }
            add("removed", "Alpha")
            add("show", "Bravo")
            add("episode", "Charlie", parent = "show")
            old.execute("DELETE FROM metadata WHERE id = 'removed'")
            migrate("50")

            search("alpha").shouldBeEmpty()
            search("bravo") shouldBe listOf("show" to "show")
            search("charlie") shouldBe listOf("episode" to "episode")
            old.execute("UPDATE metadata SET title = 'Delta' WHERE id = 'show'")
            search("bravo").shouldBeEmpty()
            search("delta") shouldBe listOf("show" to "show")
            add("new", "Echo")
            search("echo") shouldBe listOf("new" to "new")
            old.execute("DELETE FROM metadata WHERE id = 'show'")
            listOf("delta", "charlie").forEach { search(it).shouldBeEmpty() }
            connection.close()
        }

        test("the files of a title are found without reading the whole table") {
            listOf(
                "stream_encoding WHERE media_link_id = 'a'",
                "playback_state WHERE media_link_id = 'a'",
                "playback_state WHERE metadata_id = 'a'",
                "offline_playback WHERE media_link_id = 'a'",
                "reading_state WHERE metadata_id = 'a'",
            ).forEach { query ->
                val plan = db.fetch("EXPLAIN QUERY PLAN SELECT * FROM $query").getValues("detail", String::class.java)
                plan.shouldNotBeEmpty()
                plan.forEach { it shouldNotContain "SCAN" }
            }
        }
    })
