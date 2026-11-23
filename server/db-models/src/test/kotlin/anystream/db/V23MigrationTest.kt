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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class V23MigrationTest :
    FunSpec({
        test("users, invites and sessions from before still work") {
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
            flyway("19").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute(
                "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES ('user', 'user', '', '', '', 'INTERNAL')",
            )
            db.execute("INSERT INTO invite_code (secret, permissions, created_by_user_id) VALUES ('invite', '[]', 'user')")
            db.execute(
                "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES ('admin', 'admin', '', '', '', 'OIDC')",
            )
            val global = """{"type":"anystream.models.Permission.Global"}"""
            db.execute("INSERT INTO user_permission (user_id, value) VALUES ('admin', ?)", global)
            listOf("user", "admin").forEach { creator ->
                db.execute(
                    "INSERT INTO invite_code (secret, permissions, created_by_user_id) VALUES (?, ?, ?)",
                    "invite of $creator",
                    "[$global]",
                    creator,
                )
            }
            listOf(
                "first" to """{"userId":"user","permissions":[],"sessionStarted":1700000000}""",
                "second" to """{"userId":"user","permissions":[]}""",
                "broken" to "{",
            ).forEach { (id, data) ->
                db.execute("INSERT INTO session (id, user_id, data) VALUES (?, 'user', ?)", id, data)
            }

            flyway("latest").migrate()

            db
                .fetch(
                    "SELECT disabled, permissions_managed, login_version, last_login_at FROM user WHERE id = 'user'",
                ).single()
                .intoList() shouldBe
                listOf(false, false, 0, null)
            // Who isn't an administrator any more could use their invite to become one again.
            db.fetch("SELECT secret, expires_at FROM invite_code ORDER BY secret").map { it.intoList() } shouldBe
                listOf(listOf("invite", null), listOf("invite of admin", null))
            val sessions = db.fetch("SELECT id, public_id, created_at, last_seen_at, device_name FROM session ORDER BY id")
            sessions.map { it.get(0, String::class.java) } shouldContainExactly listOf("first", "second")
            sessions.map { it.get(1, String::class.java) }.shouldBeUnique()
            sessions.map { Instant.parse(it.get(2, String::class.java)) }.let { (first, second) ->
                first shouldBe Instant.fromEpochSeconds(1_700_000_000)
                (Clock.System.now() - second < 1.minutes) shouldBe true
            }
            sessions.forEach { listOf(it.get(3), it.get(4)) shouldBe listOf(null, null) }

            db.execute("DELETE FROM user")
            db.fetch("SELECT id FROM session").size shouldBe 0
            connection.close()
        }
    })
