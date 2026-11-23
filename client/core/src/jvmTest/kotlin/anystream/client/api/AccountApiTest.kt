/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.CLIENT_HEADER
import anystream.models.api.ChangeUserError
import anystream.models.api.DEVICE_HEADER
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.cancel

class AccountApiTest :
    FunSpec({
        suspend fun withUsers(
            handler: MockRequestHandler,
            block: suspend (AnyStreamApiCore, UserApiClient, requests: suspend () -> List<String>) -> Unit,
        ) {
            val (core, engine) = fakeCore(handler = handler)
            try {
                block(core, UserApiClient(core)) {
                    engine.requestHistory.map {
                        "${it.method.value} ${it.url.encodedPath} ${it.body.toByteArray().decodeToString()}".trim()
                    }
                }
            } finally {
                core.scope.cancel()
                engine.close()
            }
        }
        val user = UserId("id")

        test("changes of a user are sent") {
            withUsers({ respond("") }) { _, users, requests ->
                users.changePermissions(user, setOf(Permission.Global)) shouldBe null
                users.changeDisabled(user, false) shouldBe null
                users.resetPassword(user, "password") shouldBe null
                users.signOutDevice("device")
                users.signOutOtherDevices()

                requests() shouldBe listOf(
                    """PUT /api/users/id/permissions [{"type":"anystream.models.Permission.Global"}]""",
                    "PUT /api/users/id/disabled false",
                    """POST /api/users/id/password {"password":"password"}""",
                    "DELETE /api/users/session/list/device",
                    "POST /api/users/session/revoke-others",
                )
            }
        }

        test("the reason of a refused change is returned") {
            withUsers({ respondJson("""{"reason":"LAST_ADMIN"}""", HttpStatusCode.Conflict) }) { _, users, _ ->
                users.changeDisabled(user, true) shouldBe ChangeUserError(ChangeUserError.Reason.LAST_ADMIN)
            }
            withUsers({ respondError(HttpStatusCode.InternalServerError) }) { _, users, _ ->
                shouldThrow<AnyStreamClientException> { users.changeDisabled(user, true) }
            }
        }

        test("a device that is already signed out is no failure") {
            withUsers({ respondError(HttpStatusCode.NotFound) }) { _, users, _ -> users.signOutDevice("device") }
        }

        test("every request names the device") {
            withUsers({ request ->
                request.headers[DEVICE_HEADER].shouldNotBeNull()
                request.headers[CLIENT_HEADER] shouldBe "Desktop"
                respondJson("[]")
            }) { _, users, _ -> users.getDevices() shouldBe emptyList() }
        }

        test("only an answer for the current session ends it") {
            withUsers({ respondError(HttpStatusCode.Unauthorized) }) { core, users, _ ->
                shouldThrow<AnyStreamClientException> { users.getDevices() }
                core.sessionManager.fetchToken() shouldBe null
            }
            lateinit var core: AnyStreamApiCore
            withUsers({
                core.sessionManager.writeToken("next")
                respondError(HttpStatusCode.Unauthorized)
            }) { created, users, _ ->
                core = created
                shouldThrow<AnyStreamClientException> { users.getDevices() }
                core.sessionManager.fetchToken() shouldBe "next"
            }
        }
    })
