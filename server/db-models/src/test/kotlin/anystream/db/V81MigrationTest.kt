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

import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.WantedVersionId
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.flywaydb.core.Flyway
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource
import kotlin.time.Instant

private const val TIME = "2026-12-27T10:00:00Z"
private const val PROFILE = "000000000000000000000001"

/** A user with a file, a movie that is searched, a show with choices, a download, and a file that was replaced. */
private val PRESENT = listOf(
    "user (id, username, display_name, password_hash, created_at, updated_at, auth_source)" to
        "('user', 'user', 'User', '', '$TIME', '$TIME', 'INTERNAL'), ('admin', 'admin', 'Admin', '', '$TIME', '$TIME', 'INTERNAL')",
    "library (id, name, media_kind)" to "('movies', 'Movies', 'MOVIE'), ('shows', 'Shows', 'TV')",
    "directory (id, library_id, file_path)" to "('movies', 'movies', '/movies'), ('shows', 'shows', '/shows')",
    "metadata (id, media_kind, media_type, title, root_id, parent_index, \"index\", created_at, updated_at)" to
        "('movie', 'MOVIE', 'MOVIE', 'Movie', NULL, NULL, NULL, '$TIME', '$TIME'), " +
        "('show', 'TV', 'TV_SHOW', 'Show', NULL, NULL, NULL, '$TIME', '$TIME'), " +
        "('episode', 'TV', 'TV_EPISODE', 'Episode', 'show', 1, 1, '$TIME', '$TIME'), " +
        "('played', 'MOVIE', 'MOVIE', 'Played', NULL, NULL, NULL, '$TIME', '$TIME'), " +
        "('away', 'MOVIE', 'MOVIE', 'Away', NULL, NULL, NULL, '$TIME', '$TIME'), " +
        "('recycled', 'MOVIE', 'MOVIE', 'Recycled', NULL, NULL, NULL, '$TIME', '$TIME'), " +
        "('planned', 'MOVIE', 'MOVIE', 'Planned', NULL, NULL, NULL, '$TIME', '$TIME'), " +
        "('never', 'MOVIE', 'MOVIE', 'Never', NULL, NULL, NULL, '$TIME', '$TIME'), " +
        "('other-show', 'TV', 'TV_SHOW', 'Other', NULL, NULL, NULL, '$TIME', '$TIME'), " +
        (1..5).joinToString { "('double$it', 'TV', 'TV_EPISODE', 'Double', 'other-show', 2, $it, '$TIME', '$TIME')" } + ", " +
        "('track', 'MUSIC', 'MUSIC_TRACK', 'Track', NULL, NULL, NULL, '$TIME', '$TIME')",
    "media_link (id, metadata_id, root_metadata_id, directory_id, file_path, descriptor, media_kind, type, created_at, updated_at)" to
        "('movie-file', 'movie', NULL, 'movies', '/movies/movie.mkv', 'VIDEO', 'MOVIE', 'LOCAL', '$TIME', '$TIME'), " +
        "('away-file', 'away', NULL, 'movies', '/movies/away.mkv', 'VIDEO', 'MOVIE', 'LOCAL', '$TIME', '$TIME'), " +
        "('played-poster', 'played', NULL, 'movies', '/movies/played.srt', 'SUBTITLE', 'MOVIE', 'LOCAL', '$TIME', '$TIME'), " +
        "('double-file', 'double3', 'other-show', 'shows', '/shows/3.mkv', 'VIDEO', 'TV', 'LOCAL', '$TIME', '$TIME')",
    "media_link_episode (media_link_id, metadata_id, position)" to "('double-file', 'double4', 1)",
    "playback_history (id, user_id, media_link_id, metadata_id, show_id, title, season, episode, last_episode, " +
        "started_at, watched_ms, is_complete)" to
        "(1, 'user', 'movie-file', 'movie', NULL, 'Movie', NULL, NULL, NULL, '$TIME', 1000, TRUE), " +
        "(2, 'user', 'away-file', 'away', NULL, 'Away', NULL, NULL, NULL, '$TIME', 1000, TRUE), " +
        "(3, 'user', 'old-file', 'played', NULL, 'Played', NULL, NULL, NULL, '$TIME', 1000, FALSE), " +
        "(4, 'user', 'old-double', 'double1', 'other-show', 'Double', 2, 1, 3, '$TIME', 1000, TRUE), " +
        "(5, 'user', 'old-track', 'track', NULL, 'Track', NULL, NULL, NULL, '$TIME', 1000, TRUE), " +
        "(6, 'user', 'old-title', 'unknown', NULL, 'Unknown', NULL, NULL, NULL, '$TIME', 1000, TRUE)",
    "recycled_file (id, library_id, parent_id, path, original_path, metadata_ids, title, size_bytes, planned_at, moved_at)" to
        "('bin1', 'movies', NULL, '/bin/1', '/movies/1', '[\"recycled\",\"movie\"]', 'Recycled', 1, '$TIME', '$TIME'), " +
        "('bin2', 'movies', NULL, '/bin/2', '/movies/2', '[\"planned\"]', 'Planned', 1, '$TIME', NULL), " +
        "('bin3', 'movies', 'bin1', '/bin/3', '/movies/3', '[\"never\"]', 'Subtitle', 1, '$TIME', '$TIME')",
    "wanted_title (metadata_id, rule, added_at)" to "('movie', NULL, '$TIME'), ('show', 'ALL', '$TIME')",
    "wanted_version (id, metadata_id, library_id, quality_profile_id, created_at, is_monitored, monitored_at)" to
        "('movie-version', 'movie', 'movies', '$PROFILE', '$TIME', TRUE, '$TIME'), " +
        "('show-version', 'show', 'shows', '$PROFILE', '$TIME', TRUE, '$TIME')",
    "media_link_release (media_link_id, version_id, origin)" to "('movie-file', 'movie-version', 'IMPORTED')",
    "monitored_season (metadata_id, season, episode_order, is_monitored, chosen_at, user_id)" to
        "('show', 1, '', FALSE, '$TIME', 'admin')",
    "wanted_item (version_id, metadata_id, available_at, availability_basis, file_state, keeps_file, next_search_at, is_monitored)" to
        "('movie-version', 'movie', '$TIME', 'HOME_RELEASE', 'BELOW_TARGET', FALSE, '$TIME', TRUE), " +
        "('show-version', 'episode', NULL, 'NO_DATE', 'GONE', TRUE, NULL, FALSE)",
    "acquisition (id, protocol, is_borrowed, version_id, library_id, metadata_id, state, is_superseded, send_count, started_by, " +
        "keeps_others, release_title, idle_seconds, needs_both_goals, is_stopped, created_at)" to
        "('download', 'TORRENT', FALSE, 'movie-version', 'movies', 'movie', 'DOWNLOADING', FALSE, 1, 'FEED', " +
        "FALSE, 'Movie.2024.720p.WEB-DL', 0, FALSE, FALSE, '$TIME')",
    "acquisition_item (acquisition_id, metadata_id, state)" to "('download', 'movie', 'WANTED')",
    "acquisition_replaced_file (acquisition_id, media_link_id, file_index, is_done)" to "('download', 'movie-file', 0, FALSE)",
)

