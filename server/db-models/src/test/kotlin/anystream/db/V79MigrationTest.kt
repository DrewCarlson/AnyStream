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

import anystream.models.AutomationMode
import anystream.models.AutomationStateRow
import anystream.models.ChosenBy
import anystream.models.MetadataId
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.TestScope
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.maps.shouldContainKeys
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource

private const val TIME = "2026-12-27T10:00:00Z"

/** What a server has that already downloads something. The values of other columns have no meaning here. */
private val PRESENT = mapOf(
    "user" to "id, username, display_name, created_at, updated_at, auth_source" to "'user', 'user', '', '$TIME', '$TIME', 'INTERNAL'",
    "library" to "id, name, media_kind" to "'library', 'Movies', 'MOVIE'",
    "directory" to "id, library_id, file_path" to "'directory', 'library', '/movies'",
    "metadata" to "id, media_kind, media_type, title, created_at, updated_at" to "'movie', 'MOVIE', 'MOVIE', 'Movie', '$TIME', '$TIME'",
    "media_link" to "id, metadata_id, directory_id, file_path, descriptor, media_kind, type, created_at, updated_at" to
        "'file', 'movie', 'directory', '/movies/movie.mkv', 'VIDEO', 'MOVIE', 'LOCAL', '$TIME', '$TIME'",
    "download_client" to "id, type, protocol, name, is_enabled, url, category, path_mappings, seeds, seeds_private, " +
        "metadata_limit_minutes, start_limit_minutes, stalled_limit_minutes, removes_finished, created_at" to
        "'client', 'QBITTORRENT', 'TORRENT', 'Client', TRUE, 'http://client.test', 'anystream', '[]', TRUE, TRUE, 10, 10, 20, TRUE, '$TIME'",
    "wanted_title" to "metadata_id, is_monitored, availability, added_by, added_at" to "'movie', TRUE, 'CINEMA', 'user', '$TIME'",
    "wanted_version" to "id, metadata_id, library_id, directory_id, folder, quality_profile_id, label, created_at" to
        "'version', 'movie', 'library', 'directory', 'Movie (2024)', '000000000000000000000001', '1080p', '$TIME'",
    "release_provider" to "id, is_enabled, priority, minimum_seeders, needs_both_goals, pack_needs_both_goals, multi_languages" to
        "'site', TRUE, 1, 1, FALSE, FALSE, '[]'",
    "release_provider_request" to "provider_id, is_download, requested_at" to "'site', TRUE, '$TIME'",
    "release_search" to "id, metadata_id, library_id, version_id, item_ids, keeps_others, searched_at" to
        "'search', 'movie', 'library', 'version', '[\"movie\"]', FALSE, '$TIME'",
    "release_search_result" to "search_id, position, provider_id, protocol, release_key, release_title, link" to
        "'search', 1, 'site', 'TORRENT', 'key', 'Movie.2024.1080p.WEB-DL', 'encrypted'",
    "acquisition" to "id, client_id, protocol, client_key, is_borrowed, version_id, library_id, metadata_id, state, is_superseded, " +
        "send_count, started_by, keeps_others, release_title, search_id, idle_seconds, needs_both_goals, is_stopped, created_at" to
        "'download', 'client', 'TORRENT', 'key', FALSE, 'version', 'library', 'movie', 'DOWNLOADING', FALSE, " +
        "1, 'SEARCH_RESULT', FALSE, 'Movie.2024.720p.WEB-DL', 'search', 0, FALSE, FALSE, '$TIME'",
    "acquisition_source" to "acquisition_id, source" to "'download', 'encrypted'",
    "acquisition_item" to "acquisition_id, metadata_id, state" to "'download', 'movie', 'WANTED'",
    "acquisition_event" to "happened_at, kind, acquisition_id, root_metadata_id" to "'$TIME', 'STARTED', 'download', 'movie'",
    "blocked_release" to "metadata_id, protocol, release_title, reason, blocked_at" to
        "'movie', 'TORRENT', 'Movie.2024.CAM', 'BY_USER', '$TIME'",
    "media_link_release" to "media_link_id, version_id, origin" to "'file', 'version', 'IMPORTED'",
    "title_search_info" to "metadata_id, imdb_id, tvdb_id, original_language" to "'movie', 'tt0000001', NULL, 'en'",
    "title_alias" to "metadata_id, title" to "'movie', 'Film'",
)

