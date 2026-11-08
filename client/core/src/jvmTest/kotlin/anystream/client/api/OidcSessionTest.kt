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

import anystream.client.json
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateSessionResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.cancel

class OidcSessionTest :
    FunSpec({
        test("a login code is exchanged for a session once") {
            var used = false
            val (core, engine) = fakeCore { request ->
                request.url.encodedPath shouldBe "/api/users/session/oidc"
                request.body.toByteArray().decodeToString() shouldBe """{"code":"login-code"}"""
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

            users.completeOidcAuth("login-code") shouldBe true
            core.sessionManager.fetchToken() shouldBe "session-token"
            core.sessionManager.fetchPermissions() shouldBe setOf(Permission.Global)
            users.completeOidcAuth("login-code") shouldBe false

            core.scope.cancel()
            engine.close()
        }
    })
