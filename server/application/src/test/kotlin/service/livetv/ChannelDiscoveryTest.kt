/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.service.livetv

import anystream.db.TestLibrary
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.replaceTitleSearch
import anystream.db.tables.references.METADATA_COUNTRY
import anystream.db.tables.references.METADATA_NETWORK
import anystream.models.MetadataId
import anystream.models.TitleSearchInfoRow
import anystream.models.api.ChannelCatalog
import anystream.models.api.ChannelTemplate
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json

class ChannelDiscoveryTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val empty = ChannelCatalog(1, emptyList())
        val bundled = Json.decodeFromString<ChannelCatalog>(checkNotNull(javaClass.getResource("/channel-templates.json")).readText())

        fun addNetwork(
            show: MetadataId,
            name: String,
            tmdbId: Int? = null,
            country: String? = null,
        ) {
            db
                .insertInto(METADATA_NETWORK)
                .set(METADATA_NETWORK.METADATA_ID, show)
                .set(METADATA_NETWORK.POSITION, 0)
                .set(METADATA_NETWORK.NAME, name)
                .set(METADATA_NETWORK.TMDB_ID, tmdbId)
                .set(METADATA_NETWORK.ORIGIN_COUNTRY, country)
                .execute()
        }

        fun program(
            id: String,
            known: Map<String, String> = emptyMap(),
            genres: Set<String> = emptySet(),
            year: Int? = null,
            movie: Boolean = false,
        ): Program {
            val facets = titleFacets(known, genres, year, movie, age = null)
            val networks = facets.keys.mapNotNull { it.removePrefix(NETWORK_ID).toIntOrNull() }.toSet()
            return Program(id, id, id, id, 30 * MINUTE, movie, year = year, networks = networks, genres = genres, facets = facets)
        }

        suspend fun programs(shows: List<MetadataId>): List<Program> {
            val facets = db.channelFacets()
            return shows.map { program(it.value, facets[it].orEmpty()) }
        }

        test("a channel of a network keeps its shows when the network gets an id") {
            val shows = (1..2).map { library.addShow("show$it", mapOf(1 to 1)) }
            shows.forEach { addNetwork(it, "HBO") }
            val saved = discoverChannels(empty, programs(shows))
                .keys
                .single { it.category == "Networks" }
            db.deleteFrom(METADATA_NETWORK).where(METADATA_NETWORK.METADATA_ID.eq(shows[0])).execute()
            addNetwork(shows[0], "HBO", 49, "US")

            val refreshed = programs(shows)
            refreshed.all { it.matches(saved) } shouldBe true
            val cards = discoverChannels(empty, refreshed, setOf(saved.id)).filterKeys { it.category == "Networks" }
            cards.values.single() shouldBe 2
            val network = cards.keys.single()
            network.networks shouldBe setOf(49)
            refreshed.all { it.matches(network) } shouldBe true
        }

        test("a name finds the template of the catalog, but not a network with the same name and another id") {
            val template = ChannelTemplate("network-49", "HBO", networks = setOf(49), formats = setOf("Shows"), logoPath = "/hbo.png")
            val catalog = ChannelCatalog(1, listOf(template))
            val named = program("named", mapOf("network-name:hbo" to " hbo"))
            val other = program("other", mapOf("network:7" to "HBO", "network-name:hbo" to "HBO"))
            val found = discoverChannels(catalog, listOf(named)).entries.single { it.key.category == "Networks" }
            found.key.logoPath shouldBe "/hbo.png"
            found.value shouldBe 1
            named.matches(template) shouldBe true
            other.matches(template) shouldBe false
        }

        test("a name that several networks have stays a name until the id is known") {
            val catalog = ChannelCatalog(
                1,
                listOf(2, 18).map { ChannelTemplate("network-$it", "ABC", networks = setOf(it), formats = setOf("Shows")) },
            )
            val named = program("show", mapOf("network-name:abc" to "ABC"))
            val saved = discoverChannels(catalog, listOf(named)).keys.single { it.category == "Networks" }
            named.matches(saved) shouldBe true
            program("show", mapOf("network:2" to "ABC", "network-name:abc" to "ABC")).matches(saved) shouldBe true
        }

        test("a network that was renamed has one card, and another one only for shows without its id") {
            val template = ChannelTemplate("network-3186", "Max", networks = setOf(3186), formats = setOf("Shows"))
            val catalog = ChannelCatalog(1, listOf(template))
            val old = program("old", mapOf("network:3186" to "HBO Max", "network-name:hbo max" to "HBO Max"))

            fun findCards(vararg shows: Program) =
                discoverChannels(catalog, shows.toList()).filterKeys { it.category == "Networks" }.mapKeys { it.key.name }
            findCards(old) shouldBe mapOf("Max" to 1)
            val named = program("named", mapOf("network-name:hbo max" to "HBO Max"))
            findCards(old, named) shouldBe mapOf("Max" to 1, "HBO Max" to 2)
        }

        test("countries have their usual names") {
            val movie = library.addMovie("movie")
            listOf("HK", "MO", "US", "XC").forEach {
                db
                    .insertInto(METADATA_COUNTRY)
                    .set(METADATA_COUNTRY.METADATA_ID, movie)
                    .set(METADATA_COUNTRY.CODE, it)
                    .execute()
            }
            db.channelFacets().getValue(movie) shouldBe
                mapOf("country:HK" to "Hong Kong", "country:MO" to "Macao", "country:US" to "United States")
        }

        test("countries apply to movies and shows") {
            val british = mapOf("country:GB" to "United Kingdom")
            val comedy = setOf("Comedy")
            val show = program("show", british, comedy)
            val movie = program("movie", british, comedy, movie = true)
            val template = bundled.templates.single { it.id == "british-comedy" }
            show.matches(template) shouldBe true
            movie.matches(template) shouldBe true
            val country = discoverChannels(empty, listOf(show, movie)).keys.single { it.category == "Countries" }
            country.name shouldBe "United Kingdom"
            country.formats shouldBe setOf("Shows", "Movies")
        }

        test("a decade and a genre have one card for movies and shows together") {
            val movies = (1..3).map { program("movie$it", genres = setOf("Action"), year = 1985, movie = true) }
            val show = program("show", genres = setOf("Action & Adventure"), year = 1983)
            val found = discoverChannels(bundled, movies + show)
            found.filterKeys { it.allOf == setOf("decade:1980", "genre:action") }.mapKeys { it.key.name } shouldBe mapOf("80s Action" to 4)
            val names = found.keys.map { it.name }
            names shouldContain "Adventure"
            names shouldNotContain "Action & Adventure"
        }

        test("anime is decided like everywhere else and languages have a name") {
            suspend fun addMovie(
                id: String,
                language: String,
                isAnime: Boolean? = null,
            ) = library.addMovie(id).also {
                db.replaceTitleSearch(TitleSearchInfoRow(it, originalLanguage = language, providerIsAnime = isAnime), emptyList())
            }
            val anime = addMovie("anime", "jpn", isAnime = true)
            val cantonese = addMovie("cantonese", "cn")
            val silent = addMovie("silent", "xx")
            val facets = db.channelFacets()
            facets.getValue(anime)["theme:anime"] shouldBe "Anime"
            facets.getValue(anime)["language:ja"] shouldBe "Japanese"
            facets.getValue(cantonese) shouldBe mapOf("language:cn" to "Cantonese")
            facets[silent].orEmpty().keys.shouldBeEmpty()

            val known = mapOf("theme:anime" to "Anime", "language:ja" to "Japanese")
            val drawn = (1..3).map { program("$it", known, setOf("Anime", "Animation")) }
            val names = discoverChannels(bundled, drawn).keys.map { it.name }
            names.count { it == "Anime" } shouldBe 1
            names shouldNotContain "Japanese Animation"
        }
    })
