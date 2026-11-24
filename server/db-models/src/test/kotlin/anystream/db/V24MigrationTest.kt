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
import anystream.models.MetadataId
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

class V24MigrationTest :
    FunSpec({
        test("users and invites from before see everything, and titles get the age of their rating") {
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
            flyway("23").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute(
                "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES ('user', 'user', '', '', '', 'INTERNAL')",
            )
            db.execute("INSERT INTO invite_code (secret, permissions, created_by_user_id) VALUES ('invite', '[]', 'user')")
            db.execute("INSERT INTO library (id, name, media_kind) VALUES ('library', '', 'MOVIE')")
            listOf("mature" to "R", "unrated" to "NR", "unknown" to null).forEach { (id, rating) ->
                db.execute(
                    "INSERT INTO metadata (id, title, media_kind, media_type, content_rating, created_at, updated_at) VALUES (?, '', 'MOVIE', 'MOVIE', ?, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')",
                    id,
                    rating,
                )
            }

            flyway("latest").migrate()

            val accessDao = UserAccessDao(db)
            val metadataDao = MetadataDao(db)
            val user = UserId("user")
            accessDao.findCommonAccess() shouldBe ContentAccess.All
            accessDao.findAccess(user, setOf(Permission.ViewCollection)) shouldBe ContentAccess.All
            InviteCodeDao(db)
                .fetchInviteCode("invite")
                .shouldNotBeNull()
                .access
                .shouldBeNull()
            repeat(2) {
                metadataDao.updateMinimumAges()
                listOf("mature", "unrated", "unknown").map { metadataDao.find(MetadataId(it))?.minAge } shouldBe listOf(17, null, null)
            }

            val access = ContentAccess(setOf(LibraryId("library")), maxAge = 12)
            accessDao.save(user, access) shouldBe true
            accessDao.fetchLimits(user) shouldBe access
            db.execute("DELETE FROM user")
            db.fetchCount(DSL.table("user_access")) + db.fetchCount(DSL.table("user_library")) shouldBe 0
            connection.close()
        }
    })
