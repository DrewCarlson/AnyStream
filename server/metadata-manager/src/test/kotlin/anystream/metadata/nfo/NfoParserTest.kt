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

import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderRating
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

private fun parse(text: String): Nfo? = parseNfo(text.encodeToByteArray())

private fun parseMovie(content: String): NfoTitle =
    parse("<movie>$content</movie>")
        .shouldNotBeNull()
        .entries
        .single()
        .title

class NfoParserTest :
    FunSpec({
        test("a movie as Kodi writes it") {
            val nfo = parse(
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes" ?>
                <movie>
                    <title>Das Boot</title>
                    <originaltitle>Das Boot (1981)</originaltitle>
                    <sorttitle>Boot, Das</sorttitle>
                    <ratings>
                        <rating name="imdb" max="10" default="true"><value>8.4</value><votes>264,103</votes></rating>
                        <rating name="themoviedb" max="10"><value>8.1</value><votes>2100</votes></rating>
                        <rating name="metacritic" max="100"><value>86</value></rating>
                        <rating name="tomatometerallcritics" max="10"><value>9.8</value></rating>
                        <rating name="mine" max="10"><value>1</value></rating>
                    </ratings>
                    <plot>First line
                    second &amp; last</plot>
                    <tagline>When  the
                        hunters</tagline>
                    <runtime>149</runtime>
                    <mpaa>Rated R for war</mpaa>
                    <uniqueid type="tmdb" default="true">387</uniqueid>
                    <uniqueid type="imdb">tt0082096</uniqueid>
                    <genre>Drama</genre>
                    <genre>War / History</genre>
                    <studio>Bavaria Film</studio>
                    <credits>Lothar G. Buchheim</credits>
                    <director>Wolfgang Petersen</director>
                    <premiered>1981-09-16</premiered>
                    <year>1982</year>
                    <trailer>plugin://plugin.video.youtube/?action=play_video&amp;videoid=Rq9eM4ZXRgs</trailer>
                    <actor>
                        <name>Jürgen Prochnow</name>
                        <role>Der Alte</role>
                        <order>0</order>
                        <thumb>http://localhost/secret</thumb>
                        <tmdbid>920</tmdbid>
                    </actor>
                    <fileinfo><streamdetails><video><title>Track</title></video></streamdetails></fileinfo>
                </movie>
                """.trimIndent(),
            ).shouldNotBeNull()
            val movie = nfo.entries.single()
            movie.kind shouldBe NfoKind.MOVIE
            movie.year shouldBe 1981
            nfo.idsOf(NfoKind.MOVIE) shouldBe ExternalIds(tmdb = 387, imdb = "tt0082096")
            movie.title.copy(overview = null, ratings = emptyList()) shouldBe NfoTitle(
                title = "Das Boot",
                originalTitle = "Das Boot (1981)",
                sortTitle = "Boot, Das",
                tagline = "When the hunters",
                releaseDate = LocalDate(1981, 9, 16),
                contentRating = "R",
                runtimeMinutes = 149,
                trailerId = "Rq9eM4ZXRgs",
                genres = listOf("Drama", "War", "History"),
                companies = listOf("Bavaria Film"),
                credits = listOf(
                    ProviderCredit("Jürgen Prochnow", type = ProviderCreditType.CAST, character = "Der Alte", order = 0),
                    ProviderCredit("Wolfgang Petersen", type = ProviderCreditType.CREW, job = "DIRECTOR"),
                    ProviderCredit("Lothar G. Buchheim", type = ProviderCreditType.CREW, job = "WRITER"),
                ),
            )
            movie.title.overview
                .shouldNotBeNull()
                .lines()
                .map(String::trim) shouldBe listOf("First line", "second & last")
            movie.title.ratings.map { it.source to it.votes } shouldBe
                listOf("imdb" to 264_103, "tmdb" to 2_100, "metacritic" to null, "rottentomatoes" to null)
            movie.title.ratings.map { Math.round(it.value * 10) / 10.0 } shouldBe listOf(8.4, 8.1, 86.0, 98.0)
        }

        test("shows, seasons and files with several episodes") {
            val show = parse("<tvshow><title>24</title><tvdbid>76290</tvdbid><imdb_id>tt0285331</imdb_id></tvshow>").shouldNotBeNull()
            show.idsOf(NfoKind.SHOW) shouldBe ExternalIds(imdb = "tt0285331", tvdb = 76290)
            show.idsOf(NfoKind.MOVIE) shouldBe ExternalIds()

            val season = parse("<season><seasonnumber>2</seasonnumber><title>Day 2</title></season>").shouldNotBeNull().entries.single()
            season.kind to season.seasonNumber shouldBe (NfoKind.SEASON to 2)

            val episodes = parse(
                """
                <episodedetails><title>One</title><season>1</season><episode>1</episode><aired>2001-11-06</aired></episodedetails>
                <episodedetails><title>Two</title><season>1</season><episode>2</episode></episodedetails>
                """.trimIndent(),
            ).shouldNotBeNull().entries
            episodes.map { Triple(it.title.title, it.seasonNumber, it.episodeNumber) } shouldBe
                listOf(Triple("One", 1, 1), Triple("Two", 1, 2))
            episodes.first().title.releaseDate shouldBe LocalDate(2001, 11, 6)
        }

        test("links on their own or behind the elements tell the title") {
            parse("https://www.themoviedb.org/movie/387-das-boot\n")?.idsOf(NfoKind.MOVIE) shouldBe ExternalIds(tmdb = 387)
            parse("https://www.themoviedb.org/movie/387")?.idsOf(NfoKind.SHOW) shouldBe ExternalIds()
            parse("https://www.themoviedb.org/tv/1973")?.idsOf(NfoKind.SHOW) shouldBe ExternalIds(tmdb = 1973)
            parse("+----+\n| www.imdb.com/title/tt0082096/ |")?.idsOf(NfoKind.MOVIE) shouldBe ExternalIds(imdb = "tt0082096")
            parse("<movie><title>A</title></movie>\nhttps://www.themoviedb.org/movie/1")?.idsOf(NfoKind.MOVIE) shouldBe
                ExternalIds(tmdb = 1)
            parse("<movie><plot>Like imdb.com/title/tt0082096</plot></movie>")?.idsOf(NfoKind.MOVIE) shouldBe ExternalIds()
            parse("Ripped by nobody") shouldBe null
        }

        test("nothing outside of the file is read and no entity is expanded") {
            val secret = createTempFile("secret").apply { writeText("secret") }
            try {
                val attacks = mapOf(
                    "an external entity" to
                        """<!DOCTYPE movie [<!ENTITY x SYSTEM "${secret.toUri()}">]><movie><title>A&x;</title></movie>""",
                    "nested entities" to """<!DOCTYPE movie [<!ENTITY a "aaaa"><!ENTITY x "&a;&a;">]><movie><title>A&x;</title></movie>""",
                    "an external DTD" to """<!DOCTYPE movie SYSTEM "${secret.toUri()}"><movie><title>A&amp;x;</title></movie>""",
                )
                attacks.forEach { (name, text) ->
                    withClue(name) { parse(text)?.entries?.map { it.title.title } shouldBe listOf("A&x;") }
                }
                val include = """<xi:include xmlns:xi="http://www.w3.org/2001/XInclude" href="${secret.toUri()}" parse="text"/>"""
                parseMovie("<title>A$include</title>").title shouldBe "A"
                withClue("a DTD inside of the element") {
                    parse("""<movie><!DOCTYPE x [<!ENTITY y "z">]><title>A</title></movie>""") shouldBe null
                }
            } finally {
                secret.deleteExisting()
            }
        }

        test("large, broken and foreign files are ignored") {
            parse("<movie><title>A</title></movie>" + " ".repeat(MAX_NFO_BYTES)) shouldBe null
            parse("<movie><title>A</title>") shouldBe null
            parse("<movie><title>A</movie>") shouldBe null
            parse("<artist><name>A</name></artist>") shouldBe null
            parse("") shouldBe null
        }

        test("files that aren't quite XML are read") {
            parseMovie("<title>Tom & Jerry</title>").title shouldBe "Tom & Jerry"
            parseMovie("<title>A\u0001B</title>").title shouldBe "AB"
            parseMovie("<title><![CDATA[A & B]]></title>").title shouldBe "A & B"
        }

        test("other encodings are read") {
            val text = "<movie><title>Fünf Freunde</title></movie>"
            listOf(
                text.toByteArray(Charsets.ISO_8859_1),
                "<?xml version=\"1.0\" encoding=\"windows-1252\"?>$text".toByteArray(Charsets.ISO_8859_1),
                "\uFEFF$text".encodeToByteArray(),
                text.toByteArray(Charsets.UTF_16),
                // Some programs declare an encoding that they don't use.
                "<?xml version=\"1.0\" encoding=\"utf-16\"?>$text".encodeToByteArray(),
            ).forEach { bytes -> parseNfo(bytes)?.entries?.map { it.title.title } shouldBe listOf("Fünf Freunde") }
        }

        test("content ratings come with their country") {
            mapOf(
                "PG-13" to ("PG-13" to null),
                "TV-MA" to ("TV-MA" to null),
                "Rated NC-17" to ("NC-17" to null),
                "US:R" to ("R" to "US"),
                "DE:16 / USA:Rated R / UK:18" to ("R" to "US"),
                "UK:18" to ("18" to "GB"),
                "DE-16" to ("16" to "DE"),
                "Not Rated" to (null to null),
                "NR" to (null to null),
                "US:Approved" to (null to null),
                "Suitable to everybody who likes this movie" to (null to null),
            ).forEach { (text, expected) ->
                val movie = parseMovie("<title>A</title><mpaa>$text</mpaa>")
                withClue(text) { movie.contentRating to movie.contentRatingCountry shouldBe expected }
            }
        }

        test("values that can't be right are left out") {
            val movie = parseMovie(
                """
                <title>A</title><title/><premiered>0001-01-01</premiered><runtime>0</runtime><trailer>https://vimeo.com/1</trailer>
                <ratings><rating name="imdb" max="10"><value>0</value></rating><rating name="tmdb"><value>11</value></rating></ratings>
                <actor><role>Nobody</role></actor>
                """.trimIndent(),
            )
            movie shouldBe NfoTitle(title = "A")
        }

        test("a runtime is in minutes") {
            mapOf("95" to 95, "95 min" to 95, "95min." to 95, "1h 35m" to null, "01:35:00" to null).forEach { (text, minutes) ->
                withClue(text) { parseMovie("<title>A</title><runtime>$text</runtime>").runtimeMinutes shouldBe minutes }
            }
        }

        test("names with a lot of space in them don't take long").config(timeout = 20.seconds) {
            val space = " ".repeat(MAX_NFO_BYTES - 100)
            parseMovie("<genre>A${space}B / C</genre>").genres shouldBe listOf("A B", "C")
        }

        test("the scale of a rating is the one of its site") {
            parseMovie("""<ratings><rating name="imdb" max="100"><value>84</value></rating></ratings>""").ratings shouldBe
                listOf(ProviderRating("imdb", 8.4))
        }
    })
