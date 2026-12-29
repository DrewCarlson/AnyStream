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

import anystream.json
import anystream.models.Permission
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource
import kotlin.time.Instant

class V83MigrationTest :
    FunSpec({
        test("invites from before stay for one account, with or without an end") {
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
            flyway("82").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute(
                "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES ('user', 'user', '', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 'INTERNAL')",
            )
            listOf("open" to null, "limited" to "2100-01-01T00:00:00Z").forEach { (secret, expiry) ->
                db.execute(
                    "INSERT INTO invite_code (secret, permissions, created_by_user_id, expires_at) VALUES (?, ?, 'user', ?)",
                    secret,
                    json.encodeToString(setOf<Permission>(Permission.Global)),
                    expiry,
                )
            }

            flyway("latest").migrate()

            val dao = InviteCodeDao(db)
            val userDao = UserDao(db)
            dao.fetchInviteCodes().map { it.secret } shouldBe listOf("open", "limited")
            val open = dao.fetchInviteCode("open").shouldNotBeNull()
            open.permissions shouldBe setOf(Permission.Global)
            open.createdByUserId shouldBe UserId("user")
            open.expiresAt.shouldBeNull()
            open.maxUses shouldBe 1
            open.useCount shouldBe 0
            open.name.shouldBeNull()
            dao.fetchInviteCode("limited").shouldNotBeNull().expiresAt shouldBe Instant.parse("2100-01-01T00:00:00Z")
            userDao.insertInvitedUser(createUserObject(1), open).shouldNotBeNull()
            userDao.insertInvitedUser(createUserObject(2), open).shouldBeNull()
            connection.close()
        }
    })
