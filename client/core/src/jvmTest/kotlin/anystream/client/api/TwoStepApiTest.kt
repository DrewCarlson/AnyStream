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
import anystream.models.UserId
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.TwoStepError
import anystream.models.api.TwoStepRecoveryCodes
import anystream.models.api.TwoStepResult
import anystream.models.api.TwoStepSetup
import anystream.models.api.TwoStepStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.cancel

class TwoStepApiTest :
    FunSpec({
        suspend fun withCore(
            handler: MockRequestHandler,
            block: suspend (AnyStreamApiCore, requests: suspend () -> List<String>) -> Unit,
        ) {
            val (core, engine) = fakeCore(handler = handler)
            try {
                block(core) {
                    engine.requestHistory.map {
                        "${it.method.value} ${it.url.encodedPath} ${it.body.toByteArray().decodeToString()}".trim()
                    }
                }
            } finally {
                core.scope.cancel()
                engine.close()
            }
        }

        test("an older server has no status") {
            withCore({ respondError(HttpStatusCode.NotFound) }) { core, _ -> TwoStepApiClient(core).getStatus() shouldBe null }
            withCore({ respond("<html></html>", headers = headersOf("Content-Type", "text/html")) }) { core, _ ->
                TwoStepApiClient(core).getStatus() shouldBe null
            }
            withCore({ respondJson("""{"isAvailable":true,"isEnabled":true,"recoveryCodesLeft":3}""") }) { core, _ ->
                TwoStepApiClient(core).getStatus() shouldBe TwoStepStatus(isAvailable = true, isEnabled = true, recoveryCodesLeft = 3)
            }
        }

        test("changes are sent") {
            withCore({ request ->
                when (request.url.encodedPath.substringAfterLast('/')) {
                    "setup" -> respondJson("""{"secret":"ABC","uri":"otpauth://"}""")
                    "disable" -> respond("")
                    else -> respondJson("""{"codes":["a","b"]}""")
                }
            }) { core, requests ->
                val client = TwoStepApiClient(core)
                val codes = TwoStepResult.Done(TwoStepRecoveryCodes(listOf("a", "b")))
                client.startSetup("password") shouldBe TwoStepResult.Done(TwoStepSetup("ABC", "otpauth://"))
                client.confirmSetup("123456") shouldBe codes
                client.replaceRecoveryCodes("password") shouldBe codes
                client.disable("password") shouldBe TwoStepResult.Done(Unit)
                UserApiClient(core).removeTwoStepLogin(UserId("id")) shouldBe null

                requests() shouldBe listOf(
                    """POST /api/two-step/setup {"password":"password"}""",
                    """POST /api/two-step/confirm {"code":"123456"}""",
                    """POST /api/two-step/recovery-codes {"password":"password"}""",
                    """POST /api/two-step/disable {"password":"password"}""",
                    "DELETE /api/users/id/two-step",
                )
            }
        }

        test("the reason of a refused change is returned") {
            withCore({ respondJson("""{"reason":"WRONG_CODE"}""", HttpStatusCode.Conflict) }) { core, _ ->
                TwoStepApiClient(core).confirmSetup("123456") shouldBe
                    TwoStepResult.Refused(TwoStepError(TwoStepError.Reason.WRONG_CODE))
            }
            val body = """{"reason":"TOO_MANY_ATTEMPTS","retryAfterSeconds":61}"""
            withCore({ respondJson(body, HttpStatusCode.TooManyRequests) }) { core, _ ->
                TwoStepApiClient(core).disable("password") shouldBe
                    TwoStepResult.Refused(TwoStepError(TwoStepError.Reason.TOO_MANY_ATTEMPTS, 61))
            }
            withCore({ respondError(HttpStatusCode.InternalServerError) }) { core, _ ->
                shouldThrow<AnyStreamClientException> { TwoStepApiClient(core).disable("password") }
            }
        }

        test("the code is sent with the login") {
            val refused = CreateSessionResponse.Error(codeError = CreateSessionResponse.CodeError.INCORRECT)
            withCore({ respondJson(json.encodeToString<CreateSessionResponse>(refused)) }) { core, requests ->
                UserApiClient(core).login("user", "password", code = "123456") shouldBe refused

                json.decodeFromString<CreateSessionBody>(requests().single().substringAfter("session ")) shouldBe
                    CreateSessionBody("user", "password", "123456")
            }
        }
    })