class V79MigrationTest :
    FunSpec({
        /** With the rows of [PRESENT], and a function that runs the migrations up to a version. */
        fun withPresentDatabase(check: suspend (DSLContext, (String) -> Unit) -> Unit): suspend TestScope.() -> Unit =
            {
                SQLiteConnectionPoolDataSource()
                    .apply {
                        url = "jdbc:sqlite::memory:"
                        config = SQLiteConfig().apply { enforceForeignKeys(true) }
                    }.connection
                    .use { connection ->
                        val dataSource = SingleConnectionDataSource(connection)

                        fun migrate(target: String) {
                            Flyway
                                .configure()
                                .dataSource(dataSource)
                                .target(target)
                                .load()
                                .migrate()
                        }
                        migrate("78")
                        val db = DSL.using(dataSource, SQLDialect.SQLITE)
                        PRESENT.forEach { (into, values) -> db.execute("INSERT INTO ${into.first} (${into.second}) VALUES ($values)") }
                        check(db, ::migrate)
                    }
            }

        test(
            "nothing is monitored after the update, and everything else is still there",
            withPresentDatabase { db, migrate ->
                val before = db.readTables()
                before.filterValues { it.isNotEmpty() }.shouldContainKeys(*PRESENT.keys.map { it.first }.toTypedArray())

                migrate("79")

                val after = db.readTables()
                before.forEach { (table, rows) ->
                    withClue(table) {
                        val present = after.getValue(table)
                        present.size shouldBe rows.size
                        rows.zip(present).forEach { (old, new) ->
                            val kept = if (table == "wanted_title") old - "is_monitored" else old
                            new.filterKeys { it in old } shouldBe kept
                        }
                    }
                }
                db.fetch("PRAGMA foreign_key_check").shouldBeEmpty()

                // The present code needs the newest tables.
                migrate("latest")
                val wanted = WantedTitleDao(db).find(MetadataId("movie")).shouldNotBeNull()
                wanted.versions.single().run {
                    isMonitored shouldBe false
                    monitoredAt.shouldBeNull()
                    managedBy.shouldBeNull()
                }
                ReleaseSearchDao(db).find(ReleaseSearchId("search")).shouldNotBeNull().run {
                    purpose shouldBe StoredSearchPurpose.USED
                    chosenBy shouldBe ChosenBy.PERSON
                }
                AutomationStateDao(db).find() shouldBe AutomationStateRow(id = 1, mode = AutomationMode.SUGGEST)
            },
        )

        test(
            "an update that ends in the middle changes nothing and can be repeated",
            withPresentDatabase { db, migrate ->
                val before = db.readTables()
                // The last table of the migration.
                db.execute("CREATE TABLE automation_state (id INTEGER)")
                shouldThrow<FlywayException> { migrate("79") }
                db.execute("DROP TABLE automation_state")
                db.readTables() shouldBe before

                migrate("79")
                migrate("latest")
                AutomationStateDao(db).find().mode shouldBe AutomationMode.SUGGEST
                db.fetch("PRAGMA foreign_key_check").shouldBeEmpty()
            },
        )
    })

/** The rows of all tables, as the names of their columns with the values. Those of the search index are left out. */
private fun DSLContext.readTables(): Map<String, List<Map<String, Any?>>> =
    fetch(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'flyway%' AND name NOT LIKE 'searchable_content_%'",
    ).map { it.get(0, String::class.java) }
        .associateWith { table -> fetch("SELECT * FROM \"$table\"").intoMaps() }
