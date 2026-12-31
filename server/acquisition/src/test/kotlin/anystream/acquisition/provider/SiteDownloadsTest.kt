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

import anystream.acquisition.tracking.ReversedSecrets
import anystream.db.bindTestDatabase
import anystream.models.ReleaseProviderId
import anystream.models.api.SiteCredential
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CopyOnWriteArrayList

/** Of the site that wants thanks. */
private const val THANKS_PATH = "/takethanks.php"
private const val LETSEED_LIST = """<table class="tableinborder"><tr class="torrent"><td></td>
    <td><a class=torrentlink href="details.php?id=7" title="$TITLE">$TITLE</a><a href="/browse.php?category=1"></a></td><td></td><td></td>
    <td>2 GiB</td><td>2 GiB</td><td>18</td><td>18</td><td>2</td><td>10</td></tr></table>"""

/** It has a form to sign in, and wants thanks. */
internal fun MockRequestHandleScope.answerLetSeed(request: HttpRequestData): HttpResponseData =
    when (request.url.encodedPath) {
        "/login.php" -> respond("""<form action="takelogin.php"><input name="username"><input name="password"></form>""")
        "/takelogin.php" -> respond("ok", headers = headersOf(HttpHeaders.SetCookie, "sid=member; Path=/"))
        "/browse.php" -> respond(LETSEED_LIST)
        "/details.php" -> respond("""<a href="download.php?id=7">File</a>""")
        else -> respond("ok")
    }

