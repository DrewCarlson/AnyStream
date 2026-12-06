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
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V41MigrationTest :
    FunSpec({
        test("users from before only need their password, and codes are deleted with their user") {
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
            flyway("40").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute(
                "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES ('user', 'user', '', '', '', 'INTERNAL')",
            )

            flyway("latest").migrate()

            val dao = TwoStepDao(db)
            val user = UserId("user")
            dao.fetchSecret(user) shouldBe null
            dao.fetchUserIds() shouldBe emptySet()
            dao.replaceRecoveryCodes(user, listOf("a")) shouldBe false

            dao.enable(user, "secret", 10, listOf("a", "b")) shouldBe true
            dao.enable(user, "other", 20, listOf("c")) shouldBe false
            dao.fetchSecret(user) shouldBe "secret"
            dao.fetchUserIds() shouldBe setOf(user)
            dao.countRecoveryCodes(user) shouldBe 2

            dao.useStep(user, "secret", 10) shouldBe false
            dao.useStep(user, "other", 11) shouldBe false
            dao.useStep(user, "secret", 11) shouldBe true
            dao.useStep(user, "secret", 11) shouldBe false
            dao.useRecoveryCode(user, "a") shouldBe true
            dao.useRecoveryCode(user, "a") shouldBe false
            dao.useRecoveryCode(UserId("other"), "b") shouldBe false

            db.execute("DELETE FROM user")
            dao.fetchUserIds() shouldBe emptySet()
            dao.countRecoveryCodes(user) shouldBe 0
            connection.close()
        }
    })
