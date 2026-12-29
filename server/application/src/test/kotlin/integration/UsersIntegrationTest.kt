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
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.UpdateUserBody
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.api.API_KEY_HEADER
import anystream.models.api.CLIENT_HEADER
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.CreateInviteBody
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.CreateUserBody
import anystream.models.api.CreateUserResponse
import anystream.models.api.DEVICE_HEADER
import anystream.models.api.Invite
import anystream.models.api.InviteExpiry
import anystream.models.api.InviteOptions
import anystream.models.api.ManagedUser
import anystream.models.api.PairingDevice
import anystream.models.api.PairingLink
import anystream.models.api.PairingMessage
import anystream.models.api.ResetPasswordBody
import anystream.models.api.UserDevice
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.call.body
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.websocket.CloseReason
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.days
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

        test("an invite for several accounts ends with the last place, also when many sign up at the same time") {
            integrationTest {
                val admin = signupAdmin()
                val invite = createInvite(admin, CreateInviteBody(setOf(Permission.ViewCollection), name = " Family ", maxUses = 3))
                invite.name shouldBe "Family"

                val answers = coroutineScope {
                    List(20) { i -> async { signup("viewer$i", invite.secret).body<CreateUserResponse>() } }.awaitAll()
                }

                answers.count { it is CreateUserResponse.Success } shouldBe 3
                getInvites(admin).shouldBeEmpty()
                val used = getInvites(admin, "?past=1").single()
                used.useCount shouldBe 3
                used.users.map { it.user.username }.toSet() shouldBe
                    answers.filterIsInstance<CreateUserResponse.Success>().map { it.user.username }.toSet()
            }
        }

        test("an ended invite creates no account, and those it created stay") {
            integrationTest {
                val admin = signupAdmin()
                val invite = createInvite(
                    admin,
                    CreateInviteBody(setOf(Permission.ViewCollection), maxUses = null, expiry = InviteExpiry.Never),
                )
                invite.maxUses shouldBe null
                invite.expiresAt shouldBe null
                val viewer = checkNotNull(signup("viewer", invite.secret).headers[SESSION_HEADER])

                endInvite(admin, invite) shouldBe HttpStatusCode.OK

                signup("late", invite.secret)
                    .body<CreateUserResponse>()
                    .shouldBeInstanceOf<CreateUserResponse.Error>()
                    .reason shouldBe CreateUserResponse.ErrorReason.SignupDisabled
                sessionStatus(viewer) shouldBe HttpStatusCode.OK
                getInvites(admin).shouldBeEmpty()
                getInvites(admin, "?past=1").single().endedAt shouldNotBe null

                endInvite(admin, invite, "?forget=1") shouldBe HttpStatusCode.OK
                getInvites(admin, "?past=1").shouldBeEmpty()
                sessionStatus(viewer) shouldBe HttpStatusCode.OK
                endInvite(admin, invite) shouldBe HttpStatusCode.NotFound
            }
        }

        test("an invite that allows more than watching is for one account and expires") {
            integrationTest {
                val admin = signupAdmin()

                suspend fun answer(body: CreateInviteBody) = postInvite(admin, body).status
                val more = listOf(
                    Permission.Global,
                    Permission.ManageCollection,
                    Permission.ManageTorrents,
                    Permission.ConfigureSystem,
                ).map { setOf(Permission.ViewCollection, it) }
                more.forEach { permissions ->
                    answer(CreateInviteBody(permissions, maxUses = 2)) shouldBe HttpStatusCode.UnprocessableEntity
                    answer(CreateInviteBody(permissions, maxUses = null)) shouldBe HttpStatusCode.UnprocessableEntity
                    answer(CreateInviteBody(permissions, expiry = InviteExpiry.Never)) shouldBe HttpStatusCode.UnprocessableEntity
                    answer(CreateInviteBody(permissions, expiry = InviteExpiry.After(31.days.inWholeSeconds))) shouldBe
                        HttpStatusCode.UnprocessableEntity
                    answer(CreateInviteBody(permissions, expiry = InviteExpiry.After(30.days.inWholeSeconds))) shouldBe HttpStatusCode.OK
                }
                val viewer = setOf<Permission>(Permission.ViewCollection)
                listOf(0, -1, 1001).forEach { answer(CreateInviteBody(viewer, maxUses = it)) shouldBe HttpStatusCode.UnprocessableEntity }
                listOf(Long.MIN_VALUE, 0, 60, Long.MAX_VALUE).forEach {
                    answer(CreateInviteBody(viewer, expiry = InviteExpiry.After(it))) shouldBe HttpStatusCode.UnprocessableEntity
                }
                answer(CreateInviteBody(viewer, name = "x".repeat(65))) shouldBe HttpStatusCode.UnprocessableEntity
                getInvites(admin).size shouldBe more.size
                val options = client.get("/api/users/invite/options") { withSession(admin) }.body<InviteOptions>()
                options.limitsFor(viewer).allowsAnyUses shouldBe true
                more.forEach { options.limitsFor(it).run { maxUses to allowsNever } shouldBe (1 to false) }
            }
        }

        test("invites are only for administrators") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val invite = createInvite(admin)
                postInvite(viewer, CreateInviteBody(setOf(Permission.ViewCollection))).status shouldBe HttpStatusCode.Forbidden
                endInvite(viewer, invite) shouldBe HttpStatusCode.Forbidden
                listOf("/api/users/invite", "/api/users/invite?past=1", "/api/users/invite/options").forEach { path ->
                    client.get(path) { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                    client.get(path).status shouldBe HttpStatusCode.Unauthorized
                }
            }
        }

        test("all invites of a former administrator are gone") {
            integrationTest {
                val admin = signupAdmin()
                val second = signupInvited(admin, "second", Permission.Global)
                val secondId = currentUserId(second)
                val invite =
                    createInvite(second, CreateInviteBody(setOf(Permission.ViewCollection), maxUses = null, expiry = InviteExpiry.Never))
                signup("viewer", invite.secret).body<CreateUserResponse>().shouldBeInstanceOf<CreateUserResponse.Success>()

                disableUser(admin, secondId).status shouldBe HttpStatusCode.OK

                signup("late", invite.secret).body<CreateUserResponse>().shouldBeInstanceOf<CreateUserResponse.Error>()
                getInvites(admin, "?past=1").none { it.secret == invite.secret } shouldBe true
            }
        }

        test("an older app reads and ends invites as before") {
            integrationTest {
                val admin = signupAdmin()
                val created = client.post("/api/users/invite") {
                    withSession(admin)
                    contentType(ContentType.Application.Json)
                    setBody(
                        buildJsonObject {
                            put("permissions", json.encodeToJsonElement(setOf<Permission>(Permission.ViewCollection)))
                            put("access", json.encodeToJsonElement(ContentAccess.All))
                        },
                    )
                }
                created.status shouldBe HttpStatusCode.OK
                val invite = created.body<JsonObject>()
                invite.keys shouldContainAll listOf("secret", "permissions", "createdByUserId", "expiresAt", "access")
                getInvites(admin).single().run { maxUses to useCount } shouldBe (1 to 0)
                val secret = checkNotNull(invite["secret"]).jsonPrimitive.content
                client.delete("/api/users/invite/$secret") { withSession(admin) }.status shouldBe HttpStatusCode.OK
                getInvites(admin, "?past=1").shouldBeEmpty()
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

        test("a login replaces the session of the user before") {
            integrationTest {
                val admin = signupAdmin()
                val viewerId = currentUserId(signupInvited(admin, "viewer"))
                val previous = checkNotNull(login("admin").headers[SESSION_HEADER])

                val response = login("viewer", session = previous)

                val session = response.headers
                    .getAll(SESSION_HEADER)
                    .shouldNotBeNull()
                    .single()
                session shouldNotBe previous
                currentUserId(session) shouldBe viewerId
                sessionStatus(previous) shouldBe HttpStatusCode.Unauthorized

                login("viewer", "wrong-password", session).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Error>()
                sessionStatus(session) shouldBe HttpStatusCode.OK
            }
        }

        test("users see their devices and sign them out") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val phone = checkNotNull(login("viewer", device = "Lea%E2%80%99s%20phone").headers[SESSION_HEADER])
                val browser = checkNotNull(login("viewer").headers[SESSION_HEADER])

                val devices = getDevices(viewer)
                devices.map { it.isCurrent } shouldBe listOf(true, false, false)
                val phoneDevice = devices.single { it.name == "Lea\u2019s phone" && it.client == "Android" }
                val list = client.get("/api/users/session/list") { withSession(viewer) }.bodyAsText()
                listOf(viewer, phone, browser).forEach { list shouldNotContain it }

                // Administrators don't get into the devices of others either.
                getDevices(admin) shouldHaveSize 1
                signOutDevice(admin, phoneDevice.id) shouldBe HttpStatusCode.NotFound
                signOutDevice(viewer, phoneDevice.id) shouldBe HttpStatusCode.OK
                signOutDevice(viewer, phoneDevice.id) shouldBe HttpStatusCode.NotFound
                sessionStatus(phone) shouldBe HttpStatusCode.Unauthorized
                sessionStatus(browser) shouldBe HttpStatusCode.OK

                client.post("/api/users/session/revoke-others") { withSession(viewer) }.status shouldBe HttpStatusCode.OK
                sessionStatus(browser) shouldBe HttpStatusCode.Unauthorized
                sessionStatus(viewer) shouldBe HttpStatusCode.OK
                sessionStatus(admin) shouldBe HttpStatusCode.OK
            }
        }

        test("a device from before names itself when it is used") {
            integrationTest {
                signupAdmin()
                val other = checkNotNull(login("admin").headers[SESSION_HEADER])
                db.execute("UPDATE session SET last_seen_at = NULL, device_name = NULL, client = NULL")

                client.get("/api/users/session") {
                    withSession(other)
                    header(DEVICE_HEADER, "Pixel")
                    header(CLIENT_HEADER, "Android")
                }

                eventually(5.seconds) {
                    val device = getDevices(other).first()
                    device.name shouldBe "Pixel"
                    device.lastSeenAt.shouldNotBeNull()
                }
            }
        }

        test("a device that only uses a socket is seen") {
            integrationTest {
                val admin = signupAdmin()
                db.execute("UPDATE session SET last_seen_at = NULL")

                openNotifications(admin)

                eventually(5.seconds) { db.fetchValue("SELECT last_seen_at FROM session").shouldNotBeNull() }
            }
        }

        test("the sockets of a device close when it is signed out") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val kept = openNotifications(admin)
                val socket = openNotifications(viewer)

                disableUser(admin, currentUserId(viewer)).status shouldBe HttpStatusCode.OK

                withTimeout(5.seconds) {
                    socket.closeReason
                        .await()
                        .shouldNotBeNull()
                        .knownReason shouldBe CloseReason.Codes.VIOLATED_POLICY
                }
                kept.closeReason.isCompleted shouldBe false
                val refused = app.createClient { install(WebSockets) }.webSocketSession("/api/ws/notifications")
                refused.send(viewer)
                withTimeout(5.seconds) { refused.closeReason.await() }.shouldNotBeNull().message shouldBe "Authentication required"
            }
        }

        test("a message that is too large closes its socket, also before anybody is signed in") {
            integrationTest {
                listOf("notifications", "users/pair").forEach { path ->
                    val socket = app.createClient { install(WebSockets) }.webSocketSession("/api/ws/$path")
                    socket.send("a".repeat(256 * 1024 + 1))
                    withTimeout(5.seconds) { socket.closeReason.await() }.shouldNotBeNull().knownReason shouldBe CloseReason.Codes.TOO_BIG
                }
            }
        }

        test("administrators change permissions, passwords and disable users") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)

                client
                    .put("/api/users/${viewerId.value}/permissions") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(setOf(Permission.ViewCollection, Permission.ManageCollection))
                    }.status shouldBe HttpStatusCode.OK
                sessionStatus(viewer) shouldBe HttpStatusCode.Unauthorized
                val next = login("viewer")
                next.body<CreateSessionResponse.Success>().permissions shouldBe
                    setOf(Permission.ViewCollection, Permission.ManageCollection)

                resetPassword(admin, viewerId, "short").run {
                    status shouldBe HttpStatusCode.UnprocessableEntity
                    bodyAsText() shouldBe """{"passwordError":"TOO_SHORT"}"""
                }
                resetPassword(admin, viewerId, "new-password").status shouldBe HttpStatusCode.OK
                sessionStatus(checkNotNull(next.headers[SESSION_HEADER])) shouldBe HttpStatusCode.Unauthorized
                login("viewer").body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Error>()
                val last = checkNotNull(login("viewer", "new-password").headers[SESSION_HEADER])

                disableUser(admin, viewerId).status shouldBe HttpStatusCode.OK
                sessionStatus(last) shouldBe HttpStatusCode.Unauthorized
                login("viewer", "new-password").run {
                    headers[SESSION_HEADER] shouldBe null
                    body<CreateSessionResponse>() shouldBe CreateSessionResponse.Error(
                        passwordError = CreateSessionResponse.PasswordError.INCORRECT,
                        isDisabled = true,
                    )
                }

                val users = client.get("/api/users/admin") { withSession(admin) }.body<List<ManagedUser>>()
                users.map { it.user.username to it.isDisabled } shouldBe listOf("admin" to false, "viewer" to true)
                users.forEach { it.lastLoginAt.shouldNotBeNull() }
            }
        }

        test("administrators limit what a user can stream") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val userId = currentUserId(viewer)

                suspend fun change(
                    body: String,
                    session: String = admin,
                    id: String = userId.value,
                ) = client
                    .put("/api/users/$id/limits") {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }.status

                suspend fun limits() =
                    client
                        .get("/api/users/admin") { withSession(admin) }
                        .body<List<ManagedUser>>()
                        .single { it.user.id == userId }
                        .limits
                limits() shouldBe UserStreamLimits()
                change("""{"maxStreams":2,"maxBitrate":8000000,"allowsEncoding":false}""") shouldBe HttpStatusCode.OK
                val limited = UserStreamLimits(2, 8_000_000, allowsEncoding = false)
                limits() shouldBe limited
                listOf("""{"maxStreams":0}""", """{"maxBitrate":999999}""", "nonsense").forEach {
                    change(it) shouldBe HttpStatusCode.UnprocessableEntity
                }
                change("{}", session = viewer) shouldBe HttpStatusCode.Forbidden
                change("{}", id = "missing") shouldBe HttpStatusCode.NotFound
                limits() shouldBe limited
                change("{}") shouldBe HttpStatusCode.OK
                limits() shouldBe UserStreamLimits()
            }
        }

        test("only other administrators manage a user") {
            integrationTest {
                val admin = signupAdmin()
                val adminId = currentUserId(admin)
                val system = signupInvited(admin, "system", Permission.ConfigureSystem)
                val systemId = currentUserId(system)

                suspend fun statuses(
                    session: String?,
                    userId: UserId,
                ) = listOf(
                    client.put("/api/users/${userId.value}/permissions") {
                        session?.let { withSession(it) }
                        contentType(ContentType.Application.Json)
                        setBody(setOf<Permission>(Permission.Global))
                    },
                    client.put("/api/users/${userId.value}/disabled") {
                        session?.let { withSession(it) }
                        contentType(ContentType.Application.Json)
                        setBody(false)
                    },
                    client.post("/api/users/${userId.value}/password") {
                        session?.let { withSession(it) }
                        contentType(ContentType.Application.Json)
                        setBody(ResetPasswordBody("new-password"))
                    },
                ).map { it.status }.distinct()

                statuses(null, systemId) shouldBe listOf(HttpStatusCode.Unauthorized)
                statuses(system, systemId) shouldBe listOf(HttpStatusCode.Forbidden)
                statuses(system, adminId) shouldBe listOf(HttpStatusCode.Forbidden)
                statuses(admin, adminId) shouldBe listOf(HttpStatusCode.Conflict)
                statuses(admin, UserId("unknown")) shouldBe listOf(HttpStatusCode.NotFound)
                client.get("/api/users/admin") { withSession(system) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/users/admin").status shouldBe HttpStatusCode.Unauthorized
                client.get("/api/users/session/list").status shouldBe HttpStatusCode.Unauthorized
                client.post("/api/users/session/revoke-others").status shouldBe HttpStatusCode.Unauthorized
                client
                    .put("/api/users/${systemId.value}/permissions") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody("[]")
                    }.status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }

        test("a device can't be paired by one that was signed out") {
            integrationTest {
                val admin = signupAdmin()
                val stolen = checkNotNull(login("admin").headers[SESSION_HEADER])
                val socket = openPairing()
                val code = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Started>().pairingCode
                login("admin", code, stolen).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Success>()
                val authorized = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Authorized>()

                client.post("/api/users/session/revoke-others") { withSession(admin) }.status shouldBe HttpStatusCode.OK

                pair(authorized).status shouldBe HttpStatusCode.Forbidden
                getDevices(admin) shouldHaveSize 1
            }
        }

        test("too many wrong passwords have to wait") {
            integrationTest {
                signupAdmin()

                repeat(10) { login("admin", "wrong-password").headers[HttpHeaders.RetryAfter] shouldBe null }

                val response = login("admin")
                response.status shouldBe HttpStatusCode.OK
                response.headers[SESSION_HEADER] shouldBe null
                checkNotNull(response.headers[HttpHeaders.RetryAfter]).toInt() shouldBeInRange 1..61
                response
                    .body<CreateSessionResponse>()
                    .shouldBeInstanceOf<CreateSessionResponse.Error>()
                    .retryAfterSeconds
                    .shouldNotBeNull()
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

        test("only signed in devices see what they are asked to sign in") {
            integrationTest {
                val admin = signupAdmin()
                val key = createApiKey(admin)
                val socket = openPairing(name = "Living%20Room%E2%80%AE%0ATV", details = true)
                val started = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Started>()
                started.acceptsLinks shouldBe true
                val address = "/api/users/session/pairing/${started.pairingCode}"

                client.get(address).status shouldBe HttpStatusCode.Unauthorized
                client.delete(address).status shouldBe HttpStatusCode.Unauthorized
                client.get(address) { header(API_KEY_HEADER, key) }.status shouldBe HttpStatusCode.Forbidden
                client.delete(address) { header(API_KEY_HEADER, key) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/users/session/pairing/unknown") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound

                client.get(address) { withSession(admin) }.body<PairingDevice>() shouldBe PairingDevice("Living RoomTV")
                // Asking doesn't sign in anything.
                getDevices(admin) shouldHaveSize 1
                socket.receiveMessage() shouldBe PairingMessage.Scanned
                login("admin", started.pairingCode, admin).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Success>()
                pair(socket.receiveMessage().shouldBeInstanceOf()).status shouldBe HttpStatusCode.OK
                client.get(address) { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a refused device isn't signed in, and older apps are told in the way they know") {
            integrationTest {
                val admin = signupAdmin()
                listOf(true to PairingMessage.Declined, false to PairingMessage.Failed).forEach { (details, expected) ->
                    val socket = openPairing(details = details)
                    val code = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Started>().pairingCode
                    val address = "/api/users/session/pairing/$code"
                    client.delete(address) { withSession(admin) }.status shouldBe HttpStatusCode.NoContent
                    client.delete(address) { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                    login("admin", code, admin).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Error>()
                    socket.receiveMessage() shouldBe expected
                }
                getDevices(admin) shouldHaveSize 1
            }
        }

        test("an older app can approve a code with the whole link that it has scanned") {
            integrationTest {
                val admin = signupAdmin()
                val socket = openPairing()
                val code = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Started>().pairingCode
                val link = PairingLink(code, "https://media.example.com").toWebUrl()

                login("admin", link).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Error>()
                login("admin", link, admin).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Success>()

                pair(socket.receiveMessage().shouldBeInstanceOf()).status shouldBe HttpStatusCode.OK
            }
        }

        test("a pairing code ends with its connection") {
            integrationTest {
                signupAdmin()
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

internal suspend fun IntegrationTestScope.signupInvited(
    admin: String,
    username: String,
    permission: Permission = Permission.ViewCollection,
): String = checkNotNull(signup(username, createInvite(admin, permission).secret).headers[SESSION_HEADER])

private suspend fun IntegrationTestScope.createInvite(
    session: String,
    permission: Permission = Permission.ViewCollection,
): Invite =
    client
        .post("/api/users/invite") {
            withSession(session)
            contentType(ContentType.Application.Json)
            setBody(setOf(permission))
        }.body()

private suspend fun IntegrationTestScope.postInvite(
    session: String,
    body: CreateInviteBody,
): HttpResponse =
    client.post("/api/users/invite") {
        withSession(session)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

private suspend fun IntegrationTestScope.createInvite(
    session: String,
    body: CreateInviteBody,
): Invite = postInvite(session, body).body()

private suspend fun IntegrationTestScope.endInvite(
    session: String,
    invite: Invite,
    query: String = "",
): HttpStatusCode = client.delete("/api/users/invite/${invite.secret}$query") { withSession(session) }.status

private suspend fun IntegrationTestScope.getInvites(
    session: String,
    query: String = "",
): List<Invite> = client.get("/api/users/invite$query") { withSession(session) }.body()

internal suspend fun IntegrationTestScope.login(
    username: String,
    password: String = PASSWORD,
    session: String? = null,
    device: String? = null,
): HttpResponse =
    client.post("/api/users/session") {
        session?.let { withSession(it) }
        device?.let {
            header(DEVICE_HEADER, it)
            header(CLIENT_HEADER, "Android")
        }
        contentType(ContentType.Application.Json)
        setBody(CreateSessionBody(username, password))
    }

internal suspend fun IntegrationTestScope.sessionStatus(session: String): HttpStatusCode =
    client.get("/api/users/session") { withSession(session) }.status

internal suspend fun IntegrationTestScope.getDevices(session: String): List<UserDevice> =
    client.get("/api/users/session/list") { withSession(session) }.body()

internal suspend fun IntegrationTestScope.signOutDevice(
    session: String,
    id: String,
): HttpStatusCode = client.delete("/api/users/session/list/$id") { withSession(session) }.status

internal suspend fun IntegrationTestScope.disableUser(
    session: String,
    userId: UserId,
): HttpResponse =
    client.put("/api/users/${userId.value}/disabled") {
        withSession(session)
        contentType(ContentType.Application.Json)
        setBody(true)
    }

internal suspend fun IntegrationTestScope.resetPassword(
    session: String,
    userId: UserId,
    password: String,
): HttpResponse =
    client.post("/api/users/${userId.value}/password") {
        withSession(session)
        contentType(ContentType.Application.Json)
        setBody(ResetPasswordBody(password))
    }

/** Connected once the first message arrived. */
internal suspend fun IntegrationTestScope.openNotifications(session: String): DefaultWebSocketSession =
    app.createClient { install(WebSockets) }.webSocketSession("/api/ws/notifications").also {
        it.send(session)
        it.incoming.receive()
    }

internal suspend fun IntegrationTestScope.deleteUser(
    session: String,
    userId: UserId,
): HttpResponse = client.delete("/api/users/${userId.value}") { withSession(session) }

internal suspend fun IntegrationTestScope.updateUser(
    session: String,
    body: UpdateUserBody,
): HttpResponse =
    client.put("/api/users/${currentUserId(session).value}") {
        withSession(session)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

private suspend fun IntegrationTestScope.createApiKey(session: String): String =
    client
        .post("/api/api-keys") {
            withSession(session)
            contentType(ContentType.Application.Json)
            setBody(CreateApiKeyBody("test"))
        }.body<CreateApiKeyResponse>()
        .key

internal suspend fun IntegrationTestScope.openPairing(
    name: String? = null,
    details: Boolean = false,
): WebSocketSession =
    app.createClient { install(WebSockets) }.webSocketSession("/api/ws/users/pair" + if (details) "?details=true" else "") {
        name?.let { header(DEVICE_HEADER, it) }
    }

internal suspend fun WebSocketSession.receiveMessage(): PairingMessage =
    json.decodeFromString((incoming.receive() as Frame.Text).readText())

internal suspend fun IntegrationTestScope.pair(message: PairingMessage.Authorized): HttpResponse =
    client.post("/api/users/session/paired") {
        url.parameters.append("pairingCode", message.pairingCode)
        url.parameters.append("secret", message.secret)
    }