@OptIn(ExperimentalCoroutinesApi::class)
class SiteDownloadsTest :
    FunSpec({
        val db by bindTestDatabase()
        val cookies = mapOf(SiteCredential.COOKIES to "sid=hidden-value")

        suspend fun SiteServer.addLetSeed() = add("letseed", cookies) { copy(allowsThanks = true) }

        fun SiteServer.countThanks() = requests.count { it.url.encodedPath == THANKS_PATH }

        context("thanks are posted once") {
            test("when the page can't be loaded afterwards") {
                val server = SiteServer(db) { request ->
                    if (request.url.encodedPath == "/details.php") {
                        respond("", HttpStatusCode.BadGateway)
                    } else {
                        answerLetSeed(request)
                    }
                }
                val id = server.addLetSeed()
                runTest {
                    val match = server.open(id).findOne()
                    shouldThrow<ReleaseProviderException> { server.open(id).open(match) }.problem shouldBe
                        ReleaseProviderProblem.UNREACHABLE
                }
                server.countThanks() shouldBe 1
                server.web.files.shouldBeEmpty()
            }

            test("and are remembered as soon as a release is asked for, also after a restart") {
                lateinit var server: SiteServer
                lateinit var key: String
                var wasKnown = false
                server = SiteServer(db) { request ->
                    if (request.url.encodedPath == THANKS_PATH) {
                        wasKnown = server.dao.hasThanked(ReleaseProviderId("letseed"), key)
                        respond("", HttpStatusCode.BadGateway)
                    } else {
                        answerLetSeed(request)
                    }
                }
                val id = server.addLetSeed()
                runTest {
                    val match = server.open(id).findOne()
                    key = match.id
                    server.providers.hasThanked(id, key) shouldBe false
                    shouldThrow<ReleaseProviderException> { server.open(id).open(match) }
                }
                wasKnown shouldBe true
                server.connect().hasThanked(id, key) shouldBe true
            }

            test("and nothing is remembered of a site that wants none") {
                val server = SiteServer(db) { respond(nzbs(FIRST_KEY)) }
                val id = server.addKey(FIRST_KEY)
                runTest {
                    val match = server.open(id).findOne()
                    server.open(id).open(match)
                    server.providers.hasThanked(id, match.id) shouldBe false
                }
            }

            for (problem in listOf(ReleaseProviderProblem.LOGIN_REFUSED, ReleaseProviderProblem.NOT_FOUND)) {
                test("when the file can't be loaded because of $problem") {
                    val server = SiteServer(db) { answerLetSeed(it) }
                    val id = server.addLetSeed()
                    server.web.file = { throw ReleaseProviderException(problem, "It failed") }
                    runTest {
                        val match = server.open(id).findOne()
                        shouldThrow<ReleaseProviderException> { server.open(id).open(match) }.problem shouldBe problem
                    }
                    server.countThanks() shouldBe 1
                    server.web.files shouldHaveSize 1
                }
            }
        }

        test("two that are started at once each get the file that was chosen for them") {
            val list = """<div class="searchitem"><h3><a href="/story/7">Film</a></h3></div>"""
            val details = """<div id="tabs"><div class="torrent_c"><div id="torrent_7_info"></div><div id="torrent_8_info"></div>
                </div></div>"""
            val isStarted = CompletableDeferred<Unit>()
            val canGoOn = CompletableDeferred<Unit>()
            val server = SiteServer(db) { request ->
                if (request.url.encodedPath != "/story/7") return@SiteServer respond(list)
                isStarted.complete(Unit)
                canGoOn.await()
                respond(details)
            }
            val id = server.add("anidub", cookies)
            server.web.file = { DownloadSource.ofTorrentFile(PRIVATE_TORRENT) }
            runTest {
                val query = ReleaseQuery(ReleaseCategory.ANIME).apply { text = "Film" }
                val match = server
                    .open(id)
                    .search(query)
                    .releases
                    .single()
                val site = server.open(id)
                val first = async { site.open(match, "7") }
                isStarted.await()
                val second = async { site.open(match, "8") }
                testScheduler.runCurrent()
                canGoOn.complete(Unit)
                awaitAll(first, second).map { it.file?.id } shouldBe listOf("7", "8")
            }
            server.web.files.map { Url(it.address).parameters["id"] } shouldContainExactlyInAnyOrder listOf("7", "8")
        }

        test("a file waits as long as the site asks for after a page") {
            runTest {
                val times = CopyOnWriteArrayList<Pair<String, Long>>()
                val server = SiteServer(db) {
                    times += "page" to currentTime
                    respond(nzbs(FIRST_KEY))
                }
                var count = 0
                server.web.file = {
                    times += "file" to currentTime
                    if (count++ == 1) throw ReleaseProviderException(ReleaseProviderProblem.NOT_FOUND, "Gone")
                    DownloadSource.ofNzbFile(byteArrayOf(1))
                }
                val id = server.addKey(FIRST_KEY)
                val match = server.open(id).findOne()
                val pause = server.open(id).abilities.secondsBetweenRequests * 1000L
                times.clear()
                server.open(id).open(match.stored())
                times.map { it.first } shouldContainExactly listOf("page", "file")
                (times[1].second - times[0].second) shouldBeGreaterThanOrEqual pause
                server.web.files
                    .last()
                    .pause.inWholeMilliseconds shouldBe pause

                // Its link has expired, so it's found again.
                times.clear()
                server.open(id).open(match)
                times.map { it.first } shouldContainExactly listOf("file", "page", "file")
                // The search library also waits, in real time.
                times.zipWithNext { a, b -> b.second - a.second }.forEach { it shouldBeGreaterThanOrEqual pause }
            }
        }

        test("a release that was stored under an earlier name of the site is searched by its name") {
            val server = SiteServer(db) { respond(nzbs(FIRST_KEY)) }
            val id = server.addKey(FIRST_KEY)
            runTest {
                val stored = server.open(id).findOne().stored()
                stored.reference = stored.reference.shouldNotBeNull().replace("\"nzbgeek\"", "\"geek\"")
                server.open(id).open(stored).protocol shouldBe ReleaseProtocol.USENET
            }
            server.requests shouldHaveSize 2
            server.requests
                .last()
                .url.parameters["q"] shouldBe TITLE.replace('.', ' ')
        }

        test("a release of a site without names is found again by the id of its show") {
            fun torrent(
                number: Int,
                episode: Int,
            ) = """{"id":$number,"hash":"${"$number".padStart(40, 'b')}","title":"The Show S01E0$episode 1080p WEB H264-GRP EZTV",
                "imdb_id":"123456","season":"1","episode":"$episode","seeds":5,"peers":2,"size_bytes":"1781889112"}"""

            fun page(vararg torrents: String) =
                """{"torrents_count":${torrents.size},"limit":100,"page":1,"torrents":[${torrents.joinToString()}]}"""
            var latest = page(torrent(7, 2))
            val server = SiteServer(db) { request ->
                respond(if ("imdb_id" in request.url.parameters) page(torrent(8, 3), torrent(7, 2)) else latest)
            }
            val id = server.add("eztv", emptyMap())
            runTest {
                val match = server
                    .open(id)
                    .findLatest(ReleaseCategory.SHOWS, 1)
                    .releases
                    .single()
                latest = page(torrent(9, 4))
                server
                    .open(id)
                    .open(match.stored())
                    .magnetLink
                    .shouldNotBeNull() shouldContain checkNotNull(match.infoHash)
            }
            server.requests
                .last()
                .url.parameters["imdb_id"] shouldBe "0123456"
        }

        test("a release of a site that only knows the names of movies is found again by the id of its movie") {
            val movie = """{"imdb_code":"tt1234567","title_long":"The Movie (2020)","title":"The Movie","year":2020,"torrents":[
                {"hash":"${"7".padStart(40, 'b')}","quality":"1080p","type":"web","video_codec":"x264","seeds":5,"peers":2,
                "size_bytes":1781889112}]}"""

            fun page(movies: String = "") =
                """{"status":"ok","data":{"movie_count":${if (movies.isEmpty()) 0 else 1},"limit":50,"page_number":1,"movies":[$movies]}}"""
            var latest = page(movie)
            val server = SiteServer(db) { request ->
                val text = request.url.parameters["query_term"]
                respond(
                    when (text) {
                        null -> latest
                        "tt1234567" -> page(movie)
                        else -> page()
                    },
                )
            }
            val id = server.add("yts", emptyMap())
            runTest {
                val match = server
                    .open(id)
                    .findLatest(ReleaseCategory.MOVIES, 1)
                    .releases
                    .single()
                latest = page()
                server
                    .open(id)
                    .open(match.stored())
                    .magnetLink
                    .shouldNotBeNull() shouldContain checkNotNull(match.infoHash)
            }
            server.requests
                .last()
                .url.parameters["query_term"] shouldBe "tt1234567"
        }

        test("a session that ends before the download starts again, without more thanks") {
            for (isEndedByThanks in listOf(false, true)) {
                var session = 1
                val server = SiteServer(db) { request ->
                    val isSignedIn = "sid=$session" in request.headers[HttpHeaders.Cookie].orEmpty()
                    val path = request.url.encodedPath
                    when {
                        path == "/takelogin.php" -> {
                            respond("ok", headers = headersOf(HttpHeaders.SetCookie, "sid=$session; Path=/"))
                        }

                        path != "/login.php" && !isSignedIn -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/login.php"))
                        }

                        else -> {
                            if (path == THANKS_PATH && isEndedByThanks) session++
                            answerLetSeed(request)
                        }
                    }
                }
                val account = mapOf(SiteCredential.USERNAME to "someone", SiteCredential.PASSWORD to "hidden-password")
                server.web.file = { DownloadSource.ofTorrentFile(PRIVATE_TORRENT) }
                val id = server.add("letseed", account) { copy(allowsThanks = true) }
                withClue("ended by the thanks: $isEndedByThanks") {
                    runTest {
                        val match = server.open(id).findOne()
                        if (!isEndedByThanks) session++
                        server.open(id).open(match)
                        server.providers
                            .findStatus(id)
                            .problem
                            .shouldBeNull()
                    }
                    server.requests.count { it.url.encodedPath == "/takelogin.php" } shouldBe 2
                    // Those that were refused don't count for the site.
                    server.requests.count {
                        it.url.encodedPath == THANKS_PATH && "sid=1" in it.headers[HttpHeaders.Cookie].orEmpty()
                    } shouldBe 1
                    server.web.files shouldHaveSize 1
                }
            }
        }

        test("a short number of the account can be a part of an id") {
            val server = SiteServer(db) { respond(nzbs(FIRST_KEY, "9123456")) }
            val id = server.add("nzbgeek", mapOf(SiteCredential.API_KEY to "12345"))
            runTest {
                server.open(id).findOne().run {
                    this.id shouldBe "9123456"
                    reference.shouldNotBeNull()
                }
            }
        }

        test("a form signs in once, with what was saved last") {
            val server = SiteServer(db) { answerLetSeed(it) }
            val id = ReleaseProviderId("letseed")

            suspend fun save(password: String) =
                server.add("letseed", mapOf(SiteCredential.USERNAME to "someone", SiteCredential.PASSWORD to password), id)
            save("first-password")
            runTest {
                val site = server.open(id)
                save("second-password")
                repeat(2) { site.findOne() }
            }
            val logins = server.requests.filter { it.url.encodedPath == "/takelogin.php" }
            logins.single().run {
                method shouldBe HttpMethod.Post
                (body as OutgoingContent.ByteArrayContent).bytes().decodeToString() shouldContain "second-password"
            }
        }

        test("an older read of the settings doesn't end the present session") {
            val closed = CopyOnWriteArrayList<String?>()
            val created = CopyOnWriteArrayList<String?>()
            val web = FakeWeb { respond("[]") }

            fun config(key: String) = ReleaseProviderConfig("https://nzb.test", mapOf(SiteCredential.API_KEY to key))
            val sessions = AccountSessions({ routeId, config ->
                val key = config.credentials[SiteCredential.API_KEY]
                created += key
                val site = web.sites.create(routeId, config)
                object : ReleaseProvider by site {
                    override fun close() {
                        closed += key
                    }
                }
            })
            val id = ReleaseProviderId("nzbgeek")
            sessions.use(id, "nzbgeek", config("new")) {}
            sessions.find(id, "nzbgeek", config("old")).canSearch(movies()) shouldBe true
            sessions.use(id, "nzbgeek", config("new")) {}
            created.count { it == "new" } shouldBe 1
            closed shouldContainExactly listOf("old")
            sessions.close()
            closed shouldContainExactly listOf("old", "new")
        }

        test("the server stops while a request is running, which can still end") {
            val isStarted = CompletableDeferred<Unit>()
            val canGoOn = CompletableDeferred<Unit>()
            val server = SiteServer(db) {
                isStarted.complete(Unit)
                canGoOn.await()
                respond(nzbs(FIRST_KEY))
            }
            var isClosed = false
            val factory = object : ReleaseProviderFactory by server.web.sites {
                override fun close() {
                    isClosed = true
                    server.web.sites.close()
                }
            }
            server.providers = StoredReleaseProviders(server.dao, factory, ReversedSecrets, { server.hidden += it }, server.clock)
            val id = server.addKey(FIRST_KEY)
            val site = server.open(id)
            val running = async { site.findOne() }
            isStarted.await()
            server.providers.close()
            withClue("The client is still used") { isClosed shouldBe false }
            canGoOn.complete(Unit)
            running.await().title shouldBe TITLE
            isClosed shouldBe true
            shouldThrow<IllegalStateException> { site.findOne() }
        }
    })
