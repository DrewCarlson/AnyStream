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

import anystream.client.AnyStreamClientException
import anystream.client.api.ImagesApiClient
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateSessionResponse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

class SessionHeaderTest :
    FunSpec({
        test("session tokens use a proxy-safe header in both directions") {
            var requests = 0
            val (core, engine) = fakeCore { request ->
                request.headers["as-user-session"] shouldBe if (requests++ == 0) "test-token" else "new-token"
                request.headers["as_user_session"] shouldBe null
                respond("", headers = headersOf("as-user-session", "new-token"))
            }
            try {
                core.http.get("/api/users/session").bodyAsText()
                core.sessionManager.fetchToken() shouldBe "new-token"
                core.http.get("/api/home").bodyAsText()
                requests shouldBe 2
            } finally {
                core.http.close()
                core.scope.cancel()
                engine.close()
            }
        }

        test("only images of the server are loaded with the session") {
            val (core, engine) = fakeCore { respond("") }
            try {
                val images = ImagesApiClient(core)
                images.headersFor(images.buildImageUrl("poster", MetadataId("movie"))) shouldBe mapOf("as-user-session" to "test-token")
                images.headersFor("https://other.invalid/api/image/movie/poster.jpg") shouldBe emptyMap()
                core.sessionManager.clear()
                images.headersFor(images.buildImageUrl("poster", MetadataId("movie"))) shouldBe emptyMap()
            } finally {
                core.http.close()
                core.scope.cancel()
                engine.close()
            }
        }

        test("images can be loaded as the user, and a missing one fails") {
            val (core, engine) = fakeCore { request ->
                request.headers["as-user-session"] shouldBe "test-token"
                if ("movie" in request.url.encodedPath) respond("picture") else respond("", HttpStatusCode.NotFound)
            }
            try {
                val images = ImagesApiClient(core)
                images.load("backdrop", MetadataId("movie"), width = 640).decodeToString() shouldBe "picture"
                shouldThrow<AnyStreamClientException> { images.load("backdrop", MetadataId("other")) }
            } finally {
                core.http.close()
                core.scope.cancel()
                engine.close()
            }
        }

        test("the session of another server is only stored together with its address") {
            val success = CreateSessionResponse.Success(UserPublic(UserId("id"), "name", "Name"), emptySet())
            var answer = "unreadable"
            val (core, engine) = fakeCore { request ->
                request.url.host shouldBe "other.local"
                request.headers["as-user-session"] shouldBe null
                respond(
                    answer,
                    headers = headersOf("as-user-session" to listOf("other-token"), "Content-Type" to listOf("application/json")),
                )
            }
            try {
                val client = UserApiClient(core)
                val tokens = mutableListOf<Pair<String?, String?>>()
                val formerUrl = core.serverUrl
                shouldThrow<Exception> { client.createPairedSession("code", "secret", "https://other.local") }
                core.sessionManager.fetchToken() shouldBe "test-token"
                core.serverUrl shouldBe formerUrl

                answer = Json.encodeToString<CreateSessionResponse>(success)
                coroutineScope {
                    val job = launch(Dispatchers.Unconfined) {
                        core.sessionManager.tokenFlow.collect { tokens += it to core.serverUrl }
                    }
                    client.createPairedSession("code", "secret", "https://other.local")
                    job.cancel()
                }
                tokens shouldBe listOf("test-token" to formerUrl, "other-token" to "https://other.local")
            } finally {
                core.http.close()
                core.scope.cancel()
                engine.close()
            }
        }
    })
