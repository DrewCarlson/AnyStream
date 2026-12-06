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
package anystream.integration

import anystream.integration.IntegrationTestScope.Companion.SESSION_HEADER
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.ManagedUser
import anystream.models.api.PairingMessage
import anystream.models.api.TwoStepCodeBody
import anystream.models.api.TwoStepError
import anystream.models.api.TwoStepPasswordBody
import anystream.models.api.TwoStepRecoveryCodes
import anystream.models.api.TwoStepSetup
import anystream.models.api.TwoStepStatus
import anystream.service.user.decodeBase32
import anystream.service.user.oneTimeCode
import anystream.service.user.timeStep
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.time.Clock

private const val PASSWORD = "supersecret"

class TwoStepIntegrationTest :
    FunSpec({
        test("a login needs a code, a paired device doesn't") {
            integrationTest {
                val session = signupAdmin()
                status(session) shouldBe TwoStepStatus(isAvailable = true, isEnabled = false)
                val setup = change(session, "setup", TwoStepPasswordBody(PASSWORD)).body<TwoStepSetup>()
                val codes = change(session, "confirm", TwoStepCodeBody(code(setup))).body<TwoStepRecoveryCodes>().codes
                status(session) shouldBe TwoStepStatus(isAvailable = true, isEnabled = true, recoveryCodesLeft = 10)
                // The device where it was set up stays signed in.
                sessionStatus(session) shouldBe HttpStatusCode.OK

                login("admin").run {
                    status shouldBe HttpStatusCode.OK
                    headers[SESSION_HEADER] shouldBe null
                    body<CreateSessionResponse>() shouldBe CreateSessionResponse.Error(
                        passwordError = CreateSessionResponse.PasswordError.INCORRECT,
                        codeError = CreateSessionResponse.CodeError.REQUIRED,
                    )
                }
                loginWithCode(code(setup, steps = 1)).headers[SESSION_HEADER].shouldNotBeNull()
                loginWithCode(codes.first()).headers[SESSION_HEADER].shouldNotBeNull()
                loginWithCode(codes.first()).headers[SESSION_HEADER] shouldBe null

                val socket = openPairing()
                val pairingCode = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Started>().pairingCode
                login("admin", pairingCode, session).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Success>()
                pair(socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Authorized>()).status shouldBe HttpStatusCode.OK
            }
        }

        test("a refused change tells why") {
            integrationTest {
                val session = signupAdmin()

                change(session, "setup", TwoStepPasswordBody("wrong-password")).run {
                    status shouldBe HttpStatusCode.Conflict
                    body<TwoStepError>() shouldBe TwoStepError(TwoStepError.Reason.WRONG_PASSWORD)
                }
                change(session, "confirm", TwoStepCodeBody("123456")).body<TwoStepError>().reason shouldBe
                    TwoStepError.Reason.SETUP_EXPIRED
                change(session, "disable", "nonsense").status shouldBe HttpStatusCode.UnprocessableEntity
                repeat(9) { change(session, "disable", TwoStepPasswordBody("wrong-password")) }
                change(session, "disable", TwoStepPasswordBody(PASSWORD)).run {
                    status shouldBe HttpStatusCode.TooManyRequests
                    headers[HttpHeaders.RetryAfter].shouldNotBeNull()
                    body<TwoStepError>().reason shouldBe TwoStepError.Reason.TOO_MANY_ATTEMPTS
                }
                client.get("/api/two-step").status shouldBe HttpStatusCode.Unauthorized
            }
        }

        test("only administrators remove it from others, which signs them out") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)
                val setup = change(viewer, "setup", TwoStepPasswordBody(PASSWORD)).body<TwoStepSetup>()
                change(viewer, "confirm", TwoStepCodeBody(code(setup))).status shouldBe HttpStatusCode.OK

                suspend fun remove(
                    session: String,
                    userId: String = viewerId.value,
                ) = client.delete("/api/users/$userId/two-step") { withSession(session) }.status

                suspend fun usersWithCodes() =
                    client
                        .get("/api/users/admin") { withSession(admin) }
                        .body<List<ManagedUser>>()
                        .filter { it.hasTwoStepLogin }
                        .map { it.user.username }
                usersWithCodes() shouldBe listOf("viewer")
                remove(viewer) shouldBe HttpStatusCode.Forbidden
                remove(admin, currentUserId(admin).value) shouldBe HttpStatusCode.Conflict
                remove(admin, "missing") shouldBe HttpStatusCode.NotFound
                sessionStatus(viewer) shouldBe HttpStatusCode.OK

                remove(admin) shouldBe HttpStatusCode.OK

                sessionStatus(viewer) shouldBe HttpStatusCode.Unauthorized
                usersWithCodes() shouldBe emptyList()
                login("viewer").headers[SESSION_HEADER].shouldNotBeNull()
            }
        }
    })

private fun code(
    setup: TwoStepSetup,
    steps: Int = 0,
): String = oneTimeCode(decodeBase32(setup.secret), timeStep(Clock.System.now()) + steps)

private suspend fun IntegrationTestScope.status(session: String): TwoStepStatus =
    client.get("/api/two-step") { withSession(session) }.body()

private suspend inline fun <reified T : Any> IntegrationTestScope.change(
    session: String,
    action: String,
    body: T,
): HttpResponse =
    client.post("/api/two-step/$action") {
        withSession(session)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

private suspend fun IntegrationTestScope.loginWithCode(code: String): HttpResponse =
    client.post("/api/users/session") {
        contentType(ContentType.Application.Json)
        setBody(CreateSessionBody("admin", PASSWORD, code))
    }
