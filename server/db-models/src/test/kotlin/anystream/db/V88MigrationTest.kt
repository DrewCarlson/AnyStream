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

import anystream.db.tables.references.RELEASE_THANKS
import anystream.models.DownloadProtocol
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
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

private const val TIME = "2026-12-28T10:00:00Z"
private const val PROVIDER =
    "release_provider (id, is_enabled, address, secret, priority, minimum_seeders, needs_both_goals, pack_needs_both_goals, multi_languages)"

private val PRESENT = listOf(
    PROVIDER to "('nzbgeek', TRUE, 'https://mirror.test', 'encrypted', 10, 1, FALSE, FALSE, '[\"deu\"]'), " +
        "('piratebay', FALSE, NULL, NULL, 25, 3, TRUE, FALSE, '[]')",
    "release_provider_status (provider_id, succeeded_at, failure_level)" to "('nzbgeek', '$TIME', 0)",
    "release_provider_request (provider_id, is_download, requested_at)" to "('nzbgeek', TRUE, '$TIME')",
    "library (id, name, media_kind)" to "('movies', 'Movies', 'MOVIE')",
    "metadata (id, media_kind, media_type, title, created_at, updated_at)" to "('movie', 'MOVIE', 'MOVIE', 'Movie', '$TIME', '$TIME')",
    "wanted_title (metadata_id, added_at)" to "('movie', '$TIME')",
    "wanted_version (id, metadata_id, library_id, quality_profile_id, created_at)" to
        "('version', 'movie', 'movies', '000000000000000000000001', '$TIME')",
    "release_search (id, metadata_id, library_id, version_id, item_ids, keeps_others, searched_at)" to
        "('search', 'movie', 'movies', 'version', '[\"movie\"]', FALSE, '$TIME')",
    "release_search_result (search_id, position, provider_id, protocol, release_key, release_title, link)" to
        "('search', 1, 'nzbgeek', 'USENET', 'key', 'Movie.2024.1080p.WEB-DL', 'encrypted link')",
)
private val TABLES = listOf("release_provider", "release_provider_status", "release_provider_request", "release_search_result")

class V88MigrationTest :
    FunSpec({
        test("the sites that were set up become accounts with the same id, and what was found with them stays") {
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
                    migrate("87")
                    val db = DSL.using(dataSource, SQLDialect.SQLITE)
                    PRESENT.forEach { (into, values) -> db.execute("INSERT INTO $into VALUES $values") }

                    fun read() = TABLES.associateWith { db.fetch("SELECT * FROM $it ORDER BY 1").intoMaps() }
                    val before = read()

                    migrate("88")

                    val after = read()
                    before.forEach { (table, rows) ->
                        withClue(table) {
                            after.getValue(table).map { row -> row.filterKeys { it in rows.first() } } shouldBe rows
                        }
                    }
                    db.fetch("PRAGMA foreign_key_check").shouldBeEmpty()

                    // The present code needs the newest tables.
                    migrate("latest")
                    val providers = ReleaseProviderDao(db)
                    providers.findAll().map { it.id.value to it.routeId } shouldBe
                        listOf("nzbgeek" to "nzbgeek", "piratebay" to "piratebay")
                    providers.find(ReleaseProviderId("nzbgeek")).shouldNotBeNull().run {
                        isEnabled shouldBe true
                        address shouldBe "https://mirror.test"
                        secret shouldBe "encrypted"
                        credentials.shouldBeNull()
                        credentialsOrigin.shouldBeNull()
                        name.shouldBeNull()
                        allowsThanks shouldBe false
                    }
                    // Nothing is known about those that were tried before.
                    db.fetchCount(RELEASE_THANKS) shouldBe 0
                    providers.addThanks(ReleaseProviderId("nzbgeek"), "key", Instant.parse(TIME))
                    providers.hasThanked(ReleaseProviderId("nzbgeek"), "key") shouldBe true
                    ReleaseSearchDao(db).findResults(ReleaseSearchId("search")).single().run {
                        protocol shouldBe DownloadProtocol.USENET
                        link shouldBe "encrypted link"
                        reference.shouldBeNull()
                    }
                }
        }
    })
