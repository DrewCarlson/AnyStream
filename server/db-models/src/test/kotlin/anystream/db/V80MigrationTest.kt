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
import anystream.models.MetadataId
import anystream.models.ReleaseSearchId
import anystream.models.WantedFileState
import anystream.models.WantedVersionId
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource
import kotlin.time.Instant

private const val TIME = "2026-12-27T10:00:00Z"
private const val NEXT_SEARCH = "2026-12-28T10:00:00Z"
private const val METADATA = "metadata (id, media_kind, media_type, title, root_id, created_at, updated_at)"
private const val MEDIA_LINK =
    "media_link (id, metadata_id, root_metadata_id, directory_id, file_path, descriptor, media_kind, type, created_at, updated_at)"
private const val VERSION =
    "wanted_version (id, metadata_id, library_id, quality_profile_id, created_at, is_monitored, monitored_at)"
private const val ITEM =
    "wanted_item (version_id, metadata_id, available_at, availability_basis, file_state, keeps_file, next_search_at, stored_search_id)"
private const val PROFILE = "000000000000000000000001"

/** A movie that is searched, a show that somebody has turned on, and an episode whose file was restored. */
private val PRESENT = listOf(
    "library (id, name, media_kind)" to "('movies', 'Movies', 'MOVIE'), ('shows', 'Shows', 'TV')",
    "directory (id, library_id, file_path)" to "('movies', 'movies', '/movies'), ('shows', 'shows', '/shows')",
    METADATA to
        "('movie', 'MOVIE', 'MOVIE', 'Movie', NULL, '$TIME', '$TIME'), ('show', 'TV', 'TV_SHOW', 'Show', NULL, '$TIME', '$TIME'), " +
        "('episode', 'TV', 'TV_EPISODE', 'Episode', 'show', '$TIME', '$TIME')",
    MEDIA_LINK to "('movie-file', 'movie', NULL, 'movies', '/movies/movie.mkv', 'VIDEO', 'MOVIE', 'LOCAL', '$TIME', '$TIME'), " +
        "('episode-file', 'episode', 'show', 'shows', '/shows/episode.mkv', 'VIDEO', 'TV', 'LOCAL', '$TIME', '$TIME')",
    "wanted_title (metadata_id, rule, added_at)" to "('movie', NULL, '$TIME'), ('show', 'ALL', '$TIME')",
    VERSION to "('movie-version', 'movie', 'movies', '$PROFILE', '$TIME', TRUE, '$TIME'), " +
        "('show-version', 'show', 'shows', '$PROFILE', '$TIME', TRUE, '$TIME')",
    "media_link_release (media_link_id, version_id, origin)" to
        "('movie-file', 'movie-version', 'IMPORTED'), ('episode-file', 'show-version', 'IMPORTED')",
    "release_search (id, metadata_id, library_id, version_id, item_ids, keeps_others, searched_at, purpose, chosen_by, found_at)" to
        "('search', 'movie', 'movies', 'movie-version', '[\"movie\"]', FALSE, '$TIME', 'SUGGESTED', 'SERVER', '$TIME')",
    "release_search_result (search_id, position, provider_id, protocol, release_key, release_title)" to
        "('search', 1, 'site', 'TORRENT', 'key', 'Movie.2024.1080p.WEB-DL')",
    ITEM to "('movie-version', 'movie', '$TIME', 'HOME_RELEASE', 'BELOW_TARGET', FALSE, '$NEXT_SEARCH', 'search'), " +
        "('show-version', 'episode', NULL, 'NO_DATE', 'NONE', TRUE, NULL, NULL)",
    "acquisition (id, protocol, is_borrowed, version_id, library_id, metadata_id, state, is_superseded, send_count, started_by, " +
        "keeps_others, release_title, idle_seconds, needs_both_goals, is_stopped, created_at)" to
        "('download', 'TORRENT', FALSE, 'movie-version', 'movies', 'movie', 'DOWNLOADING', FALSE, 1, 'FEED', " +
        "FALSE, 'Movie.2024.720p.WEB-DL', 0, FALSE, FALSE, '$TIME')",
    "acquisition_item (acquisition_id, metadata_id, state)" to "('download', 'movie', 'WANTED')",
)

class V80MigrationTest :
    FunSpec({
        test("movies stay monitored after the update, and nothing starts for shows") {
            SQLiteConnectionPoolDataSource()
                .apply {
                    url = "jdbc:sqlite::memory:"
                    config = SQLiteConfig().apply { enforceForeignKeys(true) }
                }.connection
                .use { connection ->
                    val dataSource = SingleConnectionDataSource(connection)

                    fun migrate(target: String) =
                        Flyway
                            .configure()
                            .dataSource(dataSource)
                            .target(target)
                            .load()
                            .migrate()
                    migrate("79")
                    val db = DSL.using(dataSource, SQLDialect.SQLITE)
                    PRESENT.forEach { (into, values) -> db.execute("INSERT INTO $into VALUES $values") }
                    val before = db.readTables()

                    migrate("80")

                    val after = db.readTables()
                    before.forEach { (table, rows) ->
                        withClue(table) {
                            val present = after.getValue(table)
                            present.size shouldBe rows.size
                            rows.zip(present).forEach { (old, new) ->
                                val changed = if (old["id"] == "show-version") setOf("is_monitored") else emptySet()
                                new.filterKeys { it in old && it !in changed } shouldBe old - changed
                            }
                        }
                    }
                    db.fetch("PRAGMA foreign_key_check").shouldBeEmpty()

                    // The present code needs the newest tables.
                    migrate("latest")
                    val items = WantedItemDao(db)
                    val nextSearch = Instant.parse(NEXT_SEARCH)
                    items.find(WantedVersionId("movie-version"), MetadataId("movie")).shouldNotBeNull().run {
                        isMonitored shouldBe true
                        fileState shouldBe WantedFileState.BELOW_TARGET
                        storedSearchId shouldBe ReleaseSearchId("search")
                    }
                    items.findNextSearchTime() shouldBe nextSearch
                    items.findDue(nextSearch).map { it.metadataId.value } shouldBe listOf("movie")
                    items.find(WantedVersionId("show-version"), MetadataId("episode")).shouldNotBeNull().run {
                        isMonitored shouldBe false
                        keepsFile shouldBe true
                    }
                    val wanted = WantedTitleDao(db)
                    wanted.findVersion(WantedVersionId("movie-version"))?.isMonitored shouldBe true
                    wanted.findVersion(WantedVersionId("show-version")).shouldNotBeNull().run {
                        isMonitored shouldBe false
                        takesOldUntil.shouldBeNull()
                    }
                    wanted
                        .find(MetadataId("show"))
                        ?.title
                        ?.namesake
                        .shouldBeNull()
                    val releases = MediaLinkReleaseDao(db)
                    releases.find(MediaLinkId("movie-file"))?.versionId shouldBe WantedVersionId("movie-version")
                    releases.find(MediaLinkId("episode-file"))?.versionId shouldBe WantedVersionId("show-version")
                }
        }
    })

/** The rows of all tables, as the names of their columns with the values. Those of the search index are left out. */
private fun DSLContext.readTables(): Map<String, List<Map<String, Any?>>> =
    fetch(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'flyway%' AND name NOT LIKE 'searchable_content_%'",
    ).map { it.get(0, String::class.java) }
        .associateWith { table -> fetch("SELECT * FROM \"$table\"").intoMaps() }
