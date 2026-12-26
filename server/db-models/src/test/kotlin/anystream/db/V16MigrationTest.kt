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
import io.kotest.matchers.comparables.shouldBeBetween
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V16MigrationTest :
    FunSpec({
        test("existing titles are refreshed one after the other and found by their original name") {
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
            migrate("14")
            val db = DSL.using(dataSource, SQLDialect.SQLITE)

            fun insert(
                id: String,
                type: String,
                createdAt: String,
                parentId: String? = null,
            ) = db.execute(
                """INSERT INTO metadata (id, parent_id, root_id, remote_id, title, created_at, updated_at, media_kind, media_type, next_refresh_at)
                VALUES (?, ?, ?, ?, ?, ?, '', 'TV', ?, 5)""",
                id,
                parentId,
                parentId,
                "wire:$id",
                "Title $id",
                createdAt,
                type,
            )
            insert("old", "MOVIE", "2020")
            insert("new", "TV_SHOW", "2025")
            insert("season", "TV_SEASON", "2025", parentId = "new")

            val start = System.currentTimeMillis()
            migrate("16")

            fun nextRefresh(id: String) = db.fetchValue("SELECT next_refresh_at FROM metadata WHERE id = ?", id).toString().toLong()
            nextRefresh("new").shouldBeBetween(start + 19_000, start + 60_000)
            nextRefresh("old") shouldBe nextRefresh("new") + 20_000
            nextRefresh("season") shouldBe 5

            fun found(query: String) =
                db.fetch("SELECT id FROM searchable_content WHERE content MATCH ?", query).map { it.get(0, String::class.java) }
            db.execute("UPDATE metadata SET original_title = 'Vieux' WHERE id = 'old'")
            found("vieux") shouldBe listOf("old")
            found("title old") shouldBe listOf("old")
            db.execute("UPDATE metadata SET title = 'Renamed', original_title = 'Renamed' WHERE id = 'old'")
            found("vieux") shouldBe emptyList()
            found("renamed") shouldBe listOf("old")
        }
    })
