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
import anystream.models.api.SiteCredential
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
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
import io.ktor.http.HttpMethod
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
internal class FakeWeb(
    private val answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
) {
    val urls: MutableList<Url> = Collections.synchronizedList(mutableListOf())
    val files: MutableList<ReleaseFileRequest> = Collections.synchronizedList(mutableListOf())
    var file: suspend () -> DownloadSource = { DownloadSource.ofNzbFile(byteArrayOf(1)) }

    /** Names that lead into the own network. */
    var ownHosts = emptySet<String>()

    val sites = BuiltInReleaseProviders(
        MockEngine { request ->
            urls += request.url
            answer(request)
        },
        files = {
            countSiteRequest(isFile = true)
            files += it
            file()
        },
        hosts = { it in ownHosts },
        clock = ClockCheck(Clock.System),
    )

    fun open(
        id: String,
        key: String? = null,
    ): ReleaseProvider = open(id, listOfNotNull(key?.let { SiteCredential.API_KEY to it }).toMap())

    fun open(
        id: String,
        credentials: Map<SiteCredential, String>,
        change: ReleaseProviderConfig.() -> ReleaseProviderConfig = { this },
    ): ReleaseProvider {
        val site = sites.descriptions.single { it.routeId == id }
        return sites.create(site.routeId, ReleaseProviderConfig(site.addresses.first(), credentials).change())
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
            val client = createSiteClient(MockEngine { respond("", headers = answers.next()) }, { host, time -> times += host to time })
            repeat(4) { client.get("https://site.test/") }
            times shouldContainExactly
                listOf("site.test" to Instant.parse("2026-12-28T10:00:00Z"), "site.test" to Instant.parse("2026-12-28T10:01:00Z"))
        }

        test("all sites are described without asking them") {
            val web = FakeWeb { respond("") }
            val sites = web.sites.descriptions
            sites.map { it.routeId }.distinct() shouldHaveSize sites.size
            sites.filter { it.problem == null }.size shouldBeGreaterThan 600
            for (site in sites) {
                withClue(site.routeId) {
                    site.routeId.length shouldBeLessThan 25
                    site.addresses.isEmpty() shouldBe false
                    site.addresses.none { it.endsWith("/") } shouldBe true
                    site.signIns.isEmpty() shouldBe false
                    val credentials = site.signIns.first().associateWith { "name=value-$it" }
                    val config = ReleaseProviderConfig(site.addresses.last(), credentials)
                    web.sites.canSignIn(site.routeId, config, onlySearches = false) shouldBe true
                    web.sites.create(site.routeId, config).use { provider ->
                        provider.id shouldBe site.routeId
                        provider.name shouldBe site.name
                        provider.abilities.categories.isEmpty() && !provider.abilities.hasAllCategories shouldBe false
                    }
                }
            }
            web.urls.shouldBeEmpty()
            shouldThrow<IllegalArgumentException> {
                web.sites.create("other", ReleaseProviderConfig("https://site.test"))
            }
        }

        test("the sites that there were before still work the same way") {
            val sites = FakeWeb { respond("") }.sites
            val known = listOf("piratebay", "yts", "eztv", "1337x", "nyaa", "nzbgeek").map { sites.find(it).shouldNotBeNull() }
            known.map { it.routeId } shouldBe listOf("piratebay", "yts", "eztv", "1337x", "nyaa", "nzbgeek")
            known.all { site -> site.addresses.all { it.startsWith("https://") } } shouldBe true
            known.filter { it.needsKey }.map { it.routeId } shouldBe listOf("nzbgeek")
            known.filter { it.protocol == DownloadProtocol.USENET }.map { it.routeId } shouldBe listOf("nzbgeek")
            known.filter { !it.abilities.hasTextSearch }.map { it.routeId } shouldBe listOf("eztv")
            known.filter { it.abilities.secondsBetweenRequests == 3 }.map { it.routeId } shouldBe listOf("1337x", "nyaa")
            known.filter { it.abilities.hasOneLatestList }.map { it.routeId } shouldBe listOf("nyaa")
            mapOf("thepiratebay" to "piratebay", "nyaasi" to "nyaa", "13city-api" to "13city").forEach { (name, id) ->
                sites.find(name)?.routeId shouldBe id
            }
            sites.find("unknown").shouldBeNull()
        }

        test("a result has everything that the site knows") {
            val web = FakeWeb { respond(TORRENTS) }
            val site = web.open("piratebay")
            val query = query(ReleaseCategory.SHOWS, "Example Show") {
                season = 1
                episode = 2
                imdbId = "tt0000123"
            }
            val match = site.search(query).releases.single()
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

        test("the key is only a part of the request for the file") {
            val web = FakeWeb { respond(NZBS) }
            val site = web.open("nzbgeek", KEY)
            val match = site.search(query(ReleaseCategory.MOVIES) { imdbId = "tt0000123" }).releases.single()
            web.urls.single().parameters["imdbid"] shouldBe "0000123"
            match.id shouldBe "abc"
            match.detailsUrl.shouldBeNull()
            match.hasPassword shouldBe true
            match.grabs shouldBe 5
            match.link.shouldBeNull()
            match.reference.shouldNotBeNull() shouldNotContain KEY
            match.toString() shouldNotContain KEY
            site.open(match).protocol shouldBe ReleaseProtocol.USENET
            web.files.single().run {
                Url(address).parameters["apikey"] shouldBe KEY
                toString() shouldNotContain KEY
            }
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
            val match = site.search(query(ReleaseCategory.MOVIES, "Example Movie") { year = 2020 }).releases.single()
            match.infoHash.shouldBeNull()
            web.urls shouldHaveSize 1
            val link = site.open(match).magnetLink!!
            findMagnetHashes(link) shouldBe setOf(HASH)
            link shouldNotContain "192.168"

            // It was stored by an older server, and the site doesn't have it anymore.
            val gone = ReleaseMatch("6", "Gone").apply { this.link = "https://1337x.to/torrent/6/Gone/" }
            shouldThrow<ReleaseProviderException> { site.open(gone) }.problem shouldBe ReleaseProviderProblem.NOT_FOUND
        }

        test("a torrent file is loaded when there is no magnet link, and nothing else is accepted") {
            val web = FakeWeb { respond(FILE_ONLY_PAGE) }
            val site = web.open("nyaa")
            val match = site.search(query(ReleaseCategory.ANIME, "Example") { absoluteEpisode = 5 }).releases.single()
            web.urls.single().parameters["q"] shouldBe "Example 05"
            match.category shouldBe ReleaseCategory.ANIME
            web.file = { DownloadSource.ofTorrentFile("d8:announce17:http://10.0.0.1/a4:infod4:name1:aee".encodeToByteArray()) }
            site.open(match).torrentFile?.decodeToString() shouldBe "d4:infod4:name1:aee"
            web.file = { DownloadSource.ofTorrentFile(byteArrayOf(1)) }
            shouldThrow<ReleaseProviderException> { site.open(match) }.problem shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER
            web.files.first().run {
                address shouldBe "https://nyaa.si/download/1.torrent"
                method shouldBe HttpMethod.Get
            }
            web.file = { DownloadSource.ofMagnetLink("magnet:?xt=urn:btih:$HASH&ws=http://10.0.0.1/") }
            site.open(match).magnetLink shouldBe "magnet:?xt=urn:btih:$HASH"
            web.file = { DownloadSource.ofNzbFile(byteArrayOf(1)) }
            shouldThrow<ReleaseProviderException> { site.open(match) }.problem shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER
            shouldThrow<ReleaseProviderException> { site.open(ReleaseMatch("2", "Without a link")) }.problem shouldBe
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
                "piratebay" to query(ReleaseCategory.MOVIES, "Example") { page = 2 },
                "piratebay" to query(ReleaseCategory.MOVIES) { imdbId = "tt0000123" },
                "nzbgeek" to query(ReleaseCategory.SHOWS) { imdbId = "tt0000123" },
                "nzbgeek" to query(ReleaseCategory.MOVIES) { tvdbId = 123 },
                "nyaa" to query(ReleaseCategory.ANIME, " "),
            ).forEachIndexed { index, (id, query) ->
                withClue("$index $id") {
                    web
                        .open(id, KEY)
                        .search(query)
                        .releases
                        .shouldBeEmpty()
                }
            }
            web.urls.shouldBeEmpty()
        }

        test("a site that knows few ids is searched by name, although it could be asked for them") {
            val web = FakeWeb { respond("[]") }
            web.open("piratebay").run {
                abilities.findsImdbIds shouldBe false
                search(query(ReleaseCategory.MOVIES, "Example Movie") { imdbId = "tt0000123" })
            }
            web.urls
                .single()
                .parameters["q"]
                .orEmpty() shouldContain "Example Movie"
        }

        test("a movie that also has the id of a show is searched as a movie") {
            val web = FakeWeb { request -> respond(if ("apikey" in request.url.parameters) NZBS else NO_MOVIES) }
            val movie = query(ReleaseCategory.MOVIES) {
                imdbId = "tt0000123"
                tvdbId = 456
            }
            web.open("nzbgeek", KEY).search(movie).releases shouldHaveSize 1
            web.urls.single().parameters.run {
                get("t") shouldBe "movie"
                get("imdbid") shouldBe "0000123"
                get("tvdbid").shouldBeNull()
            }
            web.open("yts").run {
                canSearch(movie) shouldBe true
                search(movie)
            }
            web.urls shouldHaveSize 2
        }

        test("a secret is found in every text, and a short one only as a whole value") {
            val secrets = ReleaseProviderConfig(
                address = "https://site.test",
                credentials = mapOf(
                    SiteCredential.COOKIES to "uid=12345; sid=hidden+cookie",
                    SiteCredential.PIN to "7777",
                    SiteCredential.USERNAME to "someone",
                    SiteCredential.PASSKEY to "abc",
                ),
            ).findSecrets()
            listOf(
                "12345",
                "https://site.test/12345/file",
                "https://site.test/file?r=12345&id=1",
                """{"id":"12345"}""",
                "some hidden+cookie text",
                "https://site.test/?a=xhidden%2Bcookiex",
            ).forEach { withClue(it) { it.containsSecret(secrets) shouldBe true } }
            listOf(
                "9123456",
                "1234567",
                """{"id":"a12345","size":12345}""",
                "https://site.test/details.php?id=9123456",
                "7777",
                "someone",
                "abc",
            ).forEach { withClue(it) { it.containsSecret(secrets) shouldBe false } }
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
                // It has no account whose credentials could be entered again.
                findProblem(401) shouldBe ReleaseProviderProblem.BLOCKED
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
                web
                    .open("nyaa")
                    .search(query(ReleaseCategory.ANIME, "Example"))
                    .releases
                    .shouldBeEmpty()
                web.urls shouldHaveSize 3

                val broken = FakeWeb { respond("", HttpStatusCode.BadGateway) }
                shouldThrow<ReleaseProviderException> { broken.open("nyaa").search(query(ReleaseCategory.ANIME, "Example")) }
                broken.urls shouldHaveSize 3

                val blocked = FakeWeb { respond("", HttpStatusCode.Forbidden) }
                shouldThrow<ReleaseProviderException> { blocked.open("nyaa").search(query(ReleaseCategory.ANIME, "Example")) }
                blocked.urls shouldHaveSize 1
            }
        }

        test("a site can only redirect to itself, and says when it wants to send the server somewhere else") {
            suspend fun follow(location: String): List<String> {
                val web = FakeWeb {
                    if (addressOf(it) == "movies-api.accel.li/api/v2/list_movies.json") {
                        respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, location))
                    } else {
                        respond(NO_MOVIES)
                    }
                }
                val result = runCatching { web.open("yts").search(query(ReleaseCategory.MOVIES, "Example")) }
                if (web.urls.size == 1) {
                    // Another name at the same address isn't a new one.
                    (result.exceptionOrNull() as ReleaseProviderException).problem shouldBe
                        if ('@' in location) ReleaseProviderProblem.UNEXPECTED_ANSWER else ReleaseProviderProblem.MOVED
                } else {
                    result.getOrThrow().releases.shouldBeEmpty()
                }
                return web.urls.drop(1).map { it.toString() }
            }
            listOf("/list?a=b", "https://movies-api.accel.li/list?a=b").forEach {
                withClue(it) { follow(it) shouldBe listOf("https://movies-api.accel.li/list?a=b") }
            }
            listOf(
                // One of its other addresses, which a person can choose.
                "https://yts.bz/list",
                "https://www.movies-api.accel.li/list",
                "http://movies-api.accel.li/list",
                "https://movies-api.accel.li:8443/list",
                "https://a:b@movies-api.accel.li/list",
                "https://other.test/",
                "https://other.test/login",
                "http://192.168.1.1/",
                "http://localhost/",
                "file:///etc/passwd",
            ).forEach { withClue(it) { follow(it).shouldBeEmpty() } }
        }

        test("a site that redirects forever isn't followed forever") {
            var count = 0
            val web = FakeWeb { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/again/${count++}")) }
            runTest {
                shouldThrow<ReleaseProviderException> { web.open("nyaa").search(query(ReleaseCategory.ANIME, "Example")) }.problem shouldBe
                    ReleaseProviderProblem.UNEXPECTED_ANSWER
            }
            web.urls shouldHaveSize 4
        }

        test("a site is only asked for what it has, with the categories that its requests can have") {
            val row = """<tr><td><span>2026/12/01 10:00</span></td><td>Music</td><td><a href="/topics/view/1_example.html">Example OST</a></td>
                <td><a href="magnet:?xt=urn:btih:$HASH">Magnet</a></td><td>1GB</td><td>2</td><td>1</td><td>5</td></tr>"""
            val web = FakeWeb { respond("<!DOCTYPE html><html><body><table>$row</table></body></html>") }
            val anime = web.open("dmhy")
            for (category in ReleaseCategory.entries - ReleaseCategory.ANIME) {
                withClue(category) {
                    anime.canSearch(query(category, "Example")) shouldBe false
                    anime.search(query(category, "Example")).releases.shouldBeEmpty()
                    anime.findLatest(category, page = 1).releases.shouldBeEmpty()
                }
            }
            web.urls.shouldBeEmpty()
            runTest {
                // Whatever it is, the site has listed it.
                anime.search(query(ReleaseCategory.ANIME, "Example")).releases.map { it.title } shouldBe listOf("Example OST")
                anime.findLatest(ReleaseCategory.ANIME, page = 1).releases.map { it.title } shouldBe listOf("Example OST")
            }
            web.urls.map { it.parameters["sort_id"] } shouldBe listOf("0", "0")

            // A person can still search everything.
            anime.canSearch(query(null, "Example")) shouldBe true
            for (id in listOf("gay-torrents", "crackingpatching")) {
                val credentials = web.sites
                    .find(id)
                    .shouldNotBeNull()
                    .signIns
                    .first()
                    .associateWith { "name=value" }
                val site = web.open(id, credentials)
                withClue(id) {
                    listOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS, ReleaseCategory.ANIME).none {
                        site.canSearch(query(it, "Example")) || it in site.abilities.latestCategories
                    } shouldBe true
                }
            }
            val general = web.open("limetorrents")
            ReleaseCategory.entries.all { general.canSearch(query(it, "Example")) } shouldBe true
        }

        test("a site that has more than its requests can name is asked without a filter") {
            val row = """<tr class="ttable"><td><a href="details.php?id=7" title="Example Show S01E02">Ex...</a>
                <a href="browse.php?cat=1">category</a><a href="download.php/7/example.torrent">Download</a></td>
                <td><font color="green">Free</font></td><td></td><td>5</td><td></td><td>2026-02-01<br>08:00:00</td><td>2 GiB</td>
                <td>19</td><td>36</td><td>2</td></tr>"""
            for (id in listOf("thegeeks", "theoccult", "theplace", "theshow", "thevault")) {
                val web = FakeWeb { respond("<!DOCTYPE html><html><body><table>$row</table></body></html>") }
                val site = web.open(id, mapOf(SiteCredential.COOKIES to "name=value"))
                withClue(id) {
                    runTest {
                        site.search(query(ReleaseCategory.SHOWS, "Example Show")).releases.map { it.title } shouldBe
                            listOf("Example Show S01E02")
                        site.findLatest(ReleaseCategory.SHOWS, page = 1).releases.map { it.title } shouldBe listOf("Example Show S01E02")
                    }
                    site.search(query(ReleaseCategory.GAMES, "Example")).releases.shouldBeEmpty()
                    web.urls shouldHaveSize 2
                    web.urls.none { url -> url.parameters.names().any { it.startsWith("filter_cat") } } shouldBe true
                }
            }
        }

        test("a page with endless words or gaps is read in a short time") {
            val size = "1".repeat(PAGE_FILLER)
            val attribute = "a".repeat(PAGE_FILLER)
            measureTime {
                val web = FakeWeb { respond(LIST_PAGE.replace("1.4 GB", size)) }
                web.open("1337x").search(query(ReleaseCategory.MOVIES, "Example Movie")).releases shouldHaveSize 1
            } shouldBeLessThan 5.seconds
            measureTime {
                val web = FakeWeb { respond(NZBS.replace("<title>", "<title $attribute>")) }
                web.open("nzbgeek", KEY).search(query(ReleaseCategory.MOVIES, "Example Movie")).releases shouldHaveSize 1
            } shouldBeLessThan 5.seconds
            val long = "<a>" + "word ".repeat(1_000) + "9".repeat(5_000) + "</a>"
            shortenRuns(long.encodeToByteArray()).decodeToString() shouldBe "<a>" + "word ".repeat(1_000) + "9".repeat(500) + "</a>"
        }

        test("results with endless ids and addresses are left out") {
            val long = "x".repeat(400).let { "$it/$it/$it" }
            val web = FakeWeb { respond(NZBS.replace("""value="abc"""", """value="$long"""")) }
            web
                .open("nzbgeek", KEY)
                .search(query(ReleaseCategory.MOVIES, "Example Movie"))
                .releases
                .shouldBeEmpty()
        }

        test("every request counts, also redirects") {
            var count = 0
            val web = FakeWeb { request ->
                if (request.url.encodedPath == "/moved") {
                    respond(NO_MOVIES)
                } else {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/moved"))
                }
            }
            withContext(RequestCounter(isDownload = false, throwIfLimited = {}, count = { count++ })) {
                web.open("yts").search(query(ReleaseCategory.MOVIES, "Example Movie"))
            }
            web.urls shouldHaveSize 2
            // The first one was counted before.
            count shouldBe 1
        }
    })

private fun addressOf(request: HttpRequestData): String = request.url.host + request.url.encodedPath
