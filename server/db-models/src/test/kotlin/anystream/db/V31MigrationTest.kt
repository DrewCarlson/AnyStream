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

import anystream.models.UserId
import anystream.models.UserStreamLimits
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V31MigrationTest :
    FunSpec({
        test("users from before have no limits, and limits are deleted with their user") {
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
            flyway("30").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            listOf("user", "other").forEach {
                db.execute(
                    "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES ('$it', '$it', '', '', '', 'INTERNAL')",
                )
            }

            flyway("latest").migrate()

            val limitsDao = UserLimitsDao(db)
            val user = UserId("user")
            limitsDao.fetch(user) shouldBe UserStreamLimits()
            limitsDao.fetchAll() shouldBe emptyMap()
            SettingsDao(db).findAll().single { it.key == "streaming.remote_max_mbps" }.value shouldBe "0"

            val limits = UserStreamLimits(maxStreams = 2, maxBitrate = 8_000_000, allowsEncoding = false)
            limitsDao.save(user, UserStreamLimits(maxStreams = 1)) shouldBe true
            limitsDao.save(user, limits) shouldBe true
            limitsDao.save(UserId("missing"), limits) shouldBe false
            limitsDao.fetchAll() shouldBe mapOf(user to limits)
            limitsDao.save(user, UserStreamLimits()) shouldBe true
            limitsDao.fetchAll() shouldBe emptyMap()

            limitsDao.save(user, limits)
            db.execute("DELETE FROM user WHERE id = 'user'")
            limitsDao.fetchAll() shouldBe emptyMap()
            connection.close()
        }
    })
