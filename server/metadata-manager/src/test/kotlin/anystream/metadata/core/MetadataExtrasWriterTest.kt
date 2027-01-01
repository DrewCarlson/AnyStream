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
package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.db.AnimeState
import anystream.db.TagsDao
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_COLLECTION
import anystream.db.tables.references.METADATA_COLLECTION_ITEM
import anystream.db.tables.references.METADATA_COUNTRY
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.tables.references.METADATA_NETWORK
import anystream.db.tables.references.METADATA_RATING
import anystream.db.tables.references.METADATA_RECOMMENDATION
import anystream.db.tables.references.TAG
import anystream.metadata.core.api.ProviderAlias
import anystream.metadata.core.api.ProviderCollection
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.core.api.ProviderReleaseDate
import anystream.models.ReleaseDateType
import anystream.models.RemoteId
import anystream.models.ShowStatus
import anystream.models.TitleReleaseDateRow
import anystream.models.TitleSearchInfoRow
import anystream.models.TvNetwork
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.datetime.LocalDate

class MetadataExtrasWriterTest :
    FunSpec({
        val db by bindTestDatabase()
        val writer by bindForTest({ MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))) })
        val tags by bindForTest({ TagsDao(db) })

        fun remoteId(id: Int) = RemoteId.parseOrThrow("wire:movie:$id")

        fun movie(id: Int = 1) =
            ProviderRecord.Movie(
                remoteId = remoteId(id),
                title = "Movie $id",
                originalTitle = "Film $id",
                tagline = "Tagline",
                genres = listOf("Drama", "Thriller"),
                companies = listOf("Studio"),
                ratings = listOf(ProviderRating("tmdb", 8.199999809265137, 100)),
                trailerId = "Rq9eM4ZXRgs",
                recommendations = listOf(remoteId(9), remoteId(8)),
            )

        suspend fun write(record: ProviderRecord) =
            writer
                .write(record, ProviderId("wire"))
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value.metadataId

        suspend fun row(record: ProviderRecord) =
            write(record).let { id -> db.selectFrom(METADATA).where(METADATA.ID.eq(id)).fetchSingle() }

        test("a movie is saved with its extras and their source") {
            val row = row(movie())
            row.originalTitle shouldBe "Film 1"
            row.tagline shouldBe "Tagline"
            row.trailerId shouldBe "Rq9eM4ZXRgs"
            tags.findGenresForMetadata(row.id).map { it.name } shouldContainExactlyInAnyOrder listOf("Drama", "Thriller")
            tags.findCompaniesForMetadata(row.id).map { it.name } shouldBe listOf("Studio")
            val rating = db.selectFrom(METADATA_RATING).fetchSingle()
            rating.value shouldBe 8.2
            rating.votes shouldBe 100
            db
                .select(METADATA_RECOMMENDATION.REMOTE_ID)
                .from(METADATA_RECOMMENDATION)
                .orderBy(METADATA_RECOMMENDATION.POSITION)
                .fetch { it.value1() } shouldBe listOf("wire:movie:9", "wire:movie:8")
            db.select(METADATA_FIELD_SOURCE.FIELD_NAME).from(METADATA_FIELD_SOURCE).fetch { it.value1() } shouldContainAll
                listOf("original_title", "tagline", "trailer_id")
        }

        test("channel keywords are normalized and stale provider matches disappear") {
            val id = write(movie().copy(keywords = listOf("Adult Animation", "adult animation ", "")))
            val keywords = anystream.db.tables.references.METADATA_KEYWORD

            fun names() =
                db
                    .select(keywords.NAME)
                    .from(keywords)
                    .where(keywords.METADATA_ID.eq(id))
                    .fetch(keywords.NAME)
            names() shouldBe listOf("adult animation")
            write(movie().copy(keywords = emptyList()))
            names().isEmpty() shouldBe true
        }

        test("a refresh replaces the extras and shares genres between titles") {
            write(movie())
            write(movie(2))
            val row = row(movie().copy(genres = listOf("drama "), ratings = emptyList(), recommendations = emptyList(), trailerId = null))
            row.trailerId.shouldBeNull()
            tags.findGenresForMetadata(row.id).map { it.name } shouldBe listOf("Drama")
            db.fetchCount(TAG) shouldBe 3
            db.fetchCount(METADATA_RATING) shouldBe 1
            db.fetchCount(METADATA_RECOMMENDATION) shouldBe 2
        }

        test("names and ids for searching are replaced with each refresh") {
            val dao = TitleSearchDao(db)
            val names = listOf("Film 1", "Der Film", " Le Film ", "Der Film", "").map { ProviderAlias(it, "de") }
            val id = write(movie().copy(imdbId = "tt0000001", originalLanguage = "de", aliases = names))
            dao.findAliases(id).map { it.title } shouldBe listOf("Der Film", "Le Film")
            dao.findInfo(id)?.copy(datesLoadedAt = null) shouldBe TitleSearchInfoRow(id, "tt0000001", null, "de")

            write(movie().copy(aliases = listOf(ProviderAlias("El Film"))))
            dao.findAliases(id).map { it.title } shouldBe listOf("El Film")
        }

        test("a refresh keeps what a person says about anime") {
            val dao = TitleSearchDao(db)
            val id = write(movie().copy(originalLanguage = "ja", genres = listOf("Animation")))
            dao.isAnime(id) shouldBe true
            dao.chooseAnime(id, false)
            write(movie().copy(originalLanguage = "ja", genres = listOf("Animation"), isAnime = true))
            dao.findAnimeStates(listOf(id))[id] shouldBe AnimeState(byMetadata = true, chosen = false)
            dao.chooseAnime(id, null)
            dao.isAnime(id) shouldBe true

            write(movie().copy(originalLanguage = "zh", isAnime = true))
            dao.isAnime(id) shouldBe true
            write(movie().copy(originalLanguage = "zh"))
            dao.isAnime(id) shouldBe false
        }

        test("the release dates of a movie are replaced with each refresh") {
            val dao = TitleReleaseDateDao(db)
            val dates = listOf(
                ProviderReleaseDate(ReleaseDateType.CINEMA, LocalDate(2026, 3, 1)),
                ProviderReleaseDate(ReleaseDateType.DIGITAL, LocalDate(2026, 6, 1), "us"),
            )
            val id = write(movie().copy(releaseDates = dates))

            suspend fun find() = dao.findAll(listOf(id))[id].orEmpty().sortedBy { it.type }
            find() shouldBe listOf(
                TitleReleaseDateRow(id, ReleaseDateType.CINEMA, "", LocalDate(2026, 3, 1)),
                TitleReleaseDateRow(id, ReleaseDateType.DIGITAL, "US", LocalDate(2026, 6, 1)),
            )
            TitleSearchDao(db).findInfo(id)?.datesLoadedAt.shouldNotBeNull()

            write(movie().copy(releaseDate = null, year = 2026))
            find() shouldBe listOf(TitleReleaseDateRow(id, ReleaseDateType.OTHER, "", LocalDate(2026, 12, 31)))
            write(movie().copy(releaseDate = null, year = null))
            find() shouldBe emptyList()
            TitleSearchDao(db).findInfo(id)?.datesLoadedAt.shouldNotBeNull()
        }

        test("invalid trailers and ratings are ignored") {
            val row = row(
                movie().copy(
                    trailerId = "\"><script>",
                    ratings = listOf(
                        ProviderRating("tmdb", 0.0, 0),
                        ProviderRating("imdb", 78.0, 5),
                        ProviderRating("trakt", Double.NaN, 5),
                        ProviderRating("Not a site", 5.0, 5),
                        ProviderRating("Metacritic", 83.0, -1),
                    ),
                ),
            )
            row.trailerId.shouldBeNull()
            val rating = db.selectFrom(METADATA_RATING).fetchSingle()
            rating.source shouldBe "metacritic"
            rating.value shouldBe 83.0
            rating.votes.shouldBeNull()
        }

        test("rating sources get the names that clients expect") {
            row(
                movie().copy(
                    ratings = listOf("IMDb", "Tmdb", "RottenTomatoes", "Rotten Tomatoes", "Metacritic").map { ProviderRating(it, 7.0) },
                ),
            )
            db.selectFrom(METADATA_RATING).fetch { it.source } shouldContainExactlyInAnyOrder
                listOf("imdb", "tmdb", "rottentomatoes", "metacritic")
        }

        test("a collection knows its movies before they are added and follows changes") {
            val collection = ProviderCollection("wire:collection:10", "Collection", listOf(remoteId(1), remoteId(2)))
            write(movie().copy(collection = collection))
            write(movie(3).copy(collection = collection.copy(name = "Renamed")))
            db.selectFrom(METADATA_COLLECTION).fetchSingle().name shouldBe "Renamed"

            fun items() = db.selectFrom(METADATA_COLLECTION_ITEM).fetch { it.remoteId }
            items() shouldContainExactlyInAnyOrder listOf("wire:movie:1", "wire:movie:2", "wire:movie:3")
            write(movie())
            items() shouldContainExactlyInAnyOrder listOf("wire:movie:2", "wire:movie:3")
        }

        test("the countries of a title are replaced, and kept while the provider doesn't know them") {
            val id = write(movie().copy(countries = listOf("gb", "US", "GB", "")))

            fun countries() = db.selectFrom(METADATA_COUNTRY).where(METADATA_COUNTRY.METADATA_ID.eq(id)).fetch { it.code }
            countries() shouldContainExactlyInAnyOrder listOf("GB", "US")
            write(movie().copy(countries = null))
            countries() shouldContainExactlyInAnyOrder listOf("GB", "US")
            write(movie().copy(countries = listOf("FR")))
            countries() shouldBe listOf("FR")
            write(movie())
            countries() shouldBe emptyList()
        }

        test("a show is saved with its status and network") {
            val show = ProviderRecord.TvShow(
                remoteId = RemoteId.parseOrThrow("wire:tv:1"),
                title = "Show",
                status = "ReturningSeries",
                networks = listOf(TvNetwork("Max", 1, "US"), TvNetwork("Second", 2, "CA")),
                genres = listOf("Drama"),
            )
            val row = row(show)
            row.showStatus shouldBe ShowStatus.CONTINUING
            row.network shouldBe "Max"
            val networks = db.selectFrom(METADATA_NETWORK).orderBy(METADATA_NETWORK.POSITION).fetch()
            networks.map { TvNetwork(it.name, it.tmdbId, it.originCountry) } shouldBe show.networks
            row(show.copy(networks = emptyList())).network.shouldBeNull()
            db.fetchCount(METADATA_NETWORK) shouldBe 0
            tags.findGenresForMetadata(row.id).map { it.name } shouldBe listOf("Drama")
            row(show.copy(status = "Canceled")).showStatus shouldBe ShowStatus.ENDED
            row(show.copy(status = "InProduction")).showStatus shouldBe ShowStatus.UPCOMING
            row(show.copy(status = "?", genres = emptyList())).showStatus.shouldBeNull()
            tags.findGenresForMetadata(row.id).shouldBeEmpty()
        }
    })