class V81MigrationTest :
    FunSpec({
        test("nothing that is there changes with the update, and nothing is requested") {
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
                    migrate("80")
                    val db = DSL.using(dataSource, SQLDialect.SQLITE)
                    PRESENT.forEach { (into, values) -> db.execute("INSERT INTO $into VALUES $values") }
                    val before = db.readTables()

                    migrate("81")

                    val after = db.readTables()
                    after.keys - before.keys shouldBe setOf("media_request", "deleted_title", "deleted_profile_request")
                    after.getValue("media_request").shouldBeEmpty()
                    after.getValue("deleted_profile_request").shouldBeEmpty()
                    // Only what can be known, and not what has a file or never had one.
                    after.getValue("deleted_title").map { it["metadata_id"] }.toSet() shouldBe
                        setOf("episode", "played", "recycled", "double1", "double2")
                    before.forEach { (table, rows) ->
                        withClue(table) {
                            val added = when (table) {
                                "wanted_item" -> mapOf("request_granted_at" to null)
                                "release_search" -> mapOf("request_ids" to null)
                                else -> emptyMap()
                            }
                            after.getValue(table) shouldBe rows.map { it + added }
                        }
                    }
                    db.fetch("PRAGMA foreign_key_check").shouldBeEmpty()

                    // The present code needs the newest tables.
                    migrate("latest")
                    val version = WantedVersionId("show-version")
                    val request = createMediaRequest(UserId("user"), "tmdb:tv:1").copy(mediaKind = MediaKind.TV, season = 1)
                    val dao = MediaRequestDao(db)
                    val created = dao.create(request, dailyLimit = 20).shouldBeInstanceOf<CreateRequestResult.Created>().request
                    val now = Instant.parse(TIME)
                    dao.move(listOf(created.id!!), setOf(RequestState.OPEN), now) {
                        it.copy(state = RequestState.STARTING, grantedAt = now)
                    } shouldHaveSize 1
                    dao.prepare(listOf(created.id!!), version, now) shouldHaveSize 1
                    val items = WantedItemDao(db)
                    items.find(version, MetadataId("episode"))?.requestGrantedAt.shouldBeNull()
                    dao.grant(created.id!!, now, emptySet(), now).shouldNotBeNull().granted shouldHaveSize 1
                    items.find(version, MetadataId("episode"))?.requestGrantedAt shouldBe now
                    DeletedTitleDao(db).find(listOf("played", "movie", "never", "double2", "double3").map(::MetadataId)).run {
                        deleted.map { it.value }.toSet() shouldBe setOf("played", "double2")
                        missing.shouldBeEmpty()
                    }
                }
        }
    })

/** The rows of all tables, as the names of their columns with the values. Those of the search index are left out. */
private fun DSLContext.readTables(): Map<String, List<Map<String, Any?>>> =
    fetch(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'flyway%' AND name NOT LIKE 'searchable_content_%'",
    ).map { it.get(0, String::class.java) }
        .associateWith { table -> fetch("SELECT * FROM \"$table\"").intoMaps() }
