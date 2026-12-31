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

import anystream.db.bindTestDatabase
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.RequestPurpose
import anystream.models.api.SiteCredential
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.http.parseUrlEncodedParameters
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import org.jooq.DSLContext

private const val PASSWORD = "hidden-password"
private const val TRACKER = "chdbits"
private const val LEGACY_TRACKER = "rutracker"
private const val LOGIN_PAGE = """<form action="/takelogin.php"></form><form action="/login.php" class="legacy"></form>"""
private const val LIST = """<table class="torrents"><tr><td><a href="?cat=401">Movies</a></td>
    <td class="name"><a href="details.php?id=7" title="Example.Movie.2020.1080p.WEB.H264-GRP">Example</a></td><td></td>
    <td><span title="2026-01-01 08:00:00">Today</span></td><td>2 GiB</td><td>15</td><td>3</td><td>6</td><td></td><td></td></tr></table>"""
private const val DETAILS = """<a href="download.php?id=7">Download</a>"""
private val TORRENT = "d8:announce26:https://tracker.test/a/b/c4:infod4:name1:a7:privatei1eee".encodeToByteArray()

/** A site where people sign in with a form, and whose sessions end at some time. */
private class SessionSite(
    db: DSLContext,
    private val routeId: String = TRACKER,
) {
    var password = PASSWORD

    /** Nobody is signed in with an older one. */
    var session = 0

    /** What the site says to a wrong password. Some give a session to everybody. */
    var refusal: MockRequestHandleScope.() -> HttpResponseData = { respond("Bad credentials") }

    /** The passwords that were sent. */
    val logins = mutableListOf<String>()

    val server = SiteServer(db) { request -> synchronized(logins) { answer(request) } }

    private fun MockRequestHandleScope.redirectToLogin() =
        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/login.php?returnto=%2F"))

    private fun MockRequestHandleScope.answer(request: HttpRequestData): HttpResponseData =
        when {
            request.method == HttpMethod.Post && request.url.encodedPath.endsWith("login.php") -> {
                logins += request.findPassword()
                if (logins.last() == password) {
                    session++
                    respond("Welcome", headers = headersOf(HttpHeaders.SetCookie, "sid=$session; Path=/"))
                } else {
                    refusal()
                }
            }

            request.url.encodedPath == "/login.php" -> {
                respond(LOGIN_PAGE)
            }

            request.headers[HttpHeaders.Cookie] != "sid=$session" -> {
                redirectToLogin()
            }

            request.url.encodedPath == "/details.php" -> {
                respond(DETAILS)
            }

            else -> {
                respond(if (routeId == TRACKER) LIST else "<html><body>no matches found</body></html>")
            }
        }

    suspend fun add(): ReleaseProviderId =
        server.add(
            routeId,
            mapOf(SiteCredential.USERNAME to "someone", SiteCredential.PASSWORD to PASSWORD),
            ReleaseProviderId(routeId),
        )

    suspend fun open(purpose: RequestPurpose = RequestPurpose.PERSON): ReleaseProvider =
        server.providers
            .find(ReleaseProviderId(routeId), purpose)
            .shouldNotBeNull()
            .provider
}

private fun HttpRequestData.findPassword(): String =
    (body as OutgoingContent.ByteArrayContent)
        .bytes()
        .decodeToString()
        .parseUrlEncodedParameters()
        .entries()
        .single { "password" in it.key }
        .value
        .single()

private suspend fun ReleaseProvider.find(): List<ReleaseMatch> =
    search(ReleaseQuery(ReleaseCategory.MOVIES).apply { text = "Example Movie" }).releases

private suspend fun ReleaseProvider.findProblem(): ReleaseProviderProblem? =
    try {
        find()
        null
    } catch (e: ReleaseProviderException) {
        e.problem
    }

