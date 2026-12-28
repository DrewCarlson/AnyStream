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
package anystream.acquisition.provider

import anystream.acquisition.automation.ClockCheck
import anystream.acquisition.download.findMagnetHashes
import anystream.models.DownloadProtocol
import anystream.models.ReleaseProviderId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Collections
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTime

private const val HASH = "0123456789abcdef0123456789abcdef01234567"
private const val KEY = "hiddenKey123"

/** Takes far too long when the time grows with its square. */
private const val PAGE_FILLER = 60_000
private const val NO_MOVIES = """{"status":"ok","data":{"movie_count":0}}"""

private val TORRENTS = """[{"id":"7","name":"Example.Show.S01E02.1080p.WEB.H264-GRP","info_hash":"${HASH.uppercase()}","leechers":"3",
    "seeders":"12","num_files":"2","size":"1500000000","username":"someone","added":"1798000000","status":"vip","category":"208",
    "imdb":"tt0000123"}]"""

private val NZBS = """<?xml version="1.0" encoding="UTF-8"?>
    <rss version="2.0" xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/"><channel>
    <newznab:response offset="0" total="1"/>
    <item><title>Example.Movie.2020.1080p.WEB.H264-GRP</title><guid isPermaLink="true">https://nzb.test/details/abc</guid>
    <link>https://nzb.test/api?t=get&amp;id=abc&amp;apikey=$KEY</link><comments>https://nzb.test/details/abc?apikey=$KEY</comments>
    <enclosure url="https://nzb.test/api?t=get&amp;id=abc&amp;apikey=$KEY" length="1500000000" type="application/x-nzb"/>
    <newznab:attr name="category" value="2040"/><newznab:attr name="guid" value="abc"/><newznab:attr name="grabs" value="5"/>
    <newznab:attr name="password" value="1"/></item></channel></rss>"""

private const val LIST_PAGE = """<!DOCTYPE html><html><body><table class="table-list"><thead><tr><th>name</th></tr></thead><tbody>
    <tr><td class="coll-1 name"><a href="/sub/41/0/" class="icon"><i></i></a><a href="/torrent/5/Example-Movie-2020-1080p/">Example
    Movie 2020 1080p</a></td><td class="coll-2 seeds">12</td><td class="coll-3 leeches">3</td><td class="coll-date">Oct. 19th '21</td>
    <td class="coll-4 size">1.4 GB<span class="seeds">12</span></td></tr></tbody></table></body></html>"""

private val TORRENT_PAGE = """<!DOCTYPE html><html><body><ul><li>
    <a href="magnet:?xt=urn:btih:$HASH&amp;dn=Example+Movie+2020+1080p&amp;xs=http%3A%2F%2F192.168.1.1%2F">Magnet</a></li></ul>
    </body></html>"""

private val FILE_ONLY_PAGE = """<!DOCTYPE html><html><body><table class="torrent-list"><tbody><tr class="default">
    <td><a href="/?c=1_2" title="Anime">Anime</a></td><td colspan="2">
    <a href="/view/1" title="[Group] Example - 05 [1080p]">Example</a></td><td><a href="/download/1.torrent"></a></td><td>1 GiB</td><td data-timestamp="1798000000">2026</td>
    <td>4</td><td>1</td><td>9</td></tr></tbody></table></body></html>"""

private const val EMPTY_PAGE = "<!DOCTYPE html><html><body><h3>No results found</h3></body></html>"

/** Stands for all sites, and remembers what was asked. */
private class FakeWeb(
    private val answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
) {
    val urls: MutableList<Url> = Collections.synchronizedList(mutableListOf())
    val files = mutableListOf<String>()
    var file: () -> DownloadSource = { DownloadSource.ofNzbFile(byteArrayOf(1)) }

    /** Names that lead into the own network. */
    var ownHosts = emptySet<String>()

    val sites = BuiltInReleaseProviders(
        MockEngine { request ->
            urls += request.url
            answer(request)
        },
        files = {
            files += it
            file()
        },
        hosts = { it in ownHosts },
        clock = ClockCheck(Clock.System),
    )

    fun open(
        id: String,
        key: String? = null,
    ): ReleaseProvider {
        val site = sites.descriptions.single { it.id.value == id }
        return sites.create(site.id, ReleaseProviderConfig(site.addresses.first(), key))
    }
}

