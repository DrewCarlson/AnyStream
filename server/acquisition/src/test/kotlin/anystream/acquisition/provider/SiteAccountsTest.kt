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

import anystream.acquisition.KnownSecrets
import anystream.acquisition.TestClock
import anystream.acquisition.tracking.ReversedSecrets
import anystream.db.ReleaseProviderDao
import anystream.db.bindTestDatabase
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.api.SiteCredential
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

internal const val TITLE = "Example.Movie.2020.1080p.WEB.H264-GRP"
internal const val FIRST_KEY = "first-hidden-key"
private const val SECOND_KEY = "second-hidden-key"
private val FIRST = ReleaseProviderId("nzbgeek")

/** An answer of an indexer, whose links have the key of the account. */
internal fun nzbs(
    key: String,
    id: String = "abc",
    title: String = TITLE,
) = """<?xml version="1.0" encoding="UTF-8"?>
    <rss version="2.0" xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/"><channel>
    <newznab:response offset="0" total="1"/>
    <item><title>$title</title><guid isPermaLink="true">https://nzb.test/details/$id</guid>
    <link>https://nzb.test/api?t=get&amp;id=$id&amp;apikey=$key</link>
    <enclosure url="https://nzb.test/api?t=get&amp;id=$id&amp;apikey=$key" length="1500000000" type="application/x-nzb"/>
    <newznab:attr name="category" value="2040"/><newznab:attr name="guid" value="$id"/></item></channel></rss>"""

internal const val NO_NZBS = """<?xml version="1.0" encoding="UTF-8"?>
    <rss version="2.0" xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/"><channel>
    <newznab:response offset="0" total="0"/></channel></rss>"""

private const val SHOP = """{"items":[{"id":7,"name":"$TITLE","size":2147483648,"seeders":18,"leechers":2,"category":32,
    "frileech":1,"free_button":"Only Upload","download_link":"download.php?id=7","added":"01.02.2026 12:34"}]}"""

internal val PRIVATE_TORRENT = "d8:announce40:https://tracker.test/0123456789/announce4:infod4:name1:a7:privatei1eee".encodeToByteArray()

internal fun movies(text: String = "Example Movie") = ReleaseQuery(ReleaseCategory.MOVIES).apply { this.text = text }

internal suspend fun ReleaseProvider.findOne(): ReleaseMatch = search(movies()).releases.single()

/** What is left of it after it was stored. */
internal fun ReleaseMatch.stored() =
    ReleaseMatch(id, title).also {
        it.reference = reference
        it.category = category
        it.sizeBytes = sizeBytes
        it.infoHash = infoHash
        it.imdbId = imdbId
    }

internal class SiteServer(
    private val db: DSLContext,
    answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
) {
    val requests = CopyOnWriteArrayList<HttpRequestData>()
    val web = FakeWeb { request ->
        requests += request
        answer(request)
    }
    val dao = ReleaseProviderDao(db)
    val clock = TestClock()
    val hidden = CopyOnWriteArrayList<String>()
    var providers = connect()

    fun connect() = StoredReleaseProviders(dao, web.sites, ReversedSecrets, KnownSecrets { hidden += it }, clock)

    suspend fun add(
        routeId: String,
        credentials: Map<SiteCredential, String>,
        id: ReleaseProviderId? = null,
        change: ReleaseProviderRow.() -> ReleaseProviderRow = { this },
    ): ReleaseProviderId {
        val accountId = id ?: providers.createId(routeId)
        val row = ReleaseProviderRow(
            id = accountId,
            routeId = routeId,
            isEnabled = true,
            priority = 25,
            minimumSeeders = 1,
            needsBothGoals = false,
            packNeedsBothGoals = false,
            multiLanguages = "[]",
        )
        dao.save(providers.withCredentials(row, credentials).change())
        providers.forget(accountId)
        return accountId
    }

    suspend fun addKey(
        key: String,
        id: ReleaseProviderId? = null,
        change: ReleaseProviderRow.() -> ReleaseProviderRow = { this },
    ) = add("nzbgeek", mapOf(SiteCredential.API_KEY to key), id, change)

    suspend fun open(id: ReleaseProviderId): ReleaseProvider = providers.find(id).shouldNotBeNull().provider

    /** Everything that is stored. */
    fun dump(): String =
        db.fetch("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE '%_fts%'").getValues(0).joinToString("\n") {
            db.fetch("SELECT * FROM \"$it\"").formatCSV()
        }
}

