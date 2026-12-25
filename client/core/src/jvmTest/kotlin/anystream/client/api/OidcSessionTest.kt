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
import anystream.client.json
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateSessionResponse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.cancel

class OidcSessionTest :
    FunSpec({
        test("a login code is exchanged for a session once") {
            var used = false
            val (core, engine) = fakeCore { request ->
                request.url.encodedPath shouldBe "/api/users/session/oidc"
                request.body.toByteArray().decodeToString() shouldBe """{"code":"login-code","codeVerifier":"secret"}"""
                if (used) return@fakeCore respondError(HttpStatusCode.Forbidden)
                used = true
                val success = CreateSessionResponse.Success(UserPublic(UserId("id"), "user", "User"), setOf(Permission.Global))
                respond(
                    content = json.encodeToString<CreateSessionResponse>(success),
                    headers = headersOf(
                        "Content-Type" to listOf("application/json"),
                        AnyStreamApiCore.SESSION_KEY to listOf("session-token"),
                    ),
                )
            }
            val users = UserApiClient(core)

            users.completeOidcAuth("login-code", "secret") shouldBe true
            core.sessionManager.fetchToken() shouldBe "session-token"
            core.sessionManager.fetchPermissions() shouldBe setOf(Permission.Global)
            users.completeOidcAuth("login-code", "secret") shouldBe false

            core.scope.cancel()
            engine.close()
        }

        test("a problem of the server isn't reported as an expired code") {
            val (core, engine) = fakeCore { respondError(HttpStatusCode.InternalServerError) }
            shouldThrow<AnyStreamClientException> { UserApiClient(core).completeOidcAuth("login-code", "secret") }
                .response
                ?.status shouldBe HttpStatusCode.InternalServerError
            core.scope.cancel()
            engine.close()
        }

        test("a login starts with the challenge of a random secret") {
            codeChallengeOf("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk") shouldBe "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
            createCodeVerifier() shouldMatch "[0-9a-f]{64}"
            createCodeVerifier() shouldNotBe createCodeVerifier()

            val (core, engine) = fakeCore { respondError(HttpStatusCode.NotFound) }
            val url = Url(UserApiClient(core).getOidcLoginUrl("anystream://auth/callback", "challenge"))
            url.encodedPath shouldBe "/api/users/oidc/login"
            url.parameters["redirect_url"] shouldBe "anystream://auth/callback"
            url.parameters["code_challenge"] shouldBe "challenge"
            url.parameters["error_redirect"] shouldBe "true"
            core.scope.cancel()
            engine.close()
        }
    })
