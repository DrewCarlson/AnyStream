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
package anystream.service.acquisition

import anystream.acquisition.provider.ReleaseFileRequest
import anystream.acquisition.provider.ReleaseProviderException
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.util.PublicHttp
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

private const val LINK = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Some+Movie+2020"
private val TORRENT = "d8:announce19:http://tracker.test4:infod4:name5:Movieee".encodeToByteArray()
private val NZB = """<?xml version="1.0"?><nzb xmlns="http://www.newzbin.com/DTD/2003/nzb"></nzb>""".encodeToByteArray()

class PublicReleaseFilesTest :
    FunSpec({
        val requests = AtomicInteger()
        val http = PublicHttp {
            HttpClient(
                MockEngine { request ->
                    requests.incrementAndGet()
                    val path = request.url.encodedPath.drop(1)
                    when {
                        path == "file.torrent" -> respond(TORRENT)

                        path == "file.nzb" -> respond(NZB)

                        path == "large.nzb" -> respond(NZB.copyOf(MAX_DOWNLOAD_FILE_BYTES + 1))

                        path == "magnet" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, LINK))

                        path == "bad-magnet" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "magnet:?dn=Movie"))

                        path == "offline" -> throw IOException("Can't connect to ${request.url}")

                        path == "limit" -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "90"))

                        path == "busy" -> respond("", HttpStatusCode.ServiceUnavailable, headersOf(HttpHeaders.RetryAfter, "600"))

                        path == "once" && requests.get() == 1 -> respond("", HttpStatusCode.BadGateway)

                        path == "once" -> respond(NZB)

                        path.startsWith("error/") -> respond(
                            """<?xml version="1.0"?><error code="${path.substringAfter('/')}" description="Not possible"/>""",
                        )

                        path == "download-limit" -> respond("""<error description="Download limit reached" code="910"/>""")

                        else -> respond("<html></html>", HttpStatusCode.fromValue(path.toIntOrNull() ?: 200))
                    }
                },
            )
        }
        val files = PublicReleaseFiles(DownloadSourceReader(http), pauseBetweenAttempts = Duration.ZERO)

        suspend fun findError(path: String): ReleaseProviderException {
            requests.set(0)
            return shouldThrow { files.load(ReleaseFileRequest("https://site.test/$path?key=hidden")) }
        }

        test("files and links to magnet links are loaded") {
            files.load(ReleaseFileRequest("https://site.test/file.torrent")).torrentFile shouldBe TORRENT
            files.load(ReleaseFileRequest("https://site.test/file.nzb")).nzbFile shouldBe NZB
            files.load(ReleaseFileRequest("https://site.test/magnet")).magnetLink shouldBe LINK
        }

        test("what the site asks for is sent, but never to another website") {
            val asked = mutableListOf<List<String?>>()
            val site = PublicHttp {
                HttpClient(
                    MockEngine { request ->
                        val names = listOf(HttpHeaders.Cookie, HttpHeaders.Authorization, HttpHeaders.UserAgent)
                        asked += listOf(request.method.value, "${request.url}") + names.map { request.headers[it] }
                        when (request.url.encodedPath) {
                            "/file" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/other"))
                            "/other" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://files.test/back"))
                            "/back" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://site.test/end"))
                            else -> respond(TORRENT)
                        }
                    },
                )
            }
            val headers = mapOf(HttpHeaders.Cookie to "a=b", HttpHeaders.Authorization to "Bearer c", HttpHeaders.UserAgent to "Browser")
            val request = ReleaseFileRequest("https://site.test/file?id=1%202", headers, HttpMethod.Post)
            PublicReleaseFiles(DownloadSourceReader(site)).load(request).torrentFile shouldBe TORRENT
            asked shouldBe listOf(
                listOf("POST", "https://site.test/file?id=1%202", "a=b", "Bearer c", "Browser"),
                listOf("GET", "https://site.test/other", "a=b", "Bearer c", "Browser"),
                listOf("GET", "https://files.test/back", null, null, "Browser"),
                listOf("GET", "https://site.test/end", null, null, "Browser"),
            )
        }

        test("a key in any header stays with the address it was meant for") {
            suspend fun send(location: String): List<String?> {
                val keys = mutableListOf<String?>()
                val site = PublicHttp {
                    HttpClient(
                        MockEngine { request ->
                            keys += request.headers["X-Api-Key"]
                            if (keys.size > 1) return@MockEngine respond(NZB)
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, location))
                        },
                    )
                }
                val request = ReleaseFileRequest("https://site.test/file", mapOf("X-Api-Key" to "hidden"))
                PublicReleaseFiles(DownloadSourceReader(site)).load(request).nzbFile shouldBe NZB
                return keys
            }
            send("/other") shouldBe listOf("hidden", "hidden")
            listOf("https://files.test/other", "http://site.test/other", "https://site.test:8443/other", "https://www.site.test/").forEach {
                withClue(it) { send(it) shouldBe listOf("hidden", null) }
            }
        }

        test("a form is only sent again to its own website") {
            suspend fun send(location: String): List<String> {
                val asked = mutableListOf<String>()
                val site = PublicHttp {
                    HttpClient(
                        MockEngine { request ->
                            asked += "${request.method.value} ${request.url}"
                            if (asked.size > 1) return@MockEngine respond(TORRENT)
                            respond("", HttpStatusCode.TemporaryRedirect, headersOf(HttpHeaders.Location, location))
                        },
                    )
                }
                val request = ReleaseFileRequest("https://site.test/file", mapOf(HttpHeaders.Cookie to "a=b"), HttpMethod.Post)
                val result =
                    runCatching { PublicReleaseFiles(DownloadSourceReader(site), pauseBetweenAttempts = Duration.ZERO).load(request) }
                result.isSuccess shouldBe location.startsWith("/")
                // The site isn't paused for it.
                (result.exceptionOrNull() as? ReleaseProviderException)?.problem shouldBe
                    ReleaseProviderProblem.UNEXPECTED_ANSWER.takeUnless { result.isSuccess }
                return asked
            }
            send("/next") shouldBe listOf("POST https://site.test/file", "POST https://site.test/next")
            send("https://files.test/next") shouldBe listOf("POST https://site.test/file")
        }

        test("every problem has its name, and shows no address") {
            mapOf(
                "401" to ReleaseProviderProblem.LOGIN_REFUSED,
                "403" to ReleaseProviderProblem.BLOCKED,
                "404" to ReleaseProviderProblem.NOT_FOUND,
                "410" to ReleaseProviderProblem.NOT_FOUND,
                "418" to ReleaseProviderProblem.UNEXPECTED_ANSWER,
                "451" to ReleaseProviderProblem.BLOCKED,
                "502" to ReleaseProviderProblem.UNREACHABLE,
                "offline" to ReleaseProviderProblem.UNREACHABLE,
                "bad-magnet" to ReleaseProviderProblem.UNEXPECTED_ANSWER,
                "large.nzb" to ReleaseProviderProblem.UNEXPECTED_ANSWER,
                "page" to ReleaseProviderProblem.UNEXPECTED_ANSWER,
                "error/100" to ReleaseProviderProblem.LOGIN_REFUSED,
                "error/300" to ReleaseProviderProblem.NOT_FOUND,
                "error/429" to ReleaseProviderProblem.LIMIT_REACHED,
                "error/501" to ReleaseProviderProblem.LIMIT_REACHED,
                "error/900" to ReleaseProviderProblem.UNEXPECTED_ANSWER,
                "download-limit" to ReleaseProviderProblem.LIMIT_REACHED,
            ).forEach { (path, problem) ->
                withClue(path) {
                    val error = findError(path)
                    error.problem shouldBe problem
                    error.stackTraceToString() shouldNotContain "key=hidden"
                }
            }
        }

        test("the site says how long to wait") {
            findError("limit").retryAfterSeconds shouldBe 90L
            findError("busy").run {
                problem shouldBe ReleaseProviderProblem.UNREACHABLE
                retryAfterSeconds shouldBe 600L
            }
            requests.get() shouldBe 1
            findError("403").retryAfterSeconds.shouldBeNull()
        }

        test("only an error of the server is tried again") {
            requests.set(0)
            files.load(ReleaseFileRequest("https://site.test/once")).nzbFile shouldBe NZB
            requests.get() shouldBe 2
            findError("502")
            requests.get() shouldBe 3
            findError("404")
            requests.get() shouldBe 1
        }

        test("another attempt waits as long as the site asks for") {
            requests.set(0)
            measureTime {
                files.load(ReleaseFileRequest("https://site.test/once", pause = 200.milliseconds)).nzbFile shouldBe NZB
            } shouldBeGreaterThanOrEqualTo 200.milliseconds
        }

        test("other addresses aren't loaded") {
            requests.set(0)
            listOf("", "file:///etc/passwd", "ftp://site.test/file.nzb", "https://site.test/a b", LINK).forEach {
                withClue(it) {
                    shouldThrow<ReleaseProviderException> { files.load(ReleaseFileRequest(it)) }.problem shouldBe
                        ReleaseProviderProblem.UNEXPECTED_ANSWER
                }
            }
            requests.get() shouldBe 0
        }

        test("nothing in the own network is loaded, and the release counts as broken") {
            val asked = AtomicInteger()
            val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
            server.createContext("/") { exchange ->
                asked.incrementAndGet()
                exchange.sendResponseHeaders(200, NZB.size.toLong())
                exchange.responseBody.use { it.write(NZB) }
            }
            server.start()
            try {
                val real = PublicReleaseFiles(DownloadSourceReader(PublicHttp()), pauseBetweenAttempts = Duration.ZERO)
                listOf("127.0.0.1", "localhost").forEach { host ->
                    withClue(host) {
                        shouldThrow<ReleaseProviderException> {
                            real.load(
                                ReleaseFileRequest("http://$host:${server.address.port}/file.nzb"),
                            )
                        }.problem shouldBe
                            ReleaseProviderProblem.UNEXPECTED_ANSWER
                    }
                }
                asked.get() shouldBe 0
            } finally {
                server.stop(0)
            }
        }
    })
