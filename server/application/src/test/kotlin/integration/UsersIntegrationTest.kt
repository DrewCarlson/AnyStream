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
import anystream.json
import anystream.models.InviteCode
import anystream.models.Permission
import anystream.models.UpdateUserBody
import anystream.models.UserId
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.CreateUserBody
import anystream.models.api.CreateUserResponse
import anystream.models.api.PairingMessage
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.call.body
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private const val PASSWORD = "supersecret"

class UsersIntegrationTest :
    FunSpec({
        test("the last administrator can't be deleted") {
            integrationTest {
                val admin = signupAdmin()
                val adminId = currentUserId(admin)
                signupInvited(admin, "viewer")

                deleteUser(admin, adminId).status shouldBe HttpStatusCode.Conflict
                client.get("/api/users/session") { withSession(admin) }.status shouldBe HttpStatusCode.OK

                val second = signupInvited(admin, "second", Permission.Global)
                deleteUser(second, adminId).status shouldBe HttpStatusCode.OK
                deleteUser(second, adminId).status shouldBe HttpStatusCode.NotFound
                deleteUser(second, currentUserId(second)).status shouldBe HttpStatusCode.Conflict
            }
        }

        test("an administrator who deletes themself is logged out") {
            integrationTest {
                val admin = signupAdmin()
                signupInvited(admin, "second", Permission.Global)

                deleteUser(admin, currentUserId(admin)).status shouldBe HttpStatusCode.OK

                client.get("/api/users/session") { withSession(admin) }.status shouldBe HttpStatusCode.Unauthorized
            }
        }

        test("two administrators can't delete each other at the same time") {
            integrationTest {
                val first = signupAdmin()
                val second = signupInvited(first, "second", Permission.Global)
                val firstId = currentUserId(first)
                val secondId = currentUserId(second)

                val statuses = coroutineScope {
                    listOf(
                        async { deleteUser(first, secondId).status },
                        async { deleteUser(second, firstId).status },
                    ).awaitAll()
                }

                statuses.count { it == HttpStatusCode.OK } shouldBe 1
            }
        }

        test("an invite creates one account when it is used at the same time") {
            integrationTest {
                val admin = signupAdmin()
                val invite = createInvite(admin)

                val responses = coroutineScope {
                    List(6) { i -> async { signup("viewer$i", invite.secret).body<CreateUserResponse>() } }.awaitAll()
                }

                responses.filterIsInstance<CreateUserResponse.Success>() shouldHaveSize 1
                responses.filterIsInstance<CreateUserResponse.Error>().forEach {
                    it.reason shouldBe CreateUserResponse.ErrorReason.SignupDisabled
                }
                getInvites(admin).shouldBeEmpty()
            }
        }

        test("a failed signup keeps the invite") {
            integrationTest {
                val admin = signupAdmin()
                val invite = createInvite(admin)

                signup("admin", invite.secret).body<CreateUserResponse>().shouldBeInstanceOf<CreateUserResponse.Error>()

                getInvites(admin) shouldBe listOf(invite)
            }
        }

        test("administrators see and delete the invites of others") {
            integrationTest {
                val admin = signupAdmin()
                val second = signupInvited(admin, "second", Permission.Global)
                val invite = createInvite(admin)

                getInvites(second) shouldBe listOf(invite)
                client.delete("/api/users/invite/${invite.secret}") { withSession(second) }.status shouldBe HttpStatusCode.OK
                getInvites(admin).shouldBeEmpty()
            }
        }

        test("a session belongs to the user who logged in last") {
            integrationTest {
                val admin = signupAdmin()
                val viewerId = currentUserId(signupInvited(admin, "viewer"))
                val shared = checkNotNull(login("admin").headers[SESSION_HEADER])
                login("viewer", session = shared).status shouldBe HttpStatusCode.OK
                currentUserId(shared) shouldBe viewerId

                deleteUser(admin, viewerId).status shouldBe HttpStatusCode.OK

                client.get("/api/users/session") { withSession(shared) }.status shouldBe HttpStatusCode.Unauthorized
            }
        }

        test("a new password ends the other sessions") {
            integrationTest {
                val session = signupAdmin()
                val other = checkNotNull(login("admin").headers[SESSION_HEADER])
                val viewer = signupInvited(session, "viewer")

                updateUser(session, UpdateUserBody("Name", "new-password", PASSWORD)).status shouldBe HttpStatusCode.OK

                client.get("/api/users/session") { withSession(session) }.status shouldBe HttpStatusCode.OK
                client.get("/api/users/session") { withSession(other) }.status shouldBe HttpStatusCode.Unauthorized
                client.get("/api/users/session") { withSession(viewer) }.status shouldBe HttpStatusCode.OK
                login("admin").body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Error>()
                login("admin", "new-password").body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Success>()
            }
        }

        test("a new display name keeps the other sessions") {
            integrationTest {
                val session = signupAdmin()
                val other = checkNotNull(login("admin").headers[SESSION_HEADER])

                updateUser(session, UpdateUserBody("Name", null, null)).status shouldBe HttpStatusCode.OK

                client.get("/api/users/session") { withSession(other) }.status shouldBe HttpStatusCode.OK
            }
        }

        listOf(
            Triple("new-password", "wrong-password", "INCORRECT"),
            Triple("new-password", "", "INCORRECT"),
            Triple("new-password", null, "INCORRECT"),
            Triple("", PASSWORD, "TOO_SHORT"),
            Triple("short", PASSWORD, "TOO_SHORT"),
            Triple(" ".repeat(6), PASSWORD, "TOO_SHORT"),
            Triple("0".repeat(65), PASSWORD, "TOO_LONG"),
        ).forEach { (new, current, reason) ->
            test("a refused password names the reason: '$new' with '$current' is $reason") {
                integrationTest {
                    val session = signupAdmin()
                    val other = checkNotNull(login("admin").headers[SESSION_HEADER])

                    val response = updateUser(session, UpdateUserBody("Name", new, current))

                    response.status shouldBe HttpStatusCode.UnprocessableEntity
                    response.bodyAsText() shouldBe """{"passwordError":"$reason"}"""
                    client.get("/api/users/session") { withSession(other) }.status shouldBe HttpStatusCode.OK
                    login("admin").body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Success>()
                }
            }
        }

        test("a password is replaced once when it is changed at the same time") {
            integrationTest {
                val session = signupAdmin()

                val statuses = coroutineScope {
                    List(4) { i ->
                        async { updateUser(session, UpdateUserBody("Name", "new-password$i", PASSWORD)).status }
                    }.awaitAll()
                }

                statuses.count { it == HttpStatusCode.OK } shouldBe 1
                statuses.count { it == HttpStatusCode.UnprocessableEntity } shouldBe 3
            }
        }

        test("a new display name at the same time keeps the new password") {
            integrationTest {
                val session = signupAdmin()

                coroutineScope {
                    val password = async { updateUser(session, UpdateUserBody("Name", "new-password", PASSWORD)).status }
                    repeat(8) { i ->
                        launch {
                            while (password.isActive) updateUser(session, UpdateUserBody("Name $i", null, null))
                        }
                    }
                    password.await() shouldBe HttpStatusCode.OK
                }

                login("admin", "new-password").body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Success>()
            }
        }

        test("a login with the old password at the same time doesn't outlive the change") {
            integrationTest {
                val session = signupAdmin()

                val logins = coroutineScope {
                    val password = async { updateUser(session, UpdateUserBody("Name", "new-password", PASSWORD)).status }
                    val logins = List(60) { i ->
                        async {
                            delay(i * 5L)
                            login("admin").headers[SESSION_HEADER]
                        }
                    }
                    password.await() shouldBe HttpStatusCode.OK
                    logins.awaitAll().filterNotNull()
                }

                logins.shouldNotBeEmpty()
                eventually(5.seconds) {
                    logins.forEach { login ->
                        client.get("/api/users/session") { withSession(login) }.status shouldBe HttpStatusCode.Unauthorized
                    }
                }
            }
        }

        test("a device is paired once") {
            integrationTest {
                val admin = signupAdmin()
                val socket = openPairing()
                val code = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Started>().pairingCode

                login("admin", code, admin).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Success>()

                val authorized = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Authorized>()
                val paired = pair(authorized)
                paired.status shouldBe HttpStatusCode.OK
                paired.headers[SESSION_HEADER] shouldNotBe admin
                pair(authorized).status shouldBe HttpStatusCode.Forbidden
            }
        }

        test("a pairing code ends with its connection") {
            integrationTest {
                val admin = signupAdmin()
                val socket = openPairing()
                val code = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Started>().pairingCode
                socket.close()

                eventually(5.seconds) {
                    login("admin", code)
                        .body<CreateSessionResponse>()
                        .shouldBeInstanceOf<CreateSessionResponse.Error>()
                        .passwordError shouldBe CreateSessionResponse.PasswordError.INCORRECT
                }
            }
        }
    })

