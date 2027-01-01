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
package anystream.metadata.nfo

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MetadataDao
import anystream.db.TagsDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA_NETWORK
import anystream.db.tables.references.METADATA_RATING
import anystream.metadata.core.DatabaseSettingsLookup
import anystream.metadata.core.MetadataEditor
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.RefreshCadence
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.ProviderCast
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MediaKind
import anystream.models.Metadata
import anystream.models.RemoteId
import anystream.models.TvNetwork
import anystream.models.api.MediaField
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val MOVIE = "wire:movie:77"
private const val SHOW = "wire:tv:1"

class NfoMetadataTest :
    FunSpec({
        val db by bindTestDatabase()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val tagsDao by bindForTest({ TagsDao(db) })
        val writer by bindForTest({ MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))) })
        val editor by bindForTest({ MetadataEditor(db, writer) })
        val nfoMetadata by bindForTest({ NfoMetadata(db, writer) })

        val movie = ProviderRecord.Movie(
            remoteId = RemoteId.parseOrThrow(MOVIE),
            title = "Provider",
            overview = "Provider overview",
            tagline = "Provider tagline",
            runtime = 100.minutes,
            releaseDate = Instant.parse("2001-01-01T00:00:00Z"),
            certification = "R",
            certificationCountry = "US",
            tmdbId = 77,
            tmdbRating = 50,
            genres = listOf("Drama"),
            companies = listOf("Provider Studio"),
            credits = listOf(
                ProviderCredit("Known Actor", 5, ProviderCreditType.CAST, "Provider role", order = 0, profileImageUrl = "https://x/a"),
                ProviderCredit("Other Actor", 6, ProviderCreditType.CAST, "Other", order = 1),
                ProviderCredit("Director", 7, ProviderCreditType.CREW, job = "Director"),
                ProviderCredit("Author", 8, ProviderCreditType.CREW, job = "Screenplay"),
            ),
            ratings = listOf(ProviderRating("tmdb", 5.0, 10), ProviderRating("imdb", 6.0, 20)),
        )
        val nfo = NfoTitle(
            title = "File",
            sortTitle = "File, The",
            releaseDate = LocalDate(2002, 2, 2),
            contentRating = "12",
            contentRatingCountry = "DE",
            runtimeMinutes = 90,
            genres = listOf("Comedy"),
            credits = listOf(
                ProviderCredit("Known Actor", type = ProviderCreditType.CAST, character = "File role"),
                ProviderCredit("Writer", type = ProviderCreditType.CREW, job = "WRITER"),
            ),
            ratings = listOf(ProviderRating("tmdb", 9.0, 1)),
        )

        suspend fun write(record: ProviderRecord) {
            writer.write(record, ProviderId("wire")).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
        }

        suspend fun find(remoteId: String): Metadata = metadataDao.findByRemoteId(remoteId).shouldNotBeNull()

        suspend fun save(
            remoteId: String,
            content: NfoTitle,
        ): NfoChange {
            val title = find(remoteId)
            return nfoMetadata.save(title, StoredNfo(title.id, "/movies/a.nfo", 1, 1, content))
        }

        suspend fun assertMerged() {
            val title = find(MOVIE)
            title.title shouldBe "File"
            title.sortTitle shouldBe "File, The"
            title.overview shouldBe "Provider overview"
            title.tagline shouldBe "Provider tagline"
            title.runtime shouldBe 90.minutes
            title.firstAvailableAt shouldBe Instant.parse("2002-02-02T00:00:00Z")
            title.contentRating to title.minAge shouldBe ("12" to 12)
            title.tmdbRating shouldBe 90
            tagsDao.findGenresForMetadata(title.id).map { it.name } shouldBe listOf("Comedy")
            tagsDao.findCompaniesForMetadata(title.id).map { it.name } shouldBe listOf("Provider Studio")
            val (cast, crew) = tagsDao.findCastAndCrewForMetadata(title.id)
            cast.map { Triple(it.person.name, it.person.tmdbId, it.character) } shouldBe listOf(Triple("Known Actor", 5, "File role"))
            crew.map { it.person.name to it.job.name }.toSet() shouldBe setOf("Director" to "DIRECTOR", "Writer" to "WRITER")
            db
                .fetch(METADATA_RATING, METADATA_RATING.METADATA_ID.eq(title.id))
                .toList()
                .associate { it.source to it.value } shouldBe mapOf("tmdb" to 9.0, "imdb" to 6.0)
        }

        test("a file comes before the provider, at once and after a refresh") {
            write(movie)
            save(MOVIE, nfo) shouldBe NfoChange.APPLIED
            assertMerged()
            save(MOVIE, nfo) shouldBe NfoChange.NONE
            write(movie.copy(title = "New provider"))
            assertMerged()
        }

        test("what a user entered comes before the file") {
            write(movie)
            editor.edit(find(MOVIE), mapOf(MediaField.TITLE to "Mine", MediaField.SORT_TITLE to "Sorted"))
            save(MOVIE, nfo) shouldBe NfoChange.APPLIED
            write(movie)
            find(MOVIE).run { title to sortTitle } shouldBe ("Mine" to "Sorted")
            editor.edit(find(MOVIE), mapOf(MediaField.TITLE to null, MediaField.SORT_TITLE to null))
            assertMerged()
        }

        test("the provider is needed for what a file doesn't say any more") {
            write(movie)
            save(MOVIE, nfo)
            save(MOVIE, nfo.copy(title = "Changed")) shouldBe NfoChange.APPLIED
            find(MOVIE).title shouldBe "Changed"
            save(MOVIE, NfoTitle(title = "Only this")) shouldBe NfoChange.NEEDS_REFRESH
            write(movie)
            find(MOVIE).run { listOf(title, contentRating, sortTitle) } shouldBe listOf("Only this", "R", null)

            nfoMetadata.remove(find(MOVIE).id)
            write(movie)
            find(MOVIE).title shouldBe "Provider"
        }

        test("seasons and episodes have files of their own") {
            val show = ProviderRecord.TvShow(
                remoteId = RemoteId.parseOrThrow(SHOW),
                title = "Show",
                networks = listOf(TvNetwork("Network")),
                seasons = listOf(
                    ProviderRecord.TvSeason(
                        remoteId = RemoteId.parseOrThrow("$SHOW-1"),
                        showRemoteId = RemoteId.parseOrThrow(SHOW),
                        seasonNumber = 1,
                        title = "Season 1",
                        episodes = (1..2).map { number ->
                            ProviderRecord.TvEpisode(
                                remoteId = RemoteId.parseOrThrow("$SHOW-1-$number"),
                                showRemoteId = RemoteId.parseOrThrow(SHOW),
                                seasonNumber = 1,
                                episodeNumber = number,
                                title = "Episode $number",
                            )
                        },
                    ),
                ),
            )
            write(show)
            save(SHOW, NfoTitle(title = "File show", companies = listOf("File network", "Other"))) shouldBe NfoChange.APPLIED
            save("$SHOW-1", NfoTitle(title = "File season")) shouldBe NfoChange.APPLIED
            save("$SHOW-1-2", NfoTitle(title = "File episode", runtimeMinutes = 42)) shouldBe NfoChange.APPLIED
            repeat(2) {
                nfoMetadata
                    .describe(find(SHOW).id)
                    .shouldNotBeNull()
                    .title.companies shouldBe listOf("File network", "Other")
                find(SHOW).run { title to network } shouldBe ("File show" to "File network")
                find("$SHOW-1").title shouldBe "File season"
                find("$SHOW-1-1").title shouldBe "Episode 1"
                find("$SHOW-1-2").run { title to runtime } shouldBe ("File episode" to 42.minutes)
                write(show)
            }
        }

        test("the ids of networks stay when a file names them") {
            val networks = listOf(TvNetwork("HBO", 49, "US"), TvNetwork("Sky Atlantic", 1063, "GB"))
            val show = ProviderRecord.TvShow(RemoteId.parseOrThrow(SHOW), "Show", networks = networks)

            fun stored() =
                db
                    .selectFrom(METADATA_NETWORK)
                    .orderBy(METADATA_NETWORK.POSITION)
                    .fetch()
                    .map { TvNetwork(it.name, it.tmdbId, it.originCountry) }
            write(show)
            save(SHOW, NfoTitle(companies = listOf("Own network", "sky  atlantic"))) shouldBe NfoChange.APPLIED
            repeat(2) {
                stored() shouldBe listOf(TvNetwork("Own network"), networks[1], networks[0])
                find(SHOW).network shouldBe "Own network"
                write(show)
            }
        }

        test("a title is described with everything that is shown") {
            write(movie)
            val entry = nfoMetadata.describe(find(MOVIE).id).shouldNotBeNull()
            entry.kind shouldBe NfoKind.MOVIE
            entry.ids.tmdb shouldBe 77
            entry.title.run { listOf(title, overview, contentRating, contentRatingCountry, runtimeMinutes) } shouldBe
                listOf("Provider", "Provider overview", "R", "US", 100)
            entry.title.genres shouldBe listOf("Drama")
            entry.title.credits
                .map { it.personName }
                .toSet() shouldBe setOf("Known Actor", "Other Actor", "Director", "Author")
            entry.title.ratings.map { it.source } shouldBe listOf("imdb", "tmdb")
        }

        test("a show is described with all ids that are known") {
            val ids = ExternalIds(tmdb = 1920, imdb = "tt0098936", tvdb = 70533)
            val remoteId = RemoteId.parseOrThrow(SHOW)
            write(ProviderRecord.TvShow(remoteId, "Show", tmdbId = ids.tmdb, imdbId = ids.imdb, tvdbId = ids.tvdb))
            val entry = nfoMetadata.describe(find(SHOW).id).shouldNotBeNull()
            entry.ids shouldBe ids
            parseNfo(renderNfo(listOf(entry)))?.entries?.map { it.ids } shouldBe listOf(ids)
        }

        test("files are only written for the libraries where that was turned on") {
            val (first, second) = List(2) { LibraryDao(db).insertLibrary(MediaKind.MOVIE).id }
            nfoMetadata.isWritten(first) shouldBe false
            repeat(2) { nfoMetadata.setWritten(first, true) }
            nfoMetadata.isWritten(first) to nfoMetadata.isWritten(second) shouldBe (true to false)
            nfoMetadata.setWritten(first, false)
            nfoMetadata.isWritten(first) shouldBe false
        }

        test("a file with a cast comes before the voice actors, and dubs aren't written to files") {
            fun voice(
                name: String,
                language: String,
                anilistId: Int,
            ) = ProviderCredit(name, null, ProviderCreditType.CAST, "Aki", null, 0, null, anilistId, language, listOf(7))
            val voices = ProviderCast(listOf(voice("Original", "ja", 1), voice("Dub", "en", 2)), isComplete = true)
            val anime = movie.copy(originalLanguage = "ja", isAnime = true)
            write(anime)
            val id = find(MOVIE).id
            val remoteId = RemoteId.parseOrThrow(MOVIE)

            suspend fun findCast() = tagsDao.findCastAndCrewForMetadata(id).first.map { it.person.name to it.language }
            writer.writeCast(remoteId, id, voices)
            nfoMetadata
                .describe(id)
                .shouldNotBeNull()
                .title.credits
                .filter { it.type == ProviderCreditType.CAST }
                .map { it.personName } shouldBe listOf("Original")
            // It says nothing about the cast.
            save(MOVIE, nfo.copy(credits = nfo.credits.filter { it.type == ProviderCreditType.CREW }))
            findCast() shouldBe listOf("Original" to "ja", "Dub" to "en")
            save(MOVIE, nfo)
            findCast() shouldBe listOf("Known Actor" to null)
            writer.writeCast(remoteId, id, voices)
            write(anime)
            findCast() shouldBe listOf("Known Actor" to null)
        }
    })
