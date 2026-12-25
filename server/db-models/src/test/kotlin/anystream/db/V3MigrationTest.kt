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
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.slf4j.LoggerFactory
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V3MigrationTest :
    FunSpec({
        test("a database of the first version keeps its titles, their ids and what belongs to them") {
            val connection = SQLiteConnectionPoolDataSource()
                .apply {
                    url = "jdbc:sqlite::memory:"
                    config = SQLiteConfig().apply { enforceForeignKeys(true) }
                }.connection
            val dataSource = SingleConnectionDataSource(connection)
            Flyway
                .configure()
                .dataSource(dataSource)
                .target("1")
                .load()
                .migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            val time = "2026-04-12T07:52:38Z"

            fun title(
                id: String,
                type: String,
                tmdbId: Int?,
                rootId: String? = null,
                parentId: String? = null,
                parentIndex: Int? = null,
                index: Int? = null,
            ) = db.execute(
                """INSERT INTO metadata (id, media_type, tmdb_id, root_id, parent_id, parent_index, "index", title, overview,
                created_at, updated_at, media_kind) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'About it', ?, ?, 'MOVIE')""",
                id,
                type,
                tmdbId,
                rootId,
                parentId,
                parentIndex,
                index,
                "Title of $id",
                time,
                time,
            )
            title("movie", "MOVIE", 77)
            title("same", "MOVIE", 77)
            title("unknown", "MOVIE", null)
            title("show", "TV_SHOW", 1930)
            title("season", "TV_SEASON", 5593, rootId = "show", parentId = "show", index = 1)
            title("episode", "TV_EPISODE", 130427, rootId = "show", parentId = "season", parentIndex = 1, index = 4)
            db.execute(
                """INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source)
                VALUES ('user', 'user', 'User', ?, ?, 'INTERNAL')""",
                time,
                time,
            )
            db.execute("INSERT INTO library (id, media_kind, name) VALUES ('lib', 'TV', 'TV')")
            db.execute("INSERT INTO directory (id, library_id, file_path) VALUES ('dir', 'lib', '/tv')")
            db.execute(
                """INSERT INTO media_link (id, metadata_id, root_metadata_id, directory_id, created_at, updated_at, media_kind,
                type, file_path, descriptor) VALUES ('file', 'episode', 'show', 'dir', ?, ?, 'TV', 'LOCAL', '/tv/1.mkv', 0)""",
                time,
                time,
            )
            db.execute(
                """INSERT INTO playback_state (id, media_link_id, metadata_id, user_id, position, runtime, created_at, updated_at)
                VALUES ('state', 'file', 'episode', 'user', 'PT1M', 'PT25M', ?, ?)""",
                time,
                time,
            )
            db.execute("INSERT INTO tag (id, name, type) VALUES ('genre', 'Comedy', 'GENRE')")
            db.execute("INSERT INTO metadata_genre (metadata_id, genre_id) VALUES ('show', 'genre')")

            runMigrations(dataSource, LoggerFactory.getLogger("test")) shouldBe true

            fun rows(query: String) = db.fetch(query).map { row -> row.intoArray().toList() }
            rows("SELECT id, remote_id, parent_id, root_id FROM metadata ORDER BY rowid") shouldContainExactly listOf(
                listOf("movie", "wire:movie:77", null, null),
                listOf("same", null, null, null),
                listOf("unknown", null, null, null),
                listOf("show", "wire:tv:1930", null, null),
                listOf("season", "wire:tv:1930-1", "show", "show"),
                listOf("episode", "wire:tv:1930-1-4", "season", "show"),
            )
            rows("SELECT metadata_id, root_metadata_id FROM media_link") shouldContainExactly listOf(listOf("episode", "show"))
            rows("SELECT metadata_id FROM playback_state") shouldContainExactly listOf(listOf("episode"))
            rows("SELECT metadata_id FROM metadata_genre") shouldContainExactly listOf(listOf("show"))
            rows("PRAGMA foreign_key_check").shouldBeEmpty()
            rows("PRAGMA integrity_check") shouldBe listOf(listOf("ok"))
        }

        test("ids of the provider are still replaced") {
            val connection = SQLiteConnectionPoolDataSource().apply { url = "jdbc:sqlite::memory:" }.connection
            val dataSource = SingleConnectionDataSource(connection)
            Flyway
                .configure()
                .dataSource(dataSource)
                .target("2")
                .load()
                .migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute(
                """INSERT INTO metadata (id, title, media_type, created_at, updated_at, media_kind)
                VALUES ('wire:movie:77', 'Movie', 'MOVIE', '2026-04-12T07:52:38Z', '2026-04-12T07:52:38Z', 'MOVIE')""",
            )

            runMigrations(dataSource, LoggerFactory.getLogger("test")) shouldBe true

            val row = db.fetchOne("SELECT remote_id, length(id) FROM metadata")!!
            row.get(0, String::class.java) shouldBe "wire:movie:77"
            row.get(1, Int::class.java) shouldBe 24
        }
    })
