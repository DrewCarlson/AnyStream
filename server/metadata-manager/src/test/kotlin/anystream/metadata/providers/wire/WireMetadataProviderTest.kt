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
package anystream.metadata.providers.wire

import anystream.commands.WorkerOutcome
import anystream.commands.isRetriable
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderCast
import anystream.metadata.core.api.ProviderCollection
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderOrderEpisode
import anystream.metadata.core.api.ProviderOrders
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.core.api.ProviderReleaseDate
import anystream.metadata.core.api.QueriedEpisode
import anystream.metadata.testing.WireFixtures
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.ReleaseDateType
import anystream.models.RemoteId
import anystream.models.TvNetwork
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.EpisodeOrderSource
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.fullPath
import io.ktor.http.headersOf
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import wire.client.WireApiClient
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant

private const val ORDERS = """{"id":"show","tmdbId":1,"episodes":["a","b","c","x"],
    "defaultSeasons":[{"number":1,"episodes":[[1,0,2]]},{"number":2,"episodes":[[1,2,1]]}],
    "orders":[{"order":{"id":"dvd","name":"DVD","kind":"DVD","source":"tvdb","seasonCount":1,"episodeCount":3,"otherIds":["other-dvd"]},
    "seasons":[{"number":1,"episodes":[[1,2,1],[2,0,1],[3,3,1]]}]}],
    "extraEpisodes":[{"id":"x","tvdbId":7,"title":"Unaired"}],"alternativeTitles":{"0":"The Pilot"},"sources":[{"provider":"tvdb"}]}"""

/**
 * The DTO-only [WireMetadataProvider] does not write to the database and does
 * not download images. These tests assert it surfaces [ProviderRecord] DTOs,
 * routes errors through [WorkerOutcome.Failure], and never throws.
 */