private fun query(
    category: ReleaseCategory?,
    text: String? = null,
    build: ReleaseQuery.() -> Unit = {},
) = ReleaseQuery(category).apply {
    this.text = text
    build()
}

class BuiltInReleaseProvidersTest :
    FunSpec({
        test("the time of a site is told, also from a cache") {
            val times = mutableListOf<Pair<String, Instant>>()
            val answers = listOf(
                headersOf(HttpHeaders.Date, "Mon, 28 Dec 2026 10:00:00 GMT"),
                headersOf(HttpHeaders.Date to listOf("Mon, 28 Dec 2026 10:00:00 GMT"), HttpHeaders.Age to listOf("60")),
                headersOf(HttpHeaders.Date, "yesterday"),
                headersOf(),
            ).iterator()
            val client = createSiteClient(MockEngine { respond("", headers = answers.next()) }, { host, time -> times += host to time }) {
                listOf(listOf("https://site.test"))
            }
            repeat(4) { client.get("https://site.test/") }
            times shouldContainExactly
                listOf("site.test" to Instant.parse("2026-12-28T10:00:00Z"), "site.test" to Instant.parse("2026-12-28T10:01:00Z"))
        }

        test("all sites are described without asking them") {
            val web = FakeWeb { respond("") }
            val sites = web.sites.descriptions
            sites.map { it.id.value } shouldContainExactly listOf("piratebay", "yts", "eztv", "1337x", "nyaa", "nzbgeek")
            sites.forEach { site ->
                withClue(site.id) {
                    site.addresses.all { it.startsWith("https://") && !it.endsWith("/") } shouldBe true
                    site.abilities.categories.isEmpty() shouldBe false
                    val provider = web.sites.create(site.id, ReleaseProviderConfig(site.addresses.last(), null))
                    provider.id shouldBe site.id.value
                    provider.name shouldBe site.name
                }
            }
            sites.filter { it.needsKey }.map { it.id.value } shouldBe listOf("nzbgeek")
            sites.filter { it.protocol == DownloadProtocol.USENET }.map { it.id.value } shouldBe listOf("nzbgeek")
            sites.filter { !it.abilities.hasTextSearch }.map { it.id.value } shouldBe listOf("eztv")
            sites.filter { it.abilities.secondsBetweenRequests == 3 }.map { it.id.value } shouldBe listOf("1337x", "nyaa")
            sites.filter { it.abilities.hasOneLatestList }.map { it.id.value } shouldBe listOf("nyaa")
            web.urls.shouldBeEmpty()
            shouldThrow<IllegalArgumentException> {
                web.sites.create(ReleaseProviderId("other"), ReleaseProviderConfig("https://site.test", null))
            }
        }

        test("a result has everything that the site knows") {
            val web = FakeWeb { respond(TORRENTS) }
            val site = web.open("piratebay")
            val query = query(ReleaseCategory.SHOWS, "Example Show") {
                season = 1
                episode = 2
                imdbId = "tt0000123"
            }
            val match = site.search(query).single()
            web.urls.single().parameters["q"] shouldBe "Example Show S01E02"
            match.run {
                id shouldBe "7"
                title shouldBe "Example.Show.S01E02.1080p.WEB.H264-GRP"
                category shouldBe ReleaseCategory.SHOWS
                infoHash shouldBe HASH
                sizeBytes shouldBe 1_500_000_000L
                seeders shouldBe 12
                leechers shouldBe 3
                fileCount shouldBe 2
                imdbId shouldBe "tt0000123"
                publishedAt shouldBe Instant.fromEpochSeconds(1798000000)
            }
            val source = site.open(match)
            findMagnetHashes(source.magnetLink!!) shouldBe setOf(HASH)
            web.urls shouldHaveSize 1
        }

        test("the key is only in the link") {
            val web = FakeWeb { respond(NZBS) }
            val site = web.open("nzbgeek", KEY)
            val match = site.search(query(ReleaseCategory.MOVIES) { imdbId = "tt0000123" }).single()
            web.urls.single().parameters["imdbid"] shouldBe "0000123"
            match.id shouldBe "abc"
            match.detailsUrl.shouldBeNull()
            match.hasPassword shouldBe true
            match.grabs shouldBe 5
            match.toString() shouldNotContain KEY
            match.link!! shouldContain KEY
            site.open(match).protocol shouldBe ReleaseProtocol.USENET
            web.files shouldBe listOf(match.link)
        }

        test("a link with an older key is only an old link") {
            val web = FakeWeb { respond(NZBS) }
            web.file = { throw ReleaseProviderException(ReleaseProviderProblem.LOGIN_REFUSED, "Refused") }
            val match = ReleaseMatch("abc", "Example").apply { link = "https://nzb.test/api?t=get&id=abc&apikey=$KEY" }
            shouldThrow<ReleaseProviderException> { web.open("nzbgeek", "newKey").open(match) }.problem shouldBe
                ReleaseProviderProblem.NOT_FOUND
            shouldThrow<ReleaseProviderException> { web.open("nzbgeek", KEY).open(match) }.problem shouldBe
                ReleaseProviderProblem.LOGIN_REFUSED
        }

        test("the page of a torrent is only loaded when it was chosen") {
            val web = FakeWeb { request ->
                when {
                    request.url.encodedPath.startsWith("/torrent/5/") -> respond(TORRENT_PAGE)
                    request.url.encodedPath.startsWith("/torrent/") -> respond("", HttpStatusCode.NotFound)
                    else -> respond(LIST_PAGE)
                }
            }
            val site = web.open("1337x")
            val match = site.search(query(ReleaseCategory.MOVIES, "Example Movie") { year = 2020 }).single()
            match.infoHash.shouldBeNull()
            web.urls shouldHaveSize 1
            val link = site.open(match).magnetLink!!
            findMagnetHashes(link) shouldBe setOf(HASH)
            link shouldNotContain "192.168"

            val gone = ReleaseMatch("6", "Gone").apply { this.link = "https://1337x.to/torrent/6/Gone/" }
            shouldThrow<ReleaseProviderException> { site.open(gone) }.problem shouldBe ReleaseProviderProblem.NOT_FOUND
        }

        test("a torrent file is loaded when there is no magnet link, and nothing else is accepted") {
            val web = FakeWeb { respond(FILE_ONLY_PAGE) }
            val site = web.open("nyaa")
            val match = site.search(query(ReleaseCategory.ANIME, "Example") { absoluteEpisode = 5 }).single()
            web.urls.single().parameters["q"] shouldBe "Example 05"
            match.category shouldBe ReleaseCategory.ANIME
            web.file = { DownloadSource.ofTorrentFile("d8:announce17:http://10.0.0.1/a4:infod4:name1:aee".encodeToByteArray()) }
            site.open(match).torrentFile?.decodeToString() shouldBe "d4:infod4:name1:aee"
            web.file = { DownloadSource.ofTorrentFile(byteArrayOf(1)) }
            shouldThrow<ReleaseProviderException> { site.open(match) }.problem shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER
            web.files.first() shouldBe "https://nyaa.si/download/1.torrent"
            web.file = { DownloadSource.ofMagnetLink("magnet:?xt=urn:btih:$HASH&ws=http://10.0.0.1/") }
            site.open(match).magnetLink shouldBe "magnet:?xt=urn:btih:$HASH"
            web.file = { DownloadSource.ofNzbFile(byteArrayOf(1)) }
            shouldThrow<ReleaseProviderException> { site.open(match) }.problem shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER
            shouldThrow<ReleaseProviderException> { site.open(ReleaseMatch("1", "Without a link")) }.problem shouldBe
                ReleaseProviderProblem.NOT_FOUND
        }

        test("sites aren't asked for something that they can't have") {
            val web = FakeWeb { respond("") }
            listOf(
                "yts" to query(ReleaseCategory.SHOWS, "Example"),
                "yts" to query(null, "Example") { season = 1 },
                "eztv" to query(ReleaseCategory.SHOWS, "Example"),
                "eztv" to query(ReleaseCategory.SHOWS) { imdbId = "unknown" },
                "eztv" to query(ReleaseCategory.MOVIES) { imdbId = "tt0000123" },
                "nyaa" to query(ReleaseCategory.ANIME) { imdbId = "tt0000123" },
                "piratebay" to query(ReleaseCategory.MOVIES) { imdbId = "tt0000123" },
                "piratebay" to query(ReleaseCategory.MOVIES, "Example") { page = 2 },
                "nzbgeek" to query(ReleaseCategory.SHOWS) { imdbId = "tt0000123" },
                "nzbgeek" to query(ReleaseCategory.MOVIES) { tvdbId = 123 },
                "nyaa" to query(ReleaseCategory.ANIME, " "),
            ).forEachIndexed { index, (id, query) ->
                withClue("$index $id") { web.open(id, KEY).search(query).shouldBeEmpty() }
            }
            web.urls.shouldBeEmpty()
        }

        test("every error has its name, and no address in its message") {
            suspend fun findError(answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): ReleaseProviderException {
                val site = FakeWeb(answer).open("nyaa")
                return shouldThrow { site.search(query(ReleaseCategory.ANIME, "hidden")) }
            }

            suspend fun findProblem(status: Int): ReleaseProviderProblem =
                findError { respond("hidden", HttpStatusCode.fromValue(status)) }.problem

            runTest {
                val offline = findError { throw IOException("Can't connect to https://nyaa.si/?q=hidden") }
                offline.problem shouldBe ReleaseProviderProblem.UNREACHABLE
                offline.stackTraceToString() shouldNotContain "q=hidden"
                findProblem(401) shouldBe ReleaseProviderProblem.LOGIN_REFUSED
                findProblem(403) shouldBe ReleaseProviderProblem.BLOCKED
                findProblem(404) shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER
                findProblem(451) shouldBe ReleaseProviderProblem.BLOCKED
                findProblem(502) shouldBe ReleaseProviderProblem.UNREACHABLE
                findError { respond("<html><body>Domain for sale</body></html>") }.problem shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER
                val limited = findError { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "120")) }
                limited.problem shouldBe ReleaseProviderProblem.LIMIT_REACHED
                limited.retryAfterSeconds shouldBe 120L
            }
        }

        test("only an error of the server is tried again") {
            runTest {
                var errors = 2
                val web = FakeWeb { if (errors-- > 0) respond("", HttpStatusCode.BadGateway) else respond(EMPTY_PAGE) }
                web.open("nyaa").search(query(ReleaseCategory.ANIME, "Example")).shouldBeEmpty()
                web.urls shouldHaveSize 3

                val broken = FakeWeb { respond("", HttpStatusCode.BadGateway) }
                shouldThrow<ReleaseProviderException> { broken.open("nyaa").search(query(ReleaseCategory.ANIME, "Example")) }
                broken.urls shouldHaveSize 3

                val blocked = FakeWeb { respond("", HttpStatusCode.Forbidden) }
                shouldThrow<ReleaseProviderException> { blocked.open("nyaa").search(query(ReleaseCategory.ANIME, "Example")) }
                blocked.urls shouldHaveSize 1
            }
        }

        test("a site can only redirect to itself and its other addresses") {
            suspend fun follow(location: String): List<String> {
                val web = FakeWeb {
                    if (addressOf(it) == "movies-api.accel.li/api/v2/list_movies.json") {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, location))
                    } else {
                        respond(NO_MOVIES)
                    }
                }
                val result = runCatching { web.open("yts").search(query(ReleaseCategory.MOVIES, "Example")) }
                if (web.urls.size == 1) {
                    (result.exceptionOrNull() as ReleaseProviderException).problem shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER
                } else {
                    result.getOrThrow().shouldBeEmpty()
                }
                return web.urls.drop(1).map { it.toString() }
            }
            listOf("https://yts.bz/list?a=b", "https://www.movies-api.accel.li/list").forEach {
                withClue(it) { follow(it) shouldBe listOf(it) }
            }
            follow("/list") shouldBe listOf("https://movies-api.accel.li/list")
            listOf(
                "http://192.168.1.1/",
                "http://localhost/",
                "https://other.test/",
                "https://nyaa.si/",
                "http://movies-api.accel.li/list",
                "https://movies-api.accel.li:8443/list",
                "https://a:b@movies-api.accel.li/list",
                "file:///etc/passwd",
            ).forEach { withClue(it) { follow(it).shouldBeEmpty() } }
        }

        test("a site that redirects forever isn't followed forever") {
            val web = FakeWeb { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/again")) }
            shouldThrow<ReleaseProviderException> { web.open("nyaa").search(query(ReleaseCategory.ANIME, "Example")) }.problem shouldBe
                ReleaseProviderProblem.UNEXPECTED_ANSWER
            web.urls shouldHaveSize 6
        }

        test("a page with endless words or gaps is read in a short time") {
            val size = "1".repeat(PAGE_FILLER)
            val attribute = "a".repeat(PAGE_FILLER)
            measureTime {
                val web = FakeWeb { respond(LIST_PAGE.replace("1.4 GB", size)) }
                web.open("1337x").search(query(ReleaseCategory.MOVIES, "Example Movie")) shouldHaveSize 1
            } shouldBeLessThan 5.seconds
            measureTime {
                val web = FakeWeb { respond(NZBS.replace("<title>", "<title $attribute>")) }
                web.open("nzbgeek", KEY).search(query(ReleaseCategory.MOVIES, "Example Movie")) shouldHaveSize 1
            } shouldBeLessThan 5.seconds
            val long = "<a>" + "word ".repeat(1_000) + "9".repeat(5_000) + "</a>"
            shortenRuns(long.encodeToByteArray()).decodeToString() shouldBe "<a>" + "word ".repeat(1_000) + "9".repeat(500) + "</a>"
        }

        test("results with endless ids and addresses are left out") {
            val long = "x".repeat(400).let { "$it/$it/$it" }
            val web = FakeWeb { respond(NZBS.replace("""value="abc"""", """value="$long"""")) }
            web.open("nzbgeek", KEY).search(query(ReleaseCategory.MOVIES, "Example Movie")).shouldBeEmpty()
        }

        test("every request counts, also redirects") {
            var count = 0
            val addresses = FakeWeb { respond("") }
                .sites.descriptions
                .single { it.id.value == "yts" }
                .addresses
                .map { Url(it).host }
            val web = FakeWeb { request ->
                if (request.url.host == addresses[0]) {
                    respond("", HttpStatusCode.Found, headersOf("Location", "https://${addresses[1]}${request.url.encodedPath}"))
                } else {
                    respond(NO_MOVIES)
                }
            }
            withContext(RequestCounter(throwIfLimited = {}, count = { count++ })) {
                web.open("yts").search(query(ReleaseCategory.MOVIES, "Example Movie"))
            }
            web.urls.map { it.host } shouldContain addresses[1]
            count shouldBe web.urls.size - 1
        }
    })

private fun addressOf(request: HttpRequestData): String = request.url.host + request.url.encodedPath
