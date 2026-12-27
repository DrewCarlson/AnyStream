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

import anystream.db.tables.references.MUSIC_LOUDNESS
import anystream.db.tables.references.USER_MUSIC_PREFERENCES
import anystream.models.LoudnessMode
import anystream.models.MediaLinkId
import anystream.models.MusicPreferences
import anystream.models.TrackLoudness
import anystream.settings.ServerSettings
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

class V46MigrationTest :
    FunSpec({
        test("music is measured after an update, and what is known about it is deleted with its file and user") {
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
            flyway("45").migrate()
            val db = DSL.using(dataSource, SQLDialect.SQLITE)
            db.execute("INSERT INTO library (id, name, media_kind) VALUES ('library', 'Music', 'MUSIC')")
            db.execute("INSERT INTO directory (id, library_id, file_path) VALUES ('directory', 'library', '/music')")
            db.execute(
                "INSERT INTO media_link (id, directory_id, created_at, updated_at, media_kind, type, file_path, descriptor) " +
                    "VALUES ('file', 'directory', '', '', 'MUSIC', 'LOCAL', '/music/a.mp3', 1)",
            )

            flyway("latest").migrate()

            SettingsDao(db).get(ServerSettings.MeasureLoudness) shouldBe true
            LoudnessDao(db).save(MediaLinkId("file"), "1-1", analyzerVersion = 1, TrackLoudness(-3.0))
            db.fetchCount(MUSIC_LOUDNESS) shouldBe 1
            db.execute("DELETE FROM media_link WHERE id = 'file'")
            db.fetchCount(MUSIC_LOUDNESS) shouldBe 0

            val user = TestLibrary(db).addUser("user")
            val preferences = MusicPreferencesDao(db)
            preferences.find(user) shouldBe MusicPreferences()
            preferences.save(user, MusicPreferences(LoudnessMode.ALBUM))
            db.execute("DELETE FROM user WHERE id = 'user'")
            db.fetchCount(USER_MUSIC_PREFERENCES) shouldBe 0
            connection.close()
        }
    })
