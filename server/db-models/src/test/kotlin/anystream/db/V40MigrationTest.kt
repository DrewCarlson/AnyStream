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

import anystream.models.MediaLinkId
import anystream.models.VideoQuality
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V40MigrationTest :
    FunSpec({
        test("nothing is prepared after an update, and versions are deleted with their file") {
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
            flyway("39").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute("INSERT INTO library (id, name, media_kind) VALUES ('library', 'Movies', 'MOVIE')")
            db.execute("INSERT INTO directory (id, library_id, file_path) VALUES ('directory', 'library', '/movies')")
            db.execute(
                "INSERT INTO media_link (id, directory_id, created_at, updated_at, media_kind, type, file_path, descriptor) " +
                    "VALUES ('file', 'directory', '', '', 'MOVIE', 'LOCAL', '/movies/a.mkv', 0)",
            )

            flyway("latest").migrate()

            val dao = PreparedVersionDao(db)
            dao.countByState() shouldBe emptyMap()
            val settings = SettingsDao(db).findAll()
            listOf("prepared.start_hour", "prepared.end_hour", "prepared.max_gb").map { key ->
                settings.single { it.key == key }.value.toInt()
            } shouldBe
                listOf(0, 0, 100)

            dao.order(listOf(MediaLinkId("file")), VideoQuality(720, 3_000_000)) shouldBe 1
            dao.findNext(0)?.filePath shouldBe "/movies/a.mkv"
            db.execute("DELETE FROM media_link WHERE id = 'file'")
            dao.countByState() shouldBe emptyMap()
            connection.close()
        }
    })
