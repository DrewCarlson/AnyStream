/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.util

import anystream.service.podcast.readBytes
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.time.Duration.Companion.seconds

private const val BUFFER_SIZE = 64 * 1024

class PublicHttpTest :
    FunSpec({
        test("only addresses in the internet are public") {
            val allowed = listOf("1.1.1.1", "100.63.0.1", "172.32.0.1", "192.1.0.1", "2606:4700::1111", "64:ff9b::101:101")
            val blocked = listOf(
                "0.0.0.0",
                "10.0.0.1",
                "100.64.0.1",
                "127.0.0.1",
                "169.254.169.254",
                "172.16.0.1",
                "192.168.1.1",
                "198.18.0.1",
                "224.0.0.1",
                "255.255.255.255",
                "::",
                "::1",
                "::ffff:127.0.0.1",
                "::127.0.0.1",
                "64:ff9b::a00:1",
                "2001::1",
                "2002:7f00:1::",
                "fc00::1",
                "fd12:3456::1",
                "fe80::1",
                "ff02::1",
            )
            (allowed.associateWith { true } + blocked.associateWith { false }).forEach { (address, isPublic) ->
                withClue(address) { InetAddress.getByName(address).isPublic() shouldBe isPublic }
            }
        }

        test("nothing connects to the computer of the server") {
            val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
            server.createContext("/") { exchange ->
                exchange.sendResponseHeaders(200, 2)
                exchange.responseBody.use { it.write("ok".encodeToByteArray()) }
            }
            server.start()
            try {
                val port = server.address.port
                listOf("127.0.0.1", "localhost").forEach { host ->
                    shouldThrow<IOException> { PublicHttp().get("http://$host:$port/") { it.bodyAsText() } }
                    PublicHttp { createPublicClient { true } }.get("http://$host:$port/") { it.bodyAsText() } shouldBe "ok"
                }
            } finally {
                server.stop(0)
            }
        }

        test("redirects are followed to other websites, but not forever") {
            val http = PublicHttp {
                HttpClient(
                    MockEngine { request ->
                        val location = when (request.url.encodedPath) {
                            "/start" -> "/next?a=b"
                            "/next" -> "https://other.test/end"
                            "/loop" -> "/loop"
                            "/file" -> "file:///etc/passwd"
                            else -> null
                        }
                        if (location == null) {
                            respond(request.url.toString())
                        } else {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, location))
                        }
                    },
                )
            }
            http.get("https://podcast.test/start") { it.bodyAsText() } shouldBe "https://other.test/end"
            listOf("/loop", "/file").forEach { path ->
                shouldThrow<IOException> { http.get("https://podcast.test$path") { it.bodyAsText() } }
            }
        }

        test("a password is only sent to its own website") {
            val http = PublicHttp {
                HttpClient(
                    MockEngine { request ->
                        val location = when (request.url.encodedPath) {
                            "/same" -> "https://podcast.test/end"
                            "/other" -> "https://other.test/end"
                            "/port" -> "http://podcast.test:8080/end"
                            "/plain" -> "http://podcast.test/end"
                            "/both" -> "https://c:d@other.test/end"
                            else -> null
                        }
                        if (location == null) {
                            respond("${request.url} ${request.headers[HttpHeaders.Authorization]}")
                        } else {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, location))
                        }
                    },
                )
            }
            mapOf(
                "/end" to "http://podcast.test/end Basic YTpi",
                "/same" to "https://podcast.test/end Basic YTpi",
                "/other" to "https://other.test/end null",
                "/port" to "http://podcast.test:8080/end null",
                "/both" to "https://other.test/end Basic Yzpk",
            ).forEach { (path, answer) ->
                withClue(path) { http.get("http://a:b@podcast.test$path") { it.bodyAsText() } shouldBe answer }
            }
            http.get("https://a:b@podcast.test/plain") { it.bodyAsText() } shouldBe "http://podcast.test/end null"
        }

        test("a password arrives, and a connection ends when only a part was read") {
            val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
            val hasEnded = CompletableDeferred<String?>()
            server.createContext("/") { exchange ->
                exchange.sendResponseHeaders(200, 0)
                try {
                    while (true) exchange.responseBody.write(ByteArray(BUFFER_SIZE))
                } catch (_: IOException) {
                    hasEnded.complete(exchange.requestHeaders.getFirst(HttpHeaders.Authorization))
                }
            }
            server.start()
            try {
                val http = PublicHttp { createPublicClient { true } }
                shouldThrow<IOException> { http.get("http://a:b@127.0.0.1:${server.address.port}/") { it.readBytes(10) } }
                withTimeout(10.seconds) { hasEnded.await() } shouldBe "Basic YTpi"
            } finally {
                server.stop(0)
            }
        }
    })