class SiteSessionsTest :
    FunSpec({
        val db by bindTestDatabase()
        val refused = ReleaseProviderProblem.LOGIN_REFUSED

        context("a session that has expired") {
            for (routeId in listOf(TRACKER, LEGACY_TRACKER)) {
                test("starts again with the same password at $routeId") {
                    val site = SessionSite(db, routeId)
                    val id = site.add()
                    runTest {
                        repeat(2) { site.open().findProblem().shouldBeNull() }
                        site.logins shouldHaveSize 1
                        val before = site.server.requests.size
                        repeat(2) { site.session++ }
                        site.open().findProblem().shouldBeNull()
                        site.logins shouldHaveSize 2
                        site.server.providers.findStatus(id).run {
                            problem.shouldBeNull()
                            // The refused one, the form and the search. Some have a page with the form.
                            site.server.requests.size - before shouldBe if (routeId == TRACKER) 4 else 3
                            searchCount shouldBe site.server.requests.size
                        }
                    }
                }
            }

            test("starts again only once") {
                val site = SessionSite(db)
                site.add()
                runTest {
                    site.open().findProblem().shouldBeNull()
                    // It takes any password, and its new sessions aren't valid.
                    site.session = 100
                    site.password = "other"
                    site.refusal = { respond("Welcome", headers = headersOf(HttpHeaders.SetCookie, "sid=1; Path=/")) }
                    repeat(2) { site.open().findProblem() shouldBe refused }
                    site.logins shouldHaveSize 2
                }
            }

            test("of a stored release starts again, and its file is loaded with the new one") {
                for (isStored in listOf(true, false)) {
                    val site = SessionSite(db)
                    val id = site.add()
                    site.server.web.file = { DownloadSource.ofTorrentFile(TORRENT) }
                    runTest {
                        val found = site.open().find().single()
                        val match = if (isStored) ReleaseMatch(found.id, found.title).also { it.reference = found.reference } else found
                        site.session++
                        withClue("stored: $isStored") {
                            site.open().open(match).torrentFile shouldBe TORRENT
                            site.logins shouldHaveSize 2
                            site.server.web.files
                                .single()
                                .headers[HttpHeaders.Cookie] shouldBe "sid=${site.session}"
                            site.server.providers
                                .findStatus(id)
                                .problem
                                .shouldBeNull()
                        }
                    }
                }
            }
        }

        context("a wrong password is only sent once") {
            val purposes = listOf(RequestPurpose.FEED, RequestPurpose.PERSON, RequestPurpose.PLANNED, RequestPurpose.PERSON)

            suspend fun SessionSite.searchAtOnce(): List<ReleaseProviderProblem?> =
                coroutineScope {
                    purposes.map { purpose -> open(purpose) }.map { async { it.findProblem() } }.awaitAll()
                }

            test("by several searches at the same time") {
                val site = SessionSite(db)
                val id = site.add()
                site.password = "changed"
                runTest {
                    site.searchAtOnce() shouldContainExactly purposes.map { refused }
                    site.open().findProblem() shouldBe refused
                }
                site.logins shouldBe listOf(PASSWORD)
                site.server.providers.findStatus(id).run {
                    problem shouldBe ProviderProblem.LOGIN_REFUSED
                    pausedUntil.shouldBeNull()
                }
            }

            test("when it has changed since the session has started") {
                val site = SessionSite(db)
                site.add()
                runTest {
                    site.open().findProblem().shouldBeNull()
                    site.password = "changed"
                    site.session++
                    site.searchAtOnce() shouldContainExactly purposes.map { refused }
                    site.open().findProblem() shouldBe refused
                }
                // The first one was right.
                site.logins shouldHaveSize 2
            }

            test("when a release is downloaded") {
                val site = SessionSite(db)
                site.add()
                runTest {
                    val match = site.open().find().single()
                    site.password = "changed"
                    site.session++
                    repeat(2) { shouldThrow<ReleaseProviderException> { site.open().open(match) }.problem shouldBe refused }
                }
                site.logins shouldHaveSize 2
                site.server.web.files
                    .shouldBeEmpty()
            }

            test("when it goes with the request for the file") {
                val item = """<item><title>Example</title><guid>1</guid><enclosure url="https://indexer.codeshy.com/api?t=get&amp;id=1"
                    length="1" type="application/x-nzb"/><newznab:attr name="category" value="3010"/></item>"""
                val server = SiteServer(db) {
                    respond("""<rss xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/"><channel>$item</channel></rss>""")
                }
                val account = mapOf(SiteCredential.USERNAME to "someone", SiteCredential.PASSWORD to PASSWORD)
                val id = server.add("headphones-vip", account)
                server.web.file = { throw ReleaseProviderException(refused, "Refused") }
                runTest {
                    val query = ReleaseQuery(ReleaseCategory.MUSIC).apply { text = "Example" }
                    val match = server
                        .open(id)
                        .search(query)
                        .releases
                        .single()
                    repeat(2) { shouldThrow<ReleaseProviderException> { server.open(id).open(match) }.problem shouldBe refused }
                }
                server.requests shouldHaveSize 1
                server.web.files shouldHaveSize 1
            }

            test("when the site gives everybody a session") {
                val site = SessionSite(db)
                site.add()
                site.password = "changed"
                site.refusal = { respond("Try again", headers = headersOf(HttpHeaders.SetCookie, "sid=guest; Path=/")) }
                runTest { repeat(2) { site.open().findProblem() shouldBe refused } }
                site.logins shouldHaveSize 1
            }

            test("when the search library renews a token itself") {
                var isValid = true
                val logins = mutableListOf<String>()
                val server = SiteServer(db) { request ->
                    when {
                        request.method == HttpMethod.Post -> {
                            logins += request.body.toByteArray().decodeToString()
                            if (isValid) respond("""{"token":"first"}""") else respond("", HttpStatusCode.Unauthorized)
                        }

                        isValid -> {
                            respond("[]")
                        }

                        else -> {
                            respond("", HttpStatusCode.Unauthorized)
                        }
                    }
                }
                val account = mapOf(SiteCredential.USERNAME to "someone", SiteCredential.PASSWORD to PASSWORD)
                val id = server.add("speedapp", account)
                runTest {
                    server.open(id).findProblem().shouldBeNull()
                    isValid = false
                    repeat(2) { server.open(id).findProblem() shouldBe refused }
                }
                logins shouldHaveSize 2
                logins.last() shouldContain PASSWORD
            }
        }

        test("a site refuses the account only when it could have another one") {
            suspend fun findProblems(
                routeId: String,
                credentials: Map<SiteCredential, String> = emptyMap(),
            ): List<ReleaseProviderProblem?> {
                val redirect = headersOf(HttpHeaders.Location, "/login")
                return listOf(HttpStatusCode.Unauthorized to headersOf(), HttpStatusCode.Found to redirect).map { (status, headers) ->
                    FakeWeb { respond("", status, headers) }.open(routeId, credentials).run {
                        val category = abilities.categories.first()
                        runCatching { search(ReleaseQuery(category).apply { text = "Example" }) }
                            .exceptionOrNull()
                            .let { (it as? ReleaseProviderException)?.problem }
                    }
                }
            }
            runTest {
                val blocked = ReleaseProviderProblem.BLOCKED
                for (routeId in listOf("nzbindex", "nekobt", "newstudio")) {
                    withClue(routeId) { findProblems(routeId) shouldBe listOf(refused, refused) }
                }
                findProblems("nzbindex", mapOf(SiteCredential.API_KEY to "hidden-key")) shouldBe listOf(refused, refused)
                for (routeId in listOf("nyaa", "piratebay")) {
                    withClue(routeId) { findProblems(routeId) shouldBe listOf(blocked, blocked) }
                }
            }
        }

        test("a file that a site without accounts refuses says nothing about an account") {
            val server = SiteServer(db) { respond(NYAA_PAGE) }
            val id = server.add("nyaa", emptyMap())
            server.web.file = { throw ReleaseProviderException(refused, "Refused") }
            runTest {
                val match = server
                    .open(id)
                    .search(ReleaseQuery(ReleaseCategory.ANIME).apply { text = "Example" })
                    .releases
                    .single()
                shouldThrow<ReleaseProviderException> { server.open(id).open(match) }.problem shouldBe ReleaseProviderProblem.BLOCKED
                // Its link could have expired.
                server.web.files shouldHaveSize 2
                server.providers.findStatus(id).run {
                    problem shouldBe ProviderProblem.BLOCKED
                    (pausedUntil != null).shouldBeTrue()
                }
            }
        }

        test("a site has only moved when it redirects to another address") {
            suspend fun findProblem(location: String): ReleaseProviderProblem? {
                val server = SiteServer(db) { request ->
                    if (request.method == HttpMethod.Get) {
                        respond(LOGIN_PAGE)
                    } else {
                        respond("", HttpStatusCode.TemporaryRedirect, headersOf(HttpHeaders.Location, location))
                    }
                }
                val account = mapOf(SiteCredential.USERNAME to "someone", SiteCredential.PASSWORD to PASSWORD)
                val id = server.add(TRACKER, account)
                return server.open(id).findProblem()
            }
            runTest {
                for (location in listOf("/check.php", "https://ptchdbits.co/check.php", "//ptchdbits.co:443/", "check.php")) {
                    withClue(location) { findProblem(location) shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER }
                }
                for (location in listOf("https://chdbits.co/", "//chdbits.co/", "http://ptchdbits.co/", "https://ptchdbits.co:8443/")) {
                    withClue(location) { findProblem(location) shouldBe ReleaseProviderProblem.MOVED }
                }
            }
        }
    })

private const val NYAA_PAGE = """<!DOCTYPE html><html><body><table class="torrent-list"><tbody><tr class="default">
    <td><a href="/?c=1_2" title="Anime">Anime</a></td><td colspan="2"><a href="/view/1" title="Example - 05">Example</a></td>
    <td><a href="/download/1.torrent"></a></td><td>1 GiB</td><td data-timestamp="1798000000">2026</td><td>4</td><td>1</td><td>9</td></tr>
    </tbody></table></body></html>"""
