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
package anystream.service.imports

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import java.io.IOException
import java.nio.channels.UnresolvedAddressException
import java.security.cert.CertificateException

class MediaServerConnectionTest :
    FunSpec({
        val answer = MapSerializer(String.serializer(), JsonElement.serializer())

        suspend fun MediaServerConnection.fail() = shouldThrow<ImportException> { get("/items", answer) }

        test("the token is only in a header") {
            val server = FakeMediaServer { "{}" }
            server.connect().get("/items", answer, mapOf("limit" to 5))
            server.requests.single().run {
                url.toString() shouldBe "http://remote.test:1234/base/items?limit=5"
                headers["X-Token"] shouldBe "secret"
            }
        }

        test("redirects are not followed, also to the same server") {
            for (target in listOf("https://other.test/items?token=secret", "/login")) {
                val server = FakeMediaServer { "" }
                server.status = HttpStatusCode.Found
                server.location = target
                val error = server.connect().fail()
                error.message shouldContain if (target == "/login") "http://remote.test:1234." else "https://other.test."
                error.message shouldNotContain "secret"
                server.requests.size shouldBe 1
            }
        }

        test("problems are explained") {
            FakeMediaServer { null }.connect().fail().status shouldBe 404
            FakeMediaServer { "<html>" }.connect().fail().message shouldContain "unexpected response"
            FakeMediaServer { "{}" }.run {
                status = HttpStatusCode.Unauthorized
                connect().fail().message shouldContain "rejected the token"
                status = HttpStatusCode.ServiceUnavailable
                connect().fail().message shouldContain "isn't ready"
            }
            val offline = HttpClient(MockEngine { throw IOException("Connection refused") }).forImports()
            MediaServerConnection(offline, "remote.test", emptyMap()).fail().message shouldContain "Couldn't reach"
            val unknown = HttpClient(MockEngine { throw UnresolvedAddressException() }).forImports()
            MediaServerConnection(unknown, "remote.test", emptyMap()).fail().message shouldContain "Couldn't reach"
            val untrusted = HttpClient(MockEngine { throw CertificateException("Unknown") }).forImports()
            MediaServerConnection(untrusted, "https://remote.test", emptyMap()).fail().message shouldContain "certificate"
        }

        test("https:// to a server that doesn't use it is explained") {
            HttpClient(CIO).use { http ->
                withPlainServer { port ->
                    MediaServerConnection(http.forImports(), "https://127.0.0.1:$port", emptyMap()).fail().message shouldContain
                        "starts with http:// or https://"
                }
            }
        }

        test("addresses need no protocol, and can't contain anything else") {
            parseAddress(" 192.168.1.10:32400/ ") shouldBe "http://192.168.1.10:32400"
            parseAddress("https://example.test/jellyfin") shouldBe "https://example.test/jellyfin"
            listOf("", "ftp://example.test", "http://user:password@example.test", "http://example.test?a=b", "http://example.test/#/home")
                .forEach { address -> shouldThrow<ImportException> { parseAddress(address) } }
        }

        test("a token can't contain other headers") {
            parseToken(" abc-DEF_123 ") shouldBe "abc-DEF_123"
            listOf("", "a\r\nHost: b", "a\"b").forEach { token -> shouldThrow<ImportException> { parseToken(token) } }
        }
    })
