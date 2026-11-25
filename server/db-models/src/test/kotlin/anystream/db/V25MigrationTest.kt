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

import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class V25MigrationTest :
    FunSpec({
        test("an existing database starts with an empty history") {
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
            flyway("24").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute(
                "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES ('user', 'user', '', '', '', 'INTERNAL')",
            )
            db.execute(
                "INSERT INTO metadata (id, media_kind, media_type, created_at, updated_at) VALUES ('movie', 'MOVIE', 'MOVIE', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')",
            )

            flyway("latest").migrate()

            val history = PlaybackHistoryDao(db)
            val user = UserId("user")
            history.find(user, ContentAccess.All, limit = 50).entries.shouldBeEmpty()
            val now = Clock.System.now()
            // Neither its file nor a title in old metadata is needed.
            val state =
                PlaybackState(PlaybackStateId("state"), MediaLinkId("gone"), MetadataId("movie"), user, 95.minutes, 100.minutes, now, now)
            history.insert(state, now, 90.minutes) shouldBe 1
            history
                .find(user, ContentAccess.All, limit = 50)
                .entries
                .single()
                .run { title to isComplete } shouldBe ("" to true)
            connection.close()
        }
    })
