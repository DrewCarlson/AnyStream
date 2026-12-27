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

import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.UserId
import anystream.models.api.StatsQuery
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource
import kotlin.time.Duration.Companion.minutes

class V78MigrationTest :
    FunSpec({
        test("the history that is there is kept and counts") {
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
            flyway("76").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            val time = "2026-01-01T00:00:00Z"
            listOf(
                "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES ('user', 'user', '', '', '', 'INTERNAL')",
                "INSERT INTO library (id, name, media_kind) VALUES ('library', 'Movies', 'MOVIE')",
                "INSERT INTO directory (id, library_id, file_path) VALUES ('directory', 'library', '/movies')",
                """
                INSERT INTO metadata (id, media_kind, media_type, title, runtime, created_at, updated_at)
                VALUES ('movie', 'MOVIE', 'MOVIE', 'Movie', 'PT1H40M', '$time', '$time'),
                       ('album', 'MUSIC', 'MUSIC_ALBUM', 'Album', NULL, '$time', '$time')
                """,
                """
                INSERT INTO metadata (id, media_kind, media_type, title, root_id, parent_id, created_at, updated_at)
                VALUES ('track', 'MUSIC', 'MUSIC_TRACK', 'Track', 'album', 'album', '$time', '$time')
                """,
                """
                INSERT INTO media_link (id, metadata_id, directory_id, file_path, descriptor, media_kind, type, created_at, updated_at)
                VALUES ('file', 'movie', 'directory', '/movies/movie.mkv', 'VIDEO', 'MOVIE', 'LOCAL', '$time', '$time')
                """,
                """
                INSERT INTO playback_history (user_id, media_link_id, metadata_id, title, started_at, watched_ms, is_complete)
                VALUES ('user', 'file', 'movie', 'Movie', '2024-05-01T20:00:00Z', 3600000, TRUE),
                       ('user', 'gone', 'gone', 'Gone', '2023-05-01T20:00:00.123456Z', 1800000, FALSE)
                """,
                "INSERT INTO music_listen (user_id, metadata_id, started_at, listened_ms) VALUES ('user', 'track', '2025-05-01T20:00:00Z', 180000)",
                """
                INSERT INTO imported_state (user_id, server_id, kind, metadata_id, changed_at)
                VALUES ('user', 'server', 'WATCHED', 'movie', '2020-05-01T20:00:00Z')
                """,
            ).forEach { db.execute(it) }

            flyway("latest").migrate()

            val dao = StatisticsDao(db, StorageDao(db))
            val own = StatsOwner.Own(UserId("user"), ContentAccess.All)
            val options = dao.fetchOptions(own, TimeZone.UTC)
            options.years shouldBe listOf(2025, 2024, 2023, 2020)
            options.libraries.map { it.id } shouldBe listOf(LibraryId("library"))
            options.devices.shouldBeEmpty()
            options.detailsSince shouldBe null
            options.importedUntil shouldBe LocalDate(2020, 5, 1)
            dao.fetchOverview(own, StatsQuery("UTC")).total.let { it.time to it.plays } shouldBe ((60 + 30 + 3 + 100).minutes to 4)
            dao
                .fetchPlayback(StatsQuery("UTC"))
                .methods
                .single()
                .method shouldBe null
            db.fetch("PRAGMA foreign_key_check").shouldBeEmpty()
            connection.close()
        }
    })