class SiteAccountsTest :
    FunSpec({
        val db by bindTestDatabase()

        fun findKey(request: HttpRequestData): String = checkNotNull(request.url.parameters["apikey"])

        context("two accounts of one site") {
            test("have their own keys, limits, problems and results") {
                val server = SiteServer(db) { request ->
                    val key = findKey(request)
                    if (key == SECOND_KEY) respond("", HttpStatusCode.Unauthorized) else respond(nzbs(key))
                }
                val first = server.addKey(FIRST_KEY)
                val second = server.addKey(SECOND_KEY)
                first shouldBe FIRST
                (second == first).shouldBeFalse()
                runTest {
                    val match = server.open(first).findOne()
                    shouldThrow<ReleaseProviderException> { server.open(second).findOne() }.problem shouldBe
                        ReleaseProviderProblem.LOGIN_REFUSED
                    server.requests.map(::findKey) shouldContainExactly listOf(FIRST_KEY, SECOND_KEY)
                    server.providers.findStatus(first).run {
                        problem.shouldBeNull()
                        searchCount shouldBe 1
                    }
                    server.providers.findStatus(second).problem shouldBe ProviderProblem.LOGIN_REFUSED
                    server.providers.findEnabled().associate { it.id to it.provider.name } shouldBe
                        mapOf(first to "NZBgeek", second to "NZBgeek 2")

                    // It was found with the other account, but its own key is used.
                    server.addKey("third-hidden-key", second)
                    server.open(second).open(match)
                    server.requests.map(::findKey).last() shouldBe "third-hidden-key"
                    Url(
                        server.web.files
                            .single()
                            .address,
                    ).parameters["apikey"] shouldBe "third-hidden-key"
                }
            }

            test("don't share cookies, also not those that the site sets") {
                val server = SiteServer(db) { request ->
                    val sent = request.headers[HttpHeaders.Cookie].orEmpty()
                    val answer = if ("sid=first" in sent) "first" else "second"
                    respond(SHOP, headers = headersOf(HttpHeaders.SetCookie, "token=of-$answer; Path=/"))
                }
                val first = server.add("ds-reloaded", mapOf(SiteCredential.COOKIES to "sid=first-value; uid=1"))
                val second = server.add("ds-reloaded", mapOf(SiteCredential.COOKIES to "sid=second-value"))
                runTest {
                    repeat(2) { listOf(first, second).forEach { server.open(it).findOne() } }
                }
                val sent = server.requests.map { request ->
                    request.headers[HttpHeaders.Cookie]
                        .orEmpty()
                        .split("; ")
                        .toSet()
                }
                sent shouldContainExactly listOf(
                    setOf("sid=first-value", "uid=1"),
                    setOf("sid=second-value"),
                    setOf("sid=first-value", "uid=1", "token=of-first"),
                    setOf("sid=second-value", "token=of-second"),
                )
            }
        }

        context("a stored release") {
            test("is opened with the key that the account has now, also after a restart") {
                val server = SiteServer(db) { request -> respond(nzbs(findKey(request))) }
                val id = server.addKey(FIRST_KEY)
                runTest {
                    val stored = server.open(id).findOne().stored()
                    stored.reference.shouldNotBeNull() shouldNotContain FIRST_KEY
                    server.addKey(SECOND_KEY, id)
                    server.providers = server.connect()
                    server.open(id).open(stored).protocol shouldBe ReleaseProtocol.USENET
                }
                server.requests.map(::findKey) shouldContainExactly listOf(FIRST_KEY, SECOND_KEY)
                Url(
                    server.web.files
                        .single()
                        .address,
                ).parameters["apikey"] shouldBe SECOND_KEY
            }

            test("counts as a search when it has to be found again, and its file as a download") {
                val server = SiteServer(db) { request -> respond(nzbs(findKey(request))) }
                val id = server.addKey(FIRST_KEY) { copy(downloadLimit = 2) }

                suspend fun counts() = server.providers.findStatus(id).run { searchCount to downloadCount }
                runTest {
                    val match = server.open(id).findOne()
                    server.open(id).open(match)
                    counts() shouldBe (1 to 1)
                    server.open(id).open(match.stored())
                    counts() shouldBe (2 to 2)
                    // Nothing is asked for a file that isn't allowed anymore.
                    shouldThrow<ReleaseProviderException> { server.open(id).open(match.stored()) }.problem shouldBe
                        ReleaseProviderProblem.LIMIT_REACHED
                    counts() shouldBe (2 to 2)
                }
            }

            test("is searched by its name when the page doesn't have it anymore") {
                var isGone = false
                val server = SiteServer(db) { request ->
                    val text = request.url.parameters["q"].orEmpty()
                    respond(if (isGone && "1080p" !in text) NO_NZBS else nzbs(FIRST_KEY, if (isGone) "other" else "abc"))
                }
                val id = server.addKey(FIRST_KEY)
                runTest {
                    val stored = server.open(id).findOne().stored()
                    isGone = true
                    server.open(id).open(stored)
                }
                server.requests shouldHaveSize 3
                Url(
                    server.web.files
                        .single()
                        .address,
                ).parameters["id"] shouldBe "other"
            }

            test("is gone when the site doesn't have it anymore, which isn't a problem of the site") {
                var isGone = false
                val server = SiteServer(db) { respond(if (isGone) NO_NZBS else nzbs(FIRST_KEY)) }
                val id = server.addKey(FIRST_KEY)
                runTest {
                    val stored = server.open(id).findOne().stored()
                    isGone = true
                    shouldThrow<ReleaseProviderException> { server.open(id).open(stored) }.problem shouldBe ReleaseProviderProblem.NOT_FOUND
                    server.providers
                        .findStatus(id)
                        .problem
                        .shouldBeNull()
                }
                server.web.files.shouldBeEmpty()
            }

            test("of an older server is found by its name, without its old link") {
                val server = SiteServer(db) { respond(nzbs(SECOND_KEY)) }
                val id = server.addKey(SECOND_KEY)
                val old = ReleaseMatch("abc", TITLE).apply { link = "https://nzb.test/api?t=get&id=abc&apikey=$FIRST_KEY" }
                runTest { server.open(id).open(old) }
                Url(
                    server.web.files
                        .single()
                        .address,
                ).parameters["apikey"] shouldBe SECOND_KEY
            }

            test("is found once more when its link has expired since") {
                val server = SiteServer(db) { respond(nzbs(FIRST_KEY)) }
                val id = server.addKey(FIRST_KEY)
                var count = 0
                server.web.file = {
                    if (count++ == 0) throw ReleaseProviderException(ReleaseProviderProblem.NOT_FOUND, "Gone")
                    DownloadSource.ofNzbFile(byteArrayOf(1))
                }
                runTest { server.open(id).run { open(findOne()) } }
                server.requests shouldHaveSize 2
                count shouldBe 2
            }
        }

        context("a file") {
            test("of a private site is loaded with its cookies, and stays as it is") {
                val server = SiteServer(db) { respond(SHOP) }
                val id = server.add("ds-reloaded", mapOf(SiteCredential.COOKIES to "sid=hidden-value")) { copy(userAgent = "Browser") }
                server.web.file = { DownloadSource.ofTorrentFile(PRIVATE_TORRENT) }
                runTest {
                    val match = server.open(id).findOne()
                    match.downloadFactor shouldBe 0.0
                    server.open(id).open(match).torrentFile shouldBe PRIVATE_TORRENT
                }
                server.web.files.single().run {
                    address shouldBe "https://ds-reloaded.com/download.php?id=7"
                    method shouldBe HttpMethod.Get
                    headers[HttpHeaders.Cookie] shouldBe "sid=hidden-value"
                    headers[HttpHeaders.UserAgent] shouldBe "Browser"
                }
            }

            test("can need a form") {
                val page = """<html><body><table class="torrents"><tr><td><a href="?cat=401">Movies</a></td><td>
                    <a href="details.php?id=7&amp;hit=1" title="$TITLE">$TITLE</a>
                    <form action="https://hdsky.me/download.php?id=7&amp;sign=abc" method="post"><input type="submit"></form></td><td>1</td>
                    <td><span title="2026-02-01 08:00:00">Yesterday</span></td><td>2.00 GB</td><td>18</td><td>2</td><td>10</td></tr>
                    </table></body></html>"""
                val server = SiteServer(db) { respond(page) }
                val id = server.add("hdsky", mapOf(SiteCredential.COOKIES to "sid=hidden-value"))
                server.web.file = { DownloadSource.ofTorrentFile(PRIVATE_TORRENT) }
                runTest { server.open(id).run { open(findOne()) } }
                server.web.files.single().run {
                    method shouldBe HttpMethod.Post
                    address shouldBe "https://hdsky.me/download.php?id=7&sign=abc"
                    headers.keys shouldBe setOf(HttpHeaders.Cookie, HttpHeaders.UserAgent, HttpHeaders.Referrer)
                }
            }

            test("from Usenet can need a name and a password") {
                val answer = nzbs("none").replace("https://nzb.test/api", "https://indexer.codeshy.com/api").replace("\"2040\"", "\"3010\"")
                val server = SiteServer(db) { respond(answer) }
                val account = mapOf(SiteCredential.USERNAME to "someone", SiteCredential.PASSWORD to "hidden-password")
                val id = server.add("headphones-vip", account)
                runTest {
                    val query = ReleaseQuery(ReleaseCategory.MUSIC).apply { text = "Example" }
                    val site = server.open(id)
                    site.open(site.search(query).releases.single()).protocol shouldBe ReleaseProtocol.USENET
                }
                server.web.files
                    .single()
                    .headers shouldBe
                    mapOf(HttpHeaders.Authorization to "Basic c29tZW9uZTpoaWRkZW4tcGFzc3dvcmQ=")
            }

            test("is one of several, which has to be chosen") {
                val details = """<div id="tabs"><div class="torrent_c"><div id="torrent_7_info"></div><div id="torrent_8_info"></div>
                    </div></div>"""
                val list = """<div class="searchitem"><h3><a href="/story/7">Film</a></h3></div>"""
                val server = SiteServer(db) { respond(if (it.url.encodedPath == "/story/7") details else list) }
                val id = server.add("anidub", mapOf(SiteCredential.COOKIES to "sid=hidden-value"))
                server.web.file = { DownloadSource.ofTorrentFile(PRIVATE_TORRENT) }
                val query = ReleaseQuery(ReleaseCategory.ANIME).apply { text = "Film" }
                runTest {
                    val match = server
                        .open(id)
                        .search(query)
                        .releases
                        .single()
                    for (release in listOf(match, match.stored())) {
                        shouldThrow<SeveralFilesException> { server.open(id).open(release) }.files.map { it.id } shouldBe listOf("7", "8")
                        server.open(id).open(release, "8")
                        shouldThrow<ReleaseProviderException> { server.open(id).open(release, "9") }.problem shouldBe
                            ReleaseProviderProblem.NOT_FOUND
                    }
                    // It isn't the fault of the site.
                    server.providers
                        .findStatus(id)
                        .problem
                        .shouldBeNull()
                }
                server.web.files.map { Url(it.address).parameters["id"] } shouldBe listOf("8", "8")
            }

            test("of a site that wants thanks needs the permission for them") {
                val definition = FakeWeb { respond("") }.sites.descriptions.first { it.needsThanks && !it.needsThanksComment }
                val server = SiteServer(db) { respond("") }
                val id = server.add(definition.routeId, definition.signIns.first().associateWith { "sid=hidden-value" })
                runTest {
                    shouldThrow<ReleaseProviderException> { server.open(id).open(ReleaseMatch("1", TITLE)) }.problem shouldBe
                        ReleaseProviderProblem.THANKS_NEEDED
                    server.providers.findStatus(id).run {
                        problem.shouldBeNull()
                        searchCount shouldBe 0
                        downloadCount shouldBe 0
                    }
                    server.providers
                        .find(id)
                        ?.rules
                        ?.needsThanks shouldBe true
                }
                server.requests.shouldBeEmpty()
            }
        }

        context("a site with an account that redirects") {
            fun HttpRequestData.cookies() =
                headers[HttpHeaders.Cookie]
                    .orEmpty()
                    .split("; ")
                    .toSet()

            fun MockRequestHandleScope.redirect(
                location: String,
                cookie: String? = null,
            ): HttpResponseData {
                val headers = listOfNotNull(HttpHeaders.Location to listOf(location), cookie?.let { HttpHeaders.SetCookie to listOf(it) })
                return respond("", HttpStatusCode.MovedPermanently, headersOf(*headers.toTypedArray()))
            }

            suspend fun SiteServer.addShop(cookies: String = "sid=hidden-value") =
                add("ds-reloaded", mapOf(SiteCredential.COOKIES to cookies), ReleaseProviderId("ds-reloaded"))

            test("to another of its pages is asked there with the same session, and each request counts") {
                val server = SiteServer(db) { request ->
                    if (request.url.encodedPath == "/moved") respond(SHOP) else redirect("/moved?search=Example", "token=new; Path=/")
                }
                val id = server.addShop()
                runTest {
                    server.open(id).findOne().title shouldBe TITLE
                    server.requests.map { it.url.encodedPathAndQuery }.last() shouldBe "/moved?search=Example"
                    server.requests.map { it.cookies() } shouldContainExactly
                        listOf(setOf("sid=hidden-value"), setOf("sid=hidden-value", "token=new"))
                    server.providers.findStatus(id).run {
                        problem.shouldBeNull()
                        searchCount shouldBe 2
                    }

                    // The page that it has moved to isn't asked when that would be one too many.
                    server.dao.save(checkNotNull(server.dao.find(id)).copy(searchLimit = 3))
                    shouldThrow<ReleaseProviderException> { server.open(id).findOne() }.problem shouldBe
                        ReleaseProviderProblem.LIMIT_REACHED
                    server.requests shouldHaveSize 3
                }
            }

            test("to another address isn't followed, and keeps its account") {
                listOf(
                    "https://other.test/",
                    "https://other.test/login.php",
                    "https://www.ds-reloaded.com/",
                    "http://ds-reloaded.com/",
                    "https://ds-reloaded.com:8443/",
                ).forEach { location ->
                    withClue(location) {
                        val server = SiteServer(db) { redirect(location) }
                        val id = server.addShop()
                        runTest {
                            shouldThrow<ReleaseProviderException> { server.open(id).findOne() }.problem shouldBe
                                ReleaseProviderProblem.MOVED
                            server.requests.map { it.url.host } shouldBe listOf("ds-reloaded.com")
                            server.providers.findStatus(id).run {
                                problem shouldBe ProviderProblem.MOVED
                                pausedUntil.shouldNotBeNull()
                                needsAttention.shouldBeFalse()
                            }
                        }
                    }
                }
            }

            test("to its login page is only asked again with new credentials") {
                val server = SiteServer(db) { request ->
                    if ("sid=expired" in request.cookies()) redirect("/login?returnto=%2Fselection.php") else respond(SHOP)
                }
                val id = server.addShop("sid=expired")
                runTest {
                    repeat(2) {
                        shouldThrow<ReleaseProviderException> { server.open(id).findOne() }.problem shouldBe
                            ReleaseProviderProblem.LOGIN_REFUSED
                    }
                    server.requests shouldHaveSize 1
                    server.providers.findStatus(id).run {
                        problem shouldBe ProviderProblem.LOGIN_REFUSED
                        pausedUntil.shouldBeNull()
                        needsAttention.shouldBeTrue()
                    }
                    server.addShop("sid=new-value")
                    server.open(id).findOne().title shouldBe TITLE
                }
            }

            test("to a login page although it needs no account isn't told to have refused one") {
                val server = SiteServer(db) { redirect("/login?returnto=%2F") }
                val id = server.add("nyaa", emptyMap())
                runTest {
                    val query = ReleaseQuery(ReleaseCategory.ANIME).apply { text = "Example" }
                    shouldThrow<ReleaseProviderException> { server.open(id).search(query) }.problem shouldBe ReleaseProviderProblem.BLOCKED
                    server.requests shouldHaveSize 1
                    server.providers.findStatus(id).run {
                        problem shouldBe ProviderProblem.BLOCKED
                        pausedUntil.shouldNotBeNull()
                        needsAttention.shouldBeFalse()
                    }
                }
            }
        }

        test("a site that only moved a page is followed with the account, but not endlessly") {
            for (isEndless in listOf(false, true)) {
                val server = SiteServer(db) { request ->
                    val isMoved = request.url.encodedPath == "/other"
                    if (isMoved && !isEndless) return@SiteServer respond("[]")
                    respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, if (isMoved) "/third" else "/other"))
                }
                val id = server.add("ds-reloaded", mapOf(SiteCredential.COOKIES to "sid=hidden-value"))
                runTest {
                    val problem = shouldThrowAny { server.open(id).findOne() } as? ReleaseProviderException
                    if (isEndless) problem?.problem shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER
                }
                server.requests.map { it.url.encodedPath } shouldBe
                    listOf("/selection.php", "/other") + if (isEndless) listOf("/third", "/other") else emptyList()
                server.providers.findStatus(id).searchCount shouldBe server.requests.size
                server.requests.forEach {
                    it.url.host shouldBe "ds-reloaded.com"
                    it.headers[HttpHeaders.Cookie] shouldBe "sid=hidden-value"
                }
            }
        }

        test("a site says when it can be asked again, and whether there is more") {
            var isLimited = false
            val server = SiteServer(db) {
                if (isLimited) {
                    respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "7200"))
                } else {
                    respond(nzbs(FIRST_KEY).replace("total=\"1\"", "total=\"500\""))
                }
            }
            val id = server.addKey(FIRST_KEY)
            runTest {
                server
                    .open(id)
                    .search(movies())
                    .hasMore
                    .shouldBeTrue()
                isLimited = true
                shouldThrow<ReleaseProviderException> { server.open(id).findOne() }.retryAfterSeconds shouldBe 7200L
                server.providers.findStatus(id).pausedUntil shouldBe server.clock.now() + 2.hours
                shouldThrow<ReleaseProviderException> { server.open(id).findOne() }
                server.requests shouldHaveSize 2
            }
        }

        test("nothing secret is stored or logged") {
            val appender = ListAppender<ILoggingEvent>().apply { start() }
            val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
            val level = root.level
            root.addAppender(appender)
            root.level = Level.TRACE
            try {
                var status = HttpStatusCode.OK
                val server = SiteServer(db) { request -> answerOthers(request) ?: respond(nzbs(findKey(request)), status) }
                val id = server.addKey(FIRST_KEY)
                val shop = server.add("ds-reloaded", mapOf(SiteCredential.COOKIES to "sid=hidden-cookie; uid=hidden-user"))
                val withPasskey = server.add("hellashut-api", mapOf(SiteCredential.PASSKEY to "hidden-passkey"))
                val withForm = server.add(
                    "letseed",
                    mapOf(SiteCredential.USERNAME to "someone", SiteCredential.PASSWORD to "hidden-password"),
                ) { copy(allowsThanks = true) }
                runTest {
                    val match = server.open(id).findOne()
                    server.open(id).open(match)
                    match.details() shouldNotContain FIRST_KEY
                    runCatching { server.open(shop).findOne() }
                    for (site in listOf(withPasskey, withForm)) {
                        val found = server.open(site).findOne()
                        server.web.file = { DownloadSource.ofTorrentFile(PRIVATE_TORRENT) }
                        server.open(site).open(found)
                        found.details() shouldNotContain "hidden-"
                        server.web.file = { error("Can't load ${server.web.files.last().address} with hidden-password") }
                        shouldThrow<ReleaseProviderException> { server.open(site).open(found.stored()) }
                            .stackTraceToString() shouldNotContain "hidden-"
                    }
                    listOf(HttpStatusCode.Unauthorized, HttpStatusCode.BadGateway).forEach {
                        status = it
                        server.providers.forget(id)
                        val error = shouldThrow<ReleaseProviderException> { server.open(id).findOne() }
                        error.stackTraceToString() shouldNotContain FIRST_KEY
                    }
                }
                val texts = appender.list.map { it.formattedMessage + it.throwableProxy?.message.orEmpty() } + server.dump()
                listOf(FIRST_KEY, "hidden-cookie", "hidden-user", "hidden-passkey", "hidden-password").forEach { secret ->
                    texts.filter { secret in it }.shouldBeEmpty()
                    server.hidden.any { it == secret }.shouldBeTrue()
                }
            } finally {
                root.level = level
                root.detachAppender(appender)
            }
        }

        test("a removed account ends its running request, and leaves the other one alone") {
            val started = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val server = SiteServer(db) { request ->
                if (findKey(request) == FIRST_KEY && started.complete(Unit)) answer.await()
                respond(nzbs(findKey(request)))
            }
            val first = server.addKey(FIRST_KEY)
            val second = server.addKey(SECOND_KEY)
            val site = server.open(first)
            val running = async { site.findOne() }
            started.await()
            val removing = async { server.providers.remove(first) }
            eventually(10.seconds) { server.providers.find(first).shouldBeNull() }
            removing.isCompleted.shouldBeFalse()
            answer.complete(Unit)
            running.await().title shouldBe TITLE
            removing.await().shouldNotBeNull().shouldBeEmpty()
            shouldThrow<ReleaseProviderException> { site.findOne() }.problem shouldBe ReleaseProviderProblem.NOT_FOUND
            server.dao.findAll().map { it.id } shouldBe listOf(second)
            server.dao.findStatuses().map { it.providerId } shouldBe emptyList()
            server.open(second).findOne()
            server.providers.remove(first).shouldBeNull()
            // It can be added again.
            server.addKey(FIRST_KEY) shouldBe first
            server.open(first).findOne()
        }

        test("a site that has another id now is found by its old one") {
            val server = SiteServer(db) { respond("[]") }
            val id = server.add("thepiratebay", emptyMap(), ReleaseProviderId("thepiratebay"))
            val gone = server.add("piratebay", emptyMap(), ReleaseProviderId("gone")) { copy(routeId = "a-site-of-later") }
            server.providers.start()
            server.dao.find(id)?.routeId shouldBe "piratebay"
            server.dao.find(gone)?.routeId shouldBe "a-site-of-later"
            server.providers.findEnabled().map { it.id } shouldBe listOf(id)
        }
    })

/** Sites with a passkey and with a form to sign in. */
private fun MockRequestHandleScope.answerOthers(request: HttpRequestData): HttpResponseData? =
    when (request.url.host) {
        "hellashut.net" -> {
            respond(
                """{"torrents":[{"id":7,"name":"$TITLE","details":"https://hellashut.net/details.php?id=7","size":2147483648,
                    "seeders":18,"leechers":2,"category":"1","dl":"https://hellashut.net/download.php?id=7&passkey=hidden-passkey"}]}""",
            )
        }

        "letseed.org" -> {
            answerLetSeed(request)
        }

        else -> {
            null
        }
    }

private fun ReleaseMatch.details(): String = listOf(id, title, link, reference, detailsUrl).joinToString()
