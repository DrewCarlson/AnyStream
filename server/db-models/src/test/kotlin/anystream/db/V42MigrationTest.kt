/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.models.MetadataId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V42MigrationTest :
    FunSpec({
        test("users follow the shows they watched from now on") {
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
            flyway("41").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            listOf("watcher", "other").forEach {
                db.execute(
                    "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) " +
                        "VALUES ('$it', '$it', '', '', '', 'INTERNAL')",
                )
            }
            listOf(
                listOf("show", null, "TV", "TV_SHOW"),
                listOf("episode-1", "show", "TV", "TV_EPISODE"),
                listOf("episode-2", "show", "TV", "TV_EPISODE"),
                listOf("movie", null, "MOVIE", "MOVIE"),
            ).forEach { (id, rootId, kind, type) ->
                db.execute(
                    "INSERT INTO metadata (id, root_id, media_kind, media_type, created_at, updated_at) " +
                        "VALUES (?, ?, ?, ?, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')",
                    id,
                    rootId,
                    kind,
                    type,
                )
            }
            listOf("episode-1", "episode-2", "movie").forEach {
                db.execute("INSERT INTO watched_media (user_id, metadata_id, watched_at) VALUES ('watcher', ?, '2026-01-01T00:00:00Z')", it)
            }

            flyway("latest").migrate()

            val newEpisodes = NewEpisodesDao(db)
            newEpisodes.isFollowing(UserId("watcher"), MetadataId("show")) shouldBe true
            newEpisodes.isFollowing(UserId("other"), MetadataId("show")) shouldBe false
            db.fetchValue("SELECT count(*) FROM show_follow WHERE since_at > strftime('%s', 'now') * 1000 - 60000") shouldBe 1
            ProblemReportDao(db).countOpen() shouldBe 0
            connection.close()
        }
    })
