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
package anystream.client.api

import anystream.client.SessionManager
import anystream.models.ServerValidation
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.cancel

class ServerUrlTest :
    FunSpec({
        class Fixture(
            currentUrl: String?,
            status: HttpStatusCode = HttpStatusCode.OK,
        ) {
            val sessionManager = SessionManager(InMemoryDataStore()).apply { writeToken("secret") }
            val engine = MockEngine { if (status == HttpStatusCode.OK) respond("") else respondError(status) }
            val core = AnyStreamApiCore(currentUrl, HttpClient(engine) { install(WebSockets) }, sessionManager)

            suspend fun verify(url: String): ServerValidation =
                try {
                    core.verifyAndSetServerUrl(url)
                } finally {
                    core.scope.cancel()
                }
        }

        listOf(null, "https://old.example").forEach { currentUrl ->
            test("the new server is contacted and saved when the current one is $currentUrl") {
                val fixture = Fixture(currentUrl)

                fixture.verify("http://new.example:8888/ ") shouldBe ServerValidation.VALID

                val request = fixture.engine.requestHistory.single()
                request.url.toString() shouldBe "http://new.example:8888/api/users/auth-types"
                request.headers[AnyStreamApiCore.SESSION_KEY] shouldBe null
                fixture.core.serverUrl shouldBe "http://new.example:8888"
                fixture.sessionManager.fetchServerUrl() shouldBe "http://new.example:8888"
            }
        }

        test("the saved server is known at once, but another one can be given") {
            val sessionManager = SessionManager(InMemoryDataStore()).apply { writeServerUrl("https://saved.example") }
            listOf(null to "https://saved.example", "https://given.example" to "https://given.example").forEach { (given, expected) ->
                val core = AnyStreamApiCore(given, HttpClient(MockEngine { respond("") }) { install(WebSockets) }, sessionManager)
                core.serverUrl shouldBe expected
                core.scope.cancel()
            }
        }

        test("the current server receives the session token") {
            val fixture = Fixture("https://old.example")

            fixture.verify("https://old.example") shouldBe ServerValidation.VALID

            val request = fixture.engine.requestHistory.single()
            request.headers[AnyStreamApiCore.SESSION_KEY] shouldBe "secret"
        }

        test("the protocol and host can be written in capitals") {
            val fixture = Fixture(null)

            fixture.verify("Http://New.Example:8888") shouldBe ServerValidation.VALID

            fixture.core.serverUrl shouldBe "http://new.example:8888"
            fixture.sessionManager.fetchServerUrl() shouldBe "http://new.example:8888"
            cleanServerUrl(" HTTPS://User:Pass@Host.Example/Media/ ") shouldBe "https://User:Pass@host.example/Media"
        }

        test("the same server in capitals receives the session token") {
            val fixture = Fixture("https://old.example/media")

            fixture.verify("HTTPS://OLD.example/media") shouldBe ServerValidation.VALID

            val request = fixture.engine.requestHistory.single()
            request.headers[AnyStreamApiCore.SESSION_KEY] shouldBe "secret"
            fixture.core.serverUrl shouldBe "https://old.example/media"
        }

        test("a path in capitals is another address") {
            val fixture = Fixture("https://old.example/media")

            fixture.verify("https://old.example/Media") shouldBe ServerValidation.VALID

            val request = fixture.engine.requestHistory.single()
            request.headers[AnyStreamApiCore.SESSION_KEY] shouldBe null
            fixture.core.serverUrl shouldBe "https://old.example/Media"
            fixture.sessionManager.fetchServerUrl() shouldBe "https://old.example/Media"
        }

        test("a server that does not respond correctly is not saved") {
            val fixture = Fixture("https://old.example", HttpStatusCode.NotFound)

            fixture.verify("https://new.example") shouldBe ServerValidation.INVALID

            fixture.core.serverUrl shouldBe "https://old.example"
            fixture.sessionManager.fetchServerUrl() shouldBe null
        }

        test("incomplete urls are rejected without a request") {
            val fixture = Fixture(null)

            listOf("", " ", "h", "http:", "new.example:8888").forEach {
                fixture.core.verifyAndSetServerUrl(it) shouldBe ServerValidation.INVALID
            }

            fixture.engine.requestHistory.shouldBeEmpty()
            fixture.core.scope.cancel()
        }
    })