class WireMetadataProviderTest :
    FunSpec({
        WireFixtures.verifyFixturesAvailable()

        val imageHttp = HttpClient(MockEngine { _ -> respond(byteArrayOf(), HttpStatusCode.OK, headersOf()) })
        val provider = WireMetadataProvider(WireFixtures.mockWireApi(), imageHttp)

        fun providerWith(engine: MockEngine) =
            WireMetadataProvider(
                WireApiClient(
                    HttpClient(engine) {
                        expectSuccess = true
                        defaultRequest { url("http://wire.test/") }
                    },
                ),
                imageHttp,
            )

        fun providerWithFixture(
            name: String,
            change: (JsonObject) -> Map<String, JsonElement>,
        ): WireMetadataProvider {
            val json = WireFixtures::class.java.getResource("/wire/$name.json")!!.readText()
            val changed = JsonObject(change(Json.parseToJsonElement(json).jsonObject)).toString()
            val client = HttpClient(
                MockEngine { _ -> respond(changed, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json")) },
            ) { defaultRequest { url("http://wire.test/") } }
            return WireMetadataProvider(WireApiClient(client), imageHttp)
        }

        test("id and supported media kinds") {
            provider.id.value shouldBe "wire"
            provider.mediaKinds shouldBe setOf(MediaKind.MOVIE, MediaKind.TV)
        }

        test("search by remoteId returns single ProviderMatch with the wire RemoteId") {
            val result = provider
                .search(
                    ProviderQuery(
                        mediaKind = MediaKind.MOVIE,
                        remoteId = RemoteId.parseOrThrow("wire:movie:77"),
                    ),
                ).shouldBeInstanceOf<WorkerOutcome.Success<List<*>>>()
            result.value.shouldHaveSize(1)
        }

        test("ids of other sites are compared with those of the search results") {
            suspend fun search(
                ids: ExternalIds,
                kind: MediaKind = MediaKind.MOVIE,
                text: String? = "Memento",
            ): List<RemoteId> =
                provider
                    .search(ProviderQuery(kind, text = text, externalIds = ids))
                    .shouldBeInstanceOf<WorkerOutcome.Success<List<ProviderMatch>>>()
                    .value
                    .map { it.remoteId }

            val memento = listOf(RemoteId.parseOrThrow("wire:movie:77"))
            search(ExternalIds(tmdb = 77), text = null) shouldBe memento
            search(ExternalIds(imdb = "tt0209144")) shouldBe memento
            search(ExternalIds(imdb = "tt0209144"), text = null) shouldBe emptyList()
            search(ExternalIds(imdb = "tt0000001")) shouldBe emptyList()
            search(ExternalIds(tvdb = 1), MediaKind.TV) shouldBe emptyList()
            search(ExternalIds(tmdb = 250307), MediaKind.TV) shouldBe listOf(RemoteId.parseOrThrow("wire:tv:250307"))
        }

        test("a movie is found by its name in another country") {
            val memento = WireFixtures::class.java.getResource("/wire/movie-memento.json")!!.readText()

            fun movie(
                id: Int,
                title: String,
                year: Int,
                alternativeTitles: String = "[]",
                translations: String = "[]",
            ): String {
                val changes = mapOf(
                    "tmdbId" to JsonPrimitive(id),
                    "title" to JsonPrimitive(title),
                    "originalTitle" to JsonPrimitive(title),
                    "year" to JsonPrimitive(year),
                    "alternativeTitles" to Json.parseToJsonElement(alternativeTitles),
                    "translations" to Json.parseToJsonElement(translations),
                )
                return JsonObject(Json.parseToJsonElement(memento).jsonObject + changes).toString()
            }

            val results =
                """{"query":"","movies":[{"tmdbId":389865,"title":"The 47 Masterless Samurai","year":1959},
                {"tmdbId":64686,"title":"47 Ronin","year":2013},{"tmdbId":44662,"title":"Chûshingura","year":1962}]}"""

            suspend fun search(chushingura: String): ProviderMatch {
                val client = HttpClient(
                    MockEngine { request ->
                        val body = when (val path = request.url.encodedPath) {
                            "/search" -> results
                            "/movie/44662" -> chushingura
                            "/movie/389865" -> movie(389865, "The 47 Masterless Samurai", 1959)
                            else -> error("Unexpected request of $path")
                        }
                        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                    },
                ) { defaultRequest { url("http://wire.test/") } }
                return WireMetadataProvider(WireApiClient(client), imageHttp)
                    .search(ProviderQuery(MediaKind.MOVIE, text = "47 Samurai", year = 1962, firstResultOnly = true))
                    .shouldBeInstanceOf<WorkerOutcome.Success<List<ProviderMatch>>>()
                    .value
                    .single()
            }

            val name = """[{"title":"47 Samurai","type":"Variation","language":"en"}]"""
            val translation = """[{"title":"47 Samurai","language":"it-IT"},{"title":null,"language":"de-DE"}]"""
            listOf(
                movie(44662, "Chûshingura", 1962, alternativeTitles = name),
                movie(44662, "Chûshingura", 1962, translations = translation),
            ).forEach { json ->
                val match = search(json)
                match.title shouldBe "Chûshingura"
                match.otherTitles shouldBe listOf("47 Samurai")
            }
            search(movie(44662, "Chûshingura", 1962)).title shouldBe "The 47 Masterless Samurai"
        }

        /** Shows of the service by their id, each season with the titles of its episodes. */
        fun show(
            id: Int,
            title: String,
            year: Int,
            seasons: Map<Int, List<String>>,
        ): String {
            val episodes = seasons.map { (season, titles) ->
                val items = titles.mapIndexed { index, episode ->
                    """{"id":"$id-$season-$index","tmdbId":${id * 100 + season * 10 + index},"seasonNumber":$season,
                    "episodeNumber":${index + 1},"title":"$episode","overview":""}"""
                }
                """{"id":"$id-$season","tmdbId":${id * 100 + season},"seasonNumber":$season,"title":"Season $season",
                "overview":"","episodes":[${items.joinToString()}]}"""
            }
            val changes = mapOf(
                "tmdbId" to JsonPrimitive(id),
                "title" to JsonPrimitive(title),
                "originalTitle" to JsonPrimitive(title),
                "year" to JsonPrimitive(year),
                "seasons" to Json.parseToJsonElement(episodes.toString()),
            )
            val fixture = WireFixtures::class.java.getResource("/wire/tv-pitt.json")!!.readText()
            return JsonObject(Json.parseToJsonElement(fixture).jsonObject + changes).toString()
        }

        test("of several shows with one name, the one with the episodes of the files is found") {
            val shows = mapOf(
                71365 to show(71365, "Battlestar Galactica", 2003, mapOf(1 to listOf("Night 1", "Night 2"))),
                1972 to show(
                    1972,
                    "Battlestar Galactica",
                    2004,
                    mapOf(1 to listOf("33", "Water", "Bastille Day", "Act of Contrition"), 2 to listOf("Scattered", "Valley of Darkness")),
                ),
                501 to show(501, "Battlestar Galactica", 1978, mapOf(1 to listOf("Saga of a Star World", "Lost Planet of the Gods"))),
            )
            val requested = mutableListOf<String>()

            suspend fun search(episodes: List<QueriedEpisode>): ProviderMatch {
                requested.clear()
                val client = HttpClient(
                    MockEngine { request ->
                        val path = request.url.encodedPath
                        requested += path
                        val body = if (path == "/search") {
                            """{"query":"","tvShows":[{"tmdbId":71365,"title":"Battlestar Galactica","year":2003},
                            {"tmdbId":1972,"title":"Battlestar Galactica","year":2004},
                            {"tmdbId":501,"title":"Battlestar Galactica","year":1978}]}"""
                        } else {
                            shows.getValue(path.substringAfterLast('/').toInt())
                        }
                        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                    },
                ) { defaultRequest { url("http://wire.test/") } }
                val query = ProviderQuery(MediaKind.TV, "Battlestar Galactica", year = 2003, firstResultOnly = true, episodes = episodes)
                return WireMetadataProvider(WireApiClient(client), imageHttp)
                    .search(query)
                    .shouldBeInstanceOf<WorkerOutcome.Success<List<ProviderMatch>>>()
                    .value
                    .single()
            }

            val files = listOf(QueriedEpisode(1, 2, "Water"), QueriedEpisode(1, 3, "Bastille Day"), QueriedEpisode(2, 1, "Scattered"))
            val match = search(files)
            match.remoteId shouldBe RemoteId.parseOrThrow("wire:tv:1972")
            match.isConfirmed shouldBe true
            match.isOnlyOfName shouldBe false

            // Nothing speaks against the first one, so the others aren't loaded.
            search(listOf(QueriedEpisode(1, 1))).remoteId shouldBe RemoteId.parseOrThrow("wire:tv:71365")
            requested shouldBe listOf("/search", "/tv/71365")
            search(listOf(QueriedEpisode(1, 1, "Night 1"), QueriedEpisode(1, 2, "Night 2"))).isConfirmed shouldBe true
            requested shouldBe listOf("/search", "/tv/71365")
        }

        test("a related show needs the titles of the files") {
            val unlimited = listOf("Initiation", "Kid Stuff", "Hawk and Dove", "Fearful Symmetry")
            val guests = List(6) { "Guest ${'A' + it}, Wayne Brady, Colin Mochrie" }
            val shows = mapOf(
                68837 to show(68837, "Justice League Action", 2016, mapOf(1 to listOf("Shazam Slam", "Classic Rock"))),
                1618 to show(1618, "Justice League", 2001, mapOf(1 to listOf("Secret Origins (1)", "Kid Stuff"))),
                84200 to show(84200, "Justice League Unlimited", 2004, mapOf(1 to unlimited)),
                64978 to show(64978, "Whose Line Is It Anyway?", 2013, mapOf(1 to listOf("Lauren Cohan"))),
                61018 to show(61018, "Whose Line Is It Anyway?", 1998, mapOf(1 to guests)),
            )

            suspend fun find(
                name: String,
                relatedTo: Int,
                vararg titles: String,
            ): Int? {
                val client = HttpClient(
                    MockEngine { request ->
                        val path = request.url.encodedPath
                        val body = if (path == "/search") {
                            val word = name.substringBefore(' ')
                            val names = mapOf(
                                68837 to "Justice League Action",
                                1618 to "Justice League",
                                84200 to "Justice League Unlimited",
                                64978 to "Whose Line Is It Anyway?",
                                61018 to "Whose Line Is It Anyway?",
                            ).filterValues { it.startsWith(word) }
                            val found = names.map { (id, title) -> """{"tmdbId":$id,"title":"$title","year":2000}""" }
                            """{"query":"","tvShows":[${found.joinToString()}]}"""
                        } else {
                            shows.getValue(path.substringAfterLast('/').toInt())
                        }
                        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                    },
                ) { defaultRequest { url("http://wire.test/") } }
                val query = ProviderQuery(
                    mediaKind = MediaKind.TV,
                    text = name,
                    firstResultOnly = true,
                    episodes = titles.mapIndexed { index, title -> QueriedEpisode(1, index + 1, title) },
                    relatedTo = RemoteId.parseOrThrow("wire:tv:$relatedTo"),
                )
                return WireMetadataProvider(WireApiClient(client), imageHttp)
                    .search(query)
                    .shouldBeInstanceOf<WorkerOutcome.Success<List<ProviderMatch>>>()
                    .value
                    .onEach { it.isConfirmed shouldBe true }
                    .singleOrNull()
                    ?.remoteId
                    ?.id
                    ?.toInt()
            }
            find("Justice League", 1618, "Initiation", "Hawk and Dove", "Kid Stuff", "Unknown") shouldBe 84200
            find("Justice League", 1618, "Fearful Symmetry") shouldBe 84200
            find("Justice League", 1618, "Kid Stuff") shouldBe null
            find("Justice League", 1618, "Initiation", "Other", "Another", "More", "Kid Stuff") shouldBe null
            val names = Array(6) { "Guest ${'A' + it}" }
            find("Whose Line Is It Anyway?", 64978, *names) shouldBe 61018
            find("Whose Line Is It Anyway?", 64978, *names.reversedArray()) shouldBe null
        }

        test("the current record of a show is requested, and waited for when Wire is still loading it") {
            val requested = mutableListOf<String>()
            var status = HttpStatusCode.OK
            val current = MockEngine { request ->
                requested += request.url.run { "$encodedPath?$encodedQuery" }
                respond(
                    show(1, "Current", 2020, mapOf(1 to listOf("New"))),
                    status,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
            val showId = RemoteId.parseOrThrow("wire:tv:1")
            providerWith(current)
                .fetchCurrent(showId)
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.TvShow>()
                .title shouldBe "Current"
            requested shouldBe listOf("/tv/1?refresh=true")
            for (notNow in listOf(HttpStatusCode.Accepted, HttpStatusCode.ServiceUnavailable)) {
                status = notNow
                providerWith(current).fetchCurrent(showId).shouldBeInstanceOf<WorkerOutcome.Failure.NotReady>()
            }
        }

        test("a title that is still loading is asked for again at the given time, and found then") {
            var isReady = false
            val requested = mutableListOf<String>()
            val waiting = providerWith(
                MockEngine { request ->
                    requested += request.url.encodedPath
                    if (isReady) {
                        val json = headersOf(HttpHeaders.ContentType, "application/json")
                        respond(show(1, "Ready", 2020, emptyMap()), HttpStatusCode.OK, json)
                    } else {
                        respond("", HttpStatusCode.Accepted, headersOf(HttpHeaders.RetryAfter, "60"))
                    }
                },
            )
            val showId = RemoteId.parseOrThrow("wire:tv:1")
            val before = Clock.System.now().toEpochMilliseconds()
            val outcome = waiting.fetch(showId).shouldBeInstanceOf<WorkerOutcome.Failure.NotReady>()
            (outcome.retryAt - before) shouldBeGreaterThanOrEqualTo 60_000
            outcome.isRetriable shouldBe true

            isReady = true
            // Until then nobody asks, also not with the search for another file.
            repeat(20) {
                waiting.fetch(showId).shouldBeInstanceOf<WorkerOutcome.Failure.NotReady>().retryAt shouldBe outcome.retryAt
                waiting.search(ProviderQuery(MediaKind.TV, remoteId = showId)).shouldBeInstanceOf<WorkerOutcome.Failure.NotReady>()
            }
            requested shouldBe listOf("/tv/1")
        }

        test("a user sees all results of a search, also those that Wire hasn't loaded yet") {
            val results = """{"query": "Movie", "movies": [
                {"tmdbId": 1, "title": "Ready", "year": 2001},
                {"tmdbId": 2, "title": "Loading", "year": 2002, "posterUrl": "http://image.test/2.jpg"},
                {"tmdbId": 3, "title": "Missing", "year": 2003}
            ]}"""
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val movie = WireFixtures::class.java.getResource("/wire/movie-memento.json")!!.readText()
            val searched = providerWith(
                MockEngine { request ->
                    when (request.url.encodedPath) {
                        "/search" -> respond(results, HttpStatusCode.OK, json)
                        "/movie/1" -> respond(movie, HttpStatusCode.OK, json)
                        "/movie/2" -> respond("{}", HttpStatusCode.Accepted, json)
                        else -> respond("", HttpStatusCode.NotFound)
                    }
                },
            )
            val query = ProviderQuery(MediaKind.MOVIE, text = "Movie")
            val matches = searched.search(query).shouldBeInstanceOf<WorkerOutcome.Success<List<ProviderMatch>>>().value
            matches.map { it.title } shouldBe listOf("Memento", "Loading")
            val loading = matches.last()
            loading.remoteId shouldBe RemoteId.parseOrThrow("wire:movie:2")
            loading.year shouldBe 2002
            loading.images.map { it.remoteUrl } shouldBe listOf("http://image.test/2.jpg")
        }

        test("fetch returns ProviderRecord.Movie with no DB side effects") {
            val outcome = provider.fetch(RemoteId.parseOrThrow("wire:movie:77"))
            val movie = outcome
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.Movie>()
            movie.title shouldBe "Memento"
            movie.tmdbId shouldBe 77
            movie.imdbId shouldBe "tt0209144"
        }

        test("fetch tv show returns full ProviderRecord.TvShow tree") {
            val outcome = provider.fetch(RemoteId.parseOrThrow("wire:tv:250307"))
            val show = outcome
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.TvShow>()
            show.title shouldBe "The Pitt"
            show.seasons shouldHaveSize 3
            show.seasons.flatMap { it.episodes } shouldHaveSize 30
        }

        test("fetch movie contains ratings, trailer and recommendations") {
            val movie = provider
                .fetch(RemoteId.parseOrThrow("wire:movie:77"))
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.Movie>()
            movie.tagline shouldBe "Some memories are best forgotten."
            movie.tmdbRating shouldBe 82
            movie.ratings shouldBe listOf(ProviderRating("tmdb", 8.199999809265137, 16073))
            movie.trailerId shouldBe "Rq9eM4ZXRgs"
            movie.collection shouldBe null
            movie.recommendations shouldHaveSize 20
            movie.recommendations.first() shouldBe RemoteId.parseOrThrow("wire:movie:579047")
        }

        suspend fun movieWith(vararg dates: Pair<String, String?>): ProviderRecord.Movie =
            providerWithFixture("movie-memento") { json ->
                val none = listOf("premiere", "theatricalRelease", "digitalRelease", "physicalRelease").associateWith { JsonNull }
                json + none + dates.associate { (name, value) -> name to (value?.let(Json::parseToJsonElement) ?: JsonNull) }
            }.fetch(RemoteId.parseOrThrow("wire:movie:77"))
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.Movie>()

        suspend fun releaseDate(vararg dates: Pair<String, String?>): Instant? = movieWith(*dates).releaseDate

        test("a movie has all its dates, without a country") {
            movieWith(
                "year" to "2026",
                "premiere" to "\"2026-01-20T00:00:00Z\"",
                "theatricalRelease" to "\"2026-03-01T00:00:00Z\"",
                "digitalRelease" to "\"2026-06-01T00:00:00Z\"",
            ).releaseDates shouldBe listOf(
                ProviderReleaseDate(ReleaseDateType.PREMIERE, LocalDate(2026, 1, 20)),
                ProviderReleaseDate(ReleaseDateType.CINEMA, LocalDate(2026, 3, 1)),
                ProviderReleaseDate(ReleaseDateType.DIGITAL, LocalDate(2026, 6, 1)),
            )
            movieWith("year" to "2026").releaseDates shouldBe emptyList()
        }

        test("an old movie that comes back into cinemas isn't a new one") {
            movieWith("year" to "1926", "theatricalRelease" to "\"2026-11-14T00:00:00Z\"").releaseDates shouldBe
                listOf(ProviderReleaseDate(ReleaseDateType.OTHER, LocalDate(1926, 12, 31)))
        }

        test("a movie was released on its earliest date") {
            // Metropolis, as the provider returns it.
            releaseDate(
                "year" to "1927",
                "premiere" to "\"2010-04-01T00:00:00Z\"",
                "theatricalRelease" to "\"1927-01-10T00:00:00Z\"",
                "digitalRelease" to "\"2010-09-10T00:00:00Z\"",
                "physicalRelease" to "\"1984-10-13T00:00:00Z\"",
            ) shouldBe Instant.parse("1927-01-10T00:00:00Z")
        }

        test("a movie that only has dates of a later release uses its year") {
            val rerelease = "premiere" to "\"2026-11-14T00:00:00Z\""
            releaseDate("year" to "1926", rerelease) shouldBe Instant.parse("1926-01-01T00:00:00Z")
            // A festival can be in the year before.
            releaseDate("year" to "2025", rerelease) shouldBe Instant.parse("2026-11-14T00:00:00Z")
            releaseDate("year" to null, rerelease) shouldBe Instant.parse("2026-11-14T00:00:00Z")
            releaseDate("year" to "1926") shouldBe null
        }

        test("fetch show contains status, network and recommendations") {
            val show = provider
                .fetch(RemoteId.parseOrThrow("wire:tv:250307"))
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.TvShow>()
            show.status shouldBe "ReturningSeries"
            show.networks shouldBe listOf(TvNetwork("Max"))
            show.countries.shouldBeNull()
            show.trailerId shouldBe "ufR_08V38sQ"
            show.recommendations.first() shouldBe RemoteId.parseOrThrow("wire:tv:4588")
        }

        test("fetch movie maps its collection and one rating per site") {
            val movie = providerWithFixture("movie-memento") { json ->
                json + mapOf(
                    "collection" to Json.parseToJsonElement(
                        """{"id":"c","tmdbId":10,"name":"Memory Collection","overview":"","images":[],
                        "movies":[{"id":null,"tmdbId":78,"title":"Sequel"}]}""",
                    ),
                    "ratings" to Json.parseToJsonElement(
                        """[{"origin":"RottenTomatoes","type":"User","value":80,"count":5},
                        {"origin":"RottenTomatoes","type":"Critic","value":94,"count":180}]""",
                    ),
                )
            }.fetch(RemoteId.parseOrThrow("wire:movie:77"))
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.Movie>()
            movie.collection shouldBe
                ProviderCollection("wire:collection:10", "Memory Collection", listOf(RemoteId.parseOrThrow("wire:movie:78")))
            movie.ratings shouldBe listOf(ProviderRating("rottentomatoes", 94.0, 180))
        }

        test("fetch show prefers the complete list of networks over the legacy name") {
            val show = providerWithFixture("tv-pitt") { json ->
                json + (
                    "networks" to Json.parseToJsonElement(
                        """[{"name":"Max","tmdbId":1,"originCountry":"US"},{"name":"Other","tmdbId":2}]""",
                    )
                ) + ("originCountries" to Json.parseToJsonElement("""["GB","US"]"""))
            }.fetch(RemoteId.parseOrThrow("wire:tv:250307"))
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.TvShow>()
            show.networks shouldBe listOf(TvNetwork("Max", 1, "US"), TvNetwork("Other", 2))
            show.countries shouldBe listOf("GB", "US")
        }

        test("fetch show contains the specials") {
            val show = providerWithFixture("tv-pitt") { json ->
                val season = json
                    .getValue("seasons")
                    .jsonArray
                    .first()
                    .jsonObject
                json + ("seasons" to JsonArray(listOf(JsonObject(season + ("seasonNumber" to JsonPrimitive(0))))))
            }.fetch(RemoteId.parseOrThrow("wire:tv:250307"))
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.TvShow>()
            show.seasons.single().remoteId shouldBe RemoteId.parseOrThrow("wire:tv:250307-0")
            show.seasons
                .single()
                .episodes
                .first()
                .seasonNumber shouldBe 0
        }

        suspend fun WireMetadataProvider.findImages(
            id: String,
            rootId: String = id,
        ) = findImages(RemoteId.parseOrThrow(id), RemoteId.parseOrThrow(rootId))

        test("all pictures of movies, shows, seasons and episodes are found") {
            val requested = mutableListOf<String>()
            val client = HttpClient(
                MockEngine { request ->
                    requested += request.url.encodedPath
                    respond(
                        """{"images":[
                        {"type":"Poster","url":"https://x/original/p.jpg","thumbnailUrl":"https://x/w300/p.jpg","width":2000,"height":3000,
                        "language":"de","rating":8.0,"ratingCount":3,"source":"tmdb"},
                        {"type":"Backdrop","url":"https://x/original/b.jpg","language":null,"source":"tmdb"},
                        {"type":"Still","url":"https://x/original/s.jpg","source":"tmdb"},
                        {"type":"Logo","url":"https://x/original/l.svg","source":"tmdb"},
                        {"type":"Something new","url":"https://x/original/n.jpg","source":"tmdb"}]}""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                },
            ) { defaultRequest { url("http://wire.test/") } }
            val provider = WireMetadataProvider(WireApiClient(client), imageHttp)
            provider
                .findImages("wire:movie:77")
                .shouldBeInstanceOf<WorkerOutcome.Success<List<ProviderImageSource>>>()
                .value shouldBe listOf(
                ProviderImageSource(
                    remoteUrl = "https://x/original/p.jpg",
                    imageType = ImageType.POSTER,
                    thumbnailUrl = "https://x/w300/p.jpg",
                    width = 2000,
                    height = 3000,
                    language = "de",
                ),
                ProviderImageSource("https://x/original/b.jpg", ImageType.BACKDROP),
                ProviderImageSource("https://x/original/s.jpg", ImageType.POSTER),
                ProviderImageSource("https://x/original/l.svg", ImageType.LOGO),
            )
            listOf("wire:tv:1", "wire:tv:1-0", "wire:tv:1-2-3").forEach { provider.findImages(it, rootId = "wire:tv:1") }
            // The records of the titles aren't loaded.
            requested shouldBe listOf("/movie/77/images", "/tv/1/images", "/tv/1/season/0/images", "/tv/1/season/2/episode/3/images")
        }

        test("an older service without lists of pictures still offers those of the record") {
            suspend fun find(
                id: String,
                rootId: String = id,
            ) = provider
                .findImages(id, rootId)
                .shouldBeInstanceOf<WorkerOutcome.Success<List<ProviderImageSource>>>()
                .value

            val movie = provider
                .fetch(RemoteId.parseOrThrow("wire:movie:77"))
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.Movie>()
            find("wire:movie:77") shouldBe movie.images
            val show = provider
                .fetch(RemoteId.parseOrThrow("wire:tv:250307"))
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.TvShow>()
            val season = show.seasons.first { it.images.isNotEmpty() }
            val episode = show.seasons.flatMap { it.episodes }.first { it.images.isNotEmpty() }
            find("wire:tv:250307") shouldBe show.images
            find(season.remoteId.canonical, "wire:tv:250307") shouldBe season.images
            find(episode.remoteId.canonical, "wire:tv:250307") shouldBe episode.images
        }

        test("a service that is busy or away is not the same as one without pictures") {
            val busy = HttpClient(MockEngine { respond("", HttpStatusCode.ServiceUnavailable) }) {
                defaultRequest { url("http://wire.test/") }
            }
            listOf(WireApiClient(busy), WireFixtures.wireApiThrowing(IOException("boom"))).forEach { api ->
                WireMetadataProvider(api, imageHttp)
                    .findImages("wire:movie:77")
                    .shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
            }
        }

        test("fetch waits when Wire can't be reached, and fails when it doesn't know the title") {
            val memento = RemoteId.parseOrThrow("wire:movie:77")
            WireMetadataProvider(WireFixtures.wireApiThrowing(IOException("boom")), imageHttp)
                .fetch(memento)
                .shouldBeInstanceOf<WorkerOutcome.Failure.NotReady>()
            providerWith(MockEngine { respond("", HttpStatusCode.NotFound) })
                .fetch(memento)
                .shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
        }

        /** A service that has the show 1 with the seasons in an order called "dvd", and doesn't know other orders. */
        fun orderService(
            isOld: Boolean = false,
            requested: MutableList<String> = mutableListOf(),
        ) = providerWith(
            MockEngine { request ->
                requested += request.url.fullPath
                val order = request.url.parameters["order"].takeUnless { isOld }
                val episode = """"tmdbId":5,"title":"Pilot""""
                val body = when {
                    request.url.encodedPath.endsWith("/orders") -> {
                        ORDERS.takeUnless { isOld }
                    }

                    order == null -> {
                        """{"tmdbId":1,"title":"Show","overview":"","seasons":[{"tmdbId":9,"seasonNumber":1,"episodes":
                        [{"seasonNumber":1,"episodeNumber":1,$episode}]}]}"""
                    }

                    order == "dvd" -> {
                        """{"tmdbId":1,"title":"Show","overview":"","order":"dvd","orders":[{"id":"dvd","name":"DVD","kind":"DVD",
                        "source":"tvdb","seasonCount":1,"episodeCount":1}],"orderSources":[{"provider":"tvdb","text":"Thanks","url":"https://tvdb.test"},
                        {"provider":"tmdb"}],"seasons":[{"tmdbId":0,"seasonNumber":4,"title":"Disc 4","episodes":[{"seasonNumber":4,"episodeNumber":2,
                        "defaultSeasonNumber":1,"defaultEpisodeNumber":1,$episode}]}]}"""
                    }

                    else -> {
                        return@MockEngine respond("", HttpStatusCode.BadRequest)
                    }
                }
                if (body == null) return@MockEngine respond("", HttpStatusCode.NotFound)
                respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            },
        )

        suspend fun WireMetadataProvider.fetchShow(order: String): ProviderRecord.TvShow =
            fetchInOrder(RemoteId.parseOrThrow("wire:tv:1"), order)
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.TvShow>()

        test("episodes keep the id of their default number in another order") {
            val show = orderService().fetchShow("dvd")
            show.order shouldBe "dvd"
            show.orderSources shouldBe listOf(EpisodeOrderSource("tvdb", "Thanks", "https://tvdb.test"))
            val season = show.seasons.single()
            season.run { Triple(seasonNumber, title, tmdbId) } shouldBe Triple(4, "Disc 4", null)
            season.episodes.single().run {
                remoteId.canonical shouldBe "wire:tv:1-1-1"
                (seasonNumber to episodeNumber) shouldBe (4 to 2)
            }
        }

        test("without the order, the show comes back in the default one") {
            val requested = mutableListOf<String>()
            orderService(requested = requested).fetchShow("gone").run {
                order shouldBe null
                seasons.single().tmdbId shouldBe 9
            }
            requested shouldBe listOf("/tv/1?order=gone", "/tv/1")
            orderService(isOld = true).fetchShow("dvd").run {
                order shouldBe null
                seasons.single().seasonNumber shouldBe 1
            }
        }

        test("the orders of a show have the episodes with their ids") {
            val showId = RemoteId.parseOrThrow("wire:tv:1")
            val orders = orderService()
                .findOrders(showId)
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderOrders?>>()
                .value
                .shouldNotBeNull()
            orders.default.run { listOf(id, seasonCount, episodeCount) } shouldBe listOf("default", 2, 3)
            val first = RemoteId.parseOrThrow("wire:tv:1-1-1")
            val dvd = orders.others.single()
            orders.find("other-dvd") shouldBe dvd
            dvd.kind shouldBe EpisodeOrderKind.DVD
            dvd.episodes shouldBe listOf(
                ProviderOrderEpisode(1, 1, RemoteId.parseOrThrow("wire:tv:1-2-1")),
                ProviderOrderEpisode(1, 2, first),
                ProviderOrderEpisode(1, 3, null, "Unaired"),
            )
            orders.otherTitles shouldBe mapOf(first to "The Pilot")
            orders.sources.map { it.source } shouldBe listOf("tvdb")

            orderService(isOld = true).findOrders(showId) shouldBe WorkerOutcome.Success(null)
            providerWith(MockEngine { respond("", HttpStatusCode.Accepted) })
                .findOrders(showId)
                .shouldBeInstanceOf<WorkerOutcome.Failure.NotReady>()
        }

        test("fetch rejects non-wire remoteIds with ProviderFailure") {
            provider
                .fetch(RemoteId.parseOrThrow("nfo:MOVIE:77"))
                .shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
        }

        test("the cast of anime has languages, characters and people without a TMDB id") {
            val requested = mutableListOf<String>()
            val cast = """{"cast":[{"character":"Aki","order":0,"language":"ja","characterIds":[7],
                "person":{"id":"p","tmdbId":5,"anilistId":50,"name":"Original","images":[]}},
                {"character":"Aki / Ren","order":0,"language":"en","characterIds":[7,8],"person":{"tmdbId":0,"anilistId":60,"name":"Dub",
                "images":[{"coverType":"Headshot","url":"https://images/dub.jpg"}]}},
                {"character":"Narrator","order":3,"person":{"tmdbId":6,"name":"Unknown"}}],"isComplete":false}"""
            val casts = providerWith(
                MockEngine { request ->
                    requested += request.url.run { "$encodedPath?$encodedQuery" }
                    respond(cast, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                },
            )
            val found = casts
                .findCast(RemoteId.parseOrThrow("wire:movie:77"), "de")
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderCast>>()
                .value
            casts.findCast(RemoteId.parseOrThrow("wire:tv:78"), "en")
            requested shouldBe listOf("/movie/77/cast?dubs=de", "/tv/78/cast?dubs=en")
            found.isComplete shouldBe false

            fun credit(
                name: String,
                character: String,
                order: Int,
            ) = ProviderCredit(name, type = ProviderCreditType.CAST, character = character, order = order)
            found.credits shouldBe listOf(
                credit("Original", "Aki", 0).copy(personTmdbId = 5, personAnilistId = 50, language = "ja", characterIds = listOf(7)),
                credit("Dub", "Aki / Ren", 0).copy(
                    personAnilistId = 60,
                    language = "en",
                    characterIds = listOf(7, 8),
                    profileImageUrl = "https://images/dub.jpg",
                ),
                credit("Unknown", "Narrator", 3).copy(personTmdbId = 6),
            )
        }

        test("an older service has no cast, and one that is loading is asked later") {
            val id = RemoteId.parseOrThrow("wire:movie:77")
            providerWith(MockEngine { respondError(HttpStatusCode.NotFound) }).findCast(id, "en") shouldBe WorkerOutcome.Success(null)
            providerWith(MockEngine { respondError(HttpStatusCode.Accepted) })
                .findCast(id, "en")
                .shouldBeInstanceOf<WorkerOutcome.Failure.NotReady>()
            providerWith(MockEngine { respondError(HttpStatusCode.InternalServerError) })
                .findCast(id, "en")
                .shouldBeInstanceOf<WorkerOutcome.Failure.NotReady>()
            // Without a request.
            provider.findCast(RemoteId.parseOrThrow("other:movie:77"), "en") shouldBe WorkerOutcome.Success(null)
        }

        test("the service says what is anime, older ones don't") {
            suspend fun isAnime(provider: MetadataProvider) =
                provider
                    .fetch(RemoteId.parseOrThrow("wire:movie:77"))
                    .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord.Movie>>()
                    .value.isAnime
            isAnime(provider) shouldBe null
            isAnime(providerWithFixture("movie-memento") { it + ("isAnime" to JsonPrimitive(true)) }) shouldBe true
        }
    })
