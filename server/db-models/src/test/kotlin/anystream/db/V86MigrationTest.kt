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

import anystream.db.converter.toDatabaseText
import anystream.db.tables.references.DELETED_TITLE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.WANTED_VERSION
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource
import kotlin.time.Instant

private const val TIME = "2026-12-27T10:00:00Z"
private val TIMES = listOf(
    "2026-12-27T10:00:00Z",
    "2026-12-27T10:00:00.003Z",
    "2026-12-27T10:00:00.003123Z",
    "2026-12-27T10:00:00.003123456Z",
    "2026-12-27T10:00:01Z",
)

class V86MigrationTest :
    FunSpec({
        test("stored times stay the same and are in order, and only titles without a file stay deleted") {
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
                    db.execute(
                        "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) " +
                            "VALUES ('user', 'user', '', '$TIME', '$TIME', 'INTERNAL')",
                    )
                    db.execute("INSERT INTO library (id, name, media_kind) VALUES ('movies', 'Movies', 'MOVIE')")
                    db.execute("INSERT INTO directory (id, library_id, file_path) VALUES ('movies', 'movies', '/movies')")
                    TIMES.forEachIndexed { index, time ->
                        db.execute(
                            "INSERT INTO metadata (id, media_kind, media_type, title, created_at, updated_at) " +
                                "VALUES ('movie$index', 'MOVIE', 'MOVIE', 'Movie', '$time', '$time')",
                        )
                        db.execute(
                            "INSERT INTO playback_history (user_id, media_link_id, metadata_id, title, started_at, watched_ms, " +
                                "is_complete) VALUES ('user', 'file$index', 'movie$index', 'Movie', '$TIME', 1000, TRUE)",
                        )
                    }
                    // As the server stores them, the other one is an extra.
                    listOf("movie1" to null, "movie2" to "TRAILER", "movie4" to null).forEach { (id, extra) ->
                        db.execute(
                            "INSERT INTO media_link (id, metadata_id, directory_id, file_path, descriptor, media_kind, type, extra_type, " +
                                "created_at, updated_at) VALUES (?, ?, 'movies', ?, 0, 'MOVIE', 'LOCAL', ?, '$TIME', '$TIME')",
                            "$id-file",
                            id,
                            "/movies/$id.mkv",
                            extra,
                        )
                    }
                    migrate("84")
                    // That was really deleted, and added again afterwards.
                    db.execute("UPDATE deleted_title SET deleted_at = '2026-12-28T10:00:00.123456Z' WHERE metadata_id = 'movie4'")
                    db.fetchCount(DELETED_TITLE) shouldBe TIMES.size

                    migrate("latest")

                    db
                        .select(DELETED_TITLE.METADATA_ID)
                        .from(DELETED_TITLE)
                        .orderBy(DELETED_TITLE.METADATA_ID)
                        .fetch { it.value1()!!.value } shouldBe listOf("movie0", "movie2", "movie3", "movie4")
                    val times = TIMES.map(Instant::parse)
                    db
                        .select(METADATA.CREATED_AT)
                        .from(METADATA)
                        .orderBy(METADATA.CREATED_AT)
                        .fetch { it.value1() } shouldContainExactly times
                    times.forEachIndexed { index, time ->
                        db.fetchCount(METADATA, METADATA.CREATED_AT.ge(time)) shouldBe times.size - index
                        db.fetchCount(METADATA, METADATA.CREATED_AT.eq(time)) shouldBe 1
                    }
                    db.fetchCount(MEDIA_LINK, MEDIA_LINK.UPDATED_AT.eq(Instant.parse(TIME))) shouldBe 3
                    db.selectFrom(WANTED_VERSION).fetch().shouldBeEmpty()
                    db.fetch("PRAGMA foreign_key_check").shouldBeEmpty()
                    listOf("parent_id = 'movies'", "parent_id IS NULL").forEach { condition ->
                        db
                            .fetch("EXPLAIN QUERY PLAN SELECT * FROM directory WHERE $condition")
                            .getValues("detail", String::class.java)
                            .shouldHaveSize(1)
                            .single() shouldContain "idx_directory_parent "
                    }
                }
        }

        test("times are stored with the same length") {
            val times = (TIMES + "1969-12-31T23:59:59.5Z").map(Instant::parse).sorted()
            times.map { it.toDatabaseText() }.run {
                this shouldBe sorted()
                map { it.length }.distinct() shouldBe listOf(30)
                map(Instant::parse) shouldBe times
            }
        }
    })
