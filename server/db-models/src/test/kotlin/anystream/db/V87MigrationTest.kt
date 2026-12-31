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

import anystream.db.tables.references.TITLE_CAST_REQUEST
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.QualityProfileId
import anystream.models.TagId
import anystream.models.api.PolicyUse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource
import kotlin.time.Clock

private const val TIME = "2026-12-27T10:00:00.000000000Z"

class V87MigrationTest :
    FunSpec({
        test("profiles and titles stay as they are, and every kind of title gets the default") {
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
                    migrate("86")
                    val db = DSL.using(dataSource, SQLDialect.SQLITE)
                    db.execute("INSERT INTO library (id, name, media_kind) VALUES ('movies', 'Movies', 'MOVIE')")
                    db.execute(
                        "INSERT INTO metadata (id, media_kind, media_type, title, created_at, updated_at) " +
                            "VALUES ('movie', 'MOVIE', 'MOVIE', 'Movie', '$TIME', '$TIME')",
                    )
                    val own = QualityProfileId("own")
                    db.execute(
                        "INSERT INTO quality_profile SELECT 'own', 'My own', FALSE, tiers, 0, 50, 10, 'any', 90, 'USENET', 30, sizes, " +
                            "preferences FROM quality_profile WHERE is_default",
                    )
                    db.execute("UPDATE quality_profile SET is_default = (id = 'own')")
                    db.execute("INSERT INTO wanted_title (metadata_id, added_at) VALUES ('movie', '$TIME')")
                    db.execute(
                        "INSERT INTO wanted_version (id, metadata_id, library_id, quality_profile_id, created_at, is_monitored) " +
                            "VALUES ('version', 'movie', 'movies', 'own', '$TIME', TRUE)",
                    )
                    db.execute("INSERT INTO title_search_info (metadata_id, original_language) VALUES ('movie', 'ja')")
                    db.execute("INSERT INTO tag (id, name, tmdb_id, type) VALUES ('actor', 'Actor', 5, 'PERSON')")
                    db.execute(
                        "INSERT INTO metadata_credit (person_id, metadata_id, type, character, `order`) " +
                            "VALUES ('actor', 'movie', 'CAST', 'Aki', 0)",
                    )
                    // Anime with and without a file, and other Japanese and animated movies.
                    listOf("anime", "wanted", "drama", "cartoon", "named").forEach { id ->
                        db.execute(
                            "INSERT INTO metadata (id, media_kind, media_type, title, created_at, updated_at) " +
                                "VALUES ('$id', 'MOVIE', 'MOVIE', '$id', '$TIME', '$TIME')",
                        )
                        val language = if (id == "cartoon") "en" else "ja"
                        db.execute("INSERT INTO title_search_info (metadata_id, original_language) VALUES ('$id', '$language')")
                    }
                    db.execute("INSERT INTO directory (id, library_id, file_path) VALUES ('folder', 'movies', '/movies')")
                    listOf("anime", "drama", "cartoon", "named").forEach { id ->
                        db.execute(
                            "INSERT INTO media_link (id, metadata_id, root_metadata_id, directory_id, descriptor, media_kind, type, " +
                                "created_at, updated_at) VALUES ('$id', '$id', '$id', 'folder', 0, 'MOVIE', 'LOCAL', '$TIME', '$TIME')",
                        )
                    }
                    db.execute("INSERT INTO tag (id, name, tmdb_id, type) VALUES ('16', 'Trickfilm', 16, 'GENRE')")
                    db.execute("INSERT INTO tag (id, name, tmdb_id, type) VALUES ('18', 'Drama', 18, 'GENRE')")
                    db.execute("INSERT INTO tag (id, name, type) VALUES ('named', 'Animation', 'GENRE')")
                    val genres = mapOf("anime" to "16", "wanted" to "16", "cartoon" to "16", "drama" to "18", "named" to "named")
                    genres.forEach { (id, genre) ->
                        db.execute("INSERT INTO metadata_genre (metadata_id, genre_id) VALUES ('$id', '$genre')")
                    }
                    val before = db.fetch("SELECT * FROM quality_profile ORDER BY id").intoMaps()

                    migrate("latest")

                    db.fetch("SELECT * FROM quality_profile ORDER BY id").intoMaps().zip(before).forEach { (after, old) ->
                        after.filterKeys { it in old } shouldBe old
                        after
                            .filterKeys { it !in old }
                            .values
                            .filterNotNull()
                            .shouldBeEmpty()
                    }
                    val profiles = QualityProfileDao(db)
                    profiles.findDefault()?.id shouldBe own
                    profiles.findAssignments() shouldBe listOf(PolicyUse.MOVIES, PolicyUse.SHOWS, PolicyUse.ANIME).associateWith { own }
                    profiles.countTitles() shouldBe mapOf(own to 1)
                    WantedTitleDao(db).find(MetadataId("movie")).shouldNotBeNull().run {
                        title.replacesOwnFiles shouldBe false
                        title.replacesOwnFilesAt.shouldBeNull()
                        versions.single().run {
                            qualityProfileId shouldBe own
                            isMonitored shouldBe true
                            followsId.shouldBeNull()
                        }
                    }
                    TitleSearchDao(db).findAnimeStates(listOf(MetadataId("movie"))) shouldBe mapOf(MetadataId("movie") to AnimeState())
                    val credit = TagsDao(db).findCastAndCrewForMetadata(MetadataId("movie")).first.single()
                    credit.person shouldBe Person(TagId("actor"), "Actor", 5, hasPicture = false)
                    credit.character shouldBe "Aki"
                    credit.language.shouldBeNull()
                    credit.characterIds.shouldBeEmpty()
                    db.fetch(TITLE_CAST_REQUEST).map { it.metadataId.value } shouldContainExactlyInAnyOrder listOf("anime", "named")
                    TitleCastDao(db).findDue(Clock.System.now()).shouldNotBeNull().attempts shouldBe 0
                    db.fetch("PRAGMA foreign_key_check").shouldBeEmpty()
                }
        }
    })