private suspend fun IntegrationTestScope.signup(
    username: String,
    inviteCode: String?,
): HttpResponse =
    client.post("/api/users") {
        contentType(ContentType.Application.Json)
        setBody(CreateUserBody(username, PASSWORD, inviteCode))
    }

private suspend fun IntegrationTestScope.signupInvited(
    admin: String,
    username: String,
    permission: Permission = Permission.ViewCollection,
): String = checkNotNull(signup(username, createInvite(admin, permission).secret).headers[SESSION_HEADER])

private suspend fun IntegrationTestScope.createInvite(
    session: String,
    permission: Permission = Permission.ViewCollection,
): InviteCode =
    client
        .post("/api/users/invite") {
            withSession(session)
            contentType(ContentType.Application.Json)
            setBody(setOf(permission))
        }.body()

private suspend fun IntegrationTestScope.getInvites(session: String): List<InviteCode> =
    client.get("/api/users/invite") { withSession(session) }.body()

private suspend fun IntegrationTestScope.login(
    username: String,
    password: String = PASSWORD,
    session: String? = null,
): HttpResponse =
    client.post("/api/users/session") {
        session?.let { withSession(it) }
        contentType(ContentType.Application.Json)
        setBody(CreateSessionBody(username, password))
    }

private suspend fun IntegrationTestScope.currentUserId(session: String): UserId =
    client
        .get("/api/users/session") { withSession(session) }
        .body<CreateSessionResponse.Success>()
        .user.id

private suspend fun IntegrationTestScope.deleteUser(
    session: String,
    userId: UserId,
): HttpResponse = client.delete("/api/users/${userId.value}") { withSession(session) }

private suspend fun IntegrationTestScope.updateUser(
    session: String,
    body: UpdateUserBody,
): HttpResponse =
    client.put("/api/users/${currentUserId(session).value}") {
        withSession(session)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

private suspend fun IntegrationTestScope.openPairing(): WebSocketSession =
    app.createClient { install(WebSockets) }.webSocketSession("/api/ws/users/pair")

private suspend fun WebSocketSession.receiveMessage(): PairingMessage = json.decodeFromString((incoming.receive() as Frame.Text).readText())

private suspend fun IntegrationTestScope.pair(message: PairingMessage.Authorized): HttpResponse =
    client.post("/api/users/session/paired") {
        url.parameters.append("pairingCode", message.pairingCode)
        url.parameters.append("secret", message.secret)
    }
