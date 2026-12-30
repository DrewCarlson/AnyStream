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
import anystream.models.AuthSource
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.UpdateUserBody
import anystream.models.UserId
import anystream.models.api.AddAccountBody
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.HouseholdError
import anystream.models.api.ManagedUser
import anystream.models.api.PairingMessage
import anystream.models.api.PinBody
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import anystream.models.api.SwitchProfileBody
import anystream.models.api.SwitchProfileResponse
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.websocket.CloseReason
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

class HouseholdIntegrationTest :
    FunSpec({
        test("a switch ends the session before and returns the next one in the body") {
            integrationTest {
                val viewer = signupInvited(signupAdmin(), "viewer")
                val viewerId = currentUserId(viewer)
                val profile = createProfile(viewer, ProfileBody(" Lea ", AvatarColor.TEAL))
                val socket = openNotifications(viewer)
                getProfiles(viewer).map { Triple(it.user.displayName, it.user.isManaged, it.hasPin) } shouldBe
                    listOf(Triple("viewer", false, true), Triple("Lea", true, false))

                val response = switchProfile(viewer, profile)

                response.status shouldBe HttpStatusCode.OK
                response.headers[SESSION_HEADER] shouldBe null
                val switched = response.body<SwitchProfileResponse>()
                switched.token shouldNotBe viewer
                switched.user.run { Triple(id, displayName, avatarColor) } shouldBe Triple(profile, "Lea", AvatarColor.TEAL)
                switched.permissions shouldBe setOf(Permission.ViewCollection)
                sessionStatus(viewer) shouldBe HttpStatusCode.Unauthorized
                withTimeout(5.seconds) { socket.closeReason.await() }.shouldNotBeNull().knownReason shouldBe
                    CloseReason.Codes.VIOLATED_POLICY
                switchProfile(viewer, profile).status shouldBe HttpStatusCode.Unauthorized
                currentUserId(switched.token) shouldBe profile

                val back = switchProfile(switched.token, viewerId, OWNER_PIN).body<SwitchProfileResponse>()
                currentUserId(back.token) shouldBe viewerId
                sessionStatus(switched.token) shouldBe HttpStatusCode.Unauthorized
                getDevices(back.token) shouldHaveSize 1
            }
        }

        test("a token is replaced once when it switches at the same time") {
            integrationTest {
                val viewer = signupInvited(signupAdmin(), "viewer")
                val profile = createProfile(viewer)

                val statuses = coroutineScope { List(6) { async { switchProfile(viewer, profile).status } }.awaitAll() }

                statuses.count { it == HttpStatusCode.OK } shouldBe 1
                db.fetchValue("SELECT count(*) FROM session WHERE user_id = ?", profile.value) shouldBe 1
            }
        }

        test("a PIN is needed, and guessing it has to wait") {
            integrationTest {
                val viewer = signupInvited(signupAdmin(), "viewer")
                val profile = createProfile(viewer)
                val open = createProfile(viewer)
                listOf("123", "123456789", "12a4", "\u0661\u0662\u0663\u0664").forEach {
                    setPin(viewer, profile, it) shouldBe HttpStatusCode.UnprocessableEntity
                }
                setPin(viewer, profile, "1234") shouldBe HttpStatusCode.OK
                val list = send(viewer, HttpMethod.Get, "/profiles").bodyAsText()
                list shouldNotContain "\"1234\""
                list shouldNotContain "\$2"
                getProfiles(viewer).map { it.hasPin } shouldBe listOf(true, true, false)

                switchProfile(viewer, profile).status shouldBe HttpStatusCode.Forbidden
                switchProfile(viewer, profile, "0000").status shouldBe HttpStatusCode.Forbidden
                sessionStatus(viewer) shouldBe HttpStatusCode.OK
                var token = switchProfile(viewer, profile, "1234").body<SwitchProfileResponse>().token

                token = switchProfile(token, open).body<SwitchProfileResponse>().token
                val statuses = coroutineScope { List(15) { async { switchProfile(token, profile, "0000").status } }.awaitAll() }
                statuses.count { it == HttpStatusCode.Forbidden } shouldBe 10
                val refused = switchProfile(token, profile, "1234")
                refused.status shouldBe HttpStatusCode.TooManyRequests
                checkNotNull(refused.headers[HttpHeaders.RetryAfter]).toInt() shouldBeInRange 1..61
                // The others can still be used, and so can the password.
                switchProfile(token, open).status shouldBe HttpStatusCode.OK
                login("viewer").headers[SESSION_HEADER].shouldNotBeNull()
            }
        }

        test("the own PIN is checked without another session, and each PIN has its version") {
            integrationTest {
                val viewer = signupInvited(signupAdmin(), "viewer")
                val viewerId = currentUserId(viewer)
                getProfiles(viewer).single().pinVersion.shouldBeNull()
                setPin(viewer, viewerId, "1234") shouldBe HttpStatusCode.OK
                val version = getProfiles(viewer).single().pinVersion.shouldNotBeNull()
                val socket = openNotifications(viewer)

                switchProfile(viewer, viewerId).status shouldBe HttpStatusCode.Forbidden
                switchProfile(viewer, viewerId, "0000").status shouldBe HttpStatusCode.Forbidden
                val confirmed = switchProfile(viewer, viewerId, "1234").body<SwitchProfileResponse>()
                confirmed.token shouldBe viewer
                confirmed.user.id shouldBe viewerId
                confirmed.permissions shouldBe getSessionPermissions(viewer)
                socket.closeReason.isCompleted shouldBe false
                getDevices(viewer) shouldHaveSize 1
                getProfiles(viewer).single().pinVersion shouldBe version

                setPin(viewer, viewerId, "1234") shouldBe HttpStatusCode.OK
                getProfiles(viewer).single().pinVersion.shouldNotBeNull() shouldNotBe version
                repeat(11) { switchProfile(viewer, viewerId, "0000") }
                switchProfile(viewer, viewerId, "1234").status shouldBe HttpStatusCode.TooManyRequests
            }
        }

        test("a managed profile doesn't get to a manager without a PIN") {
            integrationTest {
                val admin = signupAdmin()
                val adminId = currentUserId(admin)
                val profile = createProfile(admin)
                val token = switchProfile(admin, profile).body<SwitchProfileResponse>().token
                // Like in households from before it was required.
                db.execute("UPDATE user SET pin_hash = NULL")

                setPin(token, adminId, "1234") shouldBe HttpStatusCode.NotFound
                switchProfile(token, adminId).status shouldBe HttpStatusCode.Conflict
                switchProfile(token, adminId, "1234").status shouldBe HttpStatusCode.Conflict
                sessionStatus(token) shouldBe HttpStatusCode.OK

                val other = checkNotNull(login("admin").headers[SESSION_HEADER])
                setPin(other, adminId, "1234") shouldBe HttpStatusCode.OK
                switchProfile(token, adminId).status shouldBe HttpStatusCode.Forbidden
                switchProfile(token, adminId, "1234").body<SwitchProfileResponse>().permissions shouldBe setOf(Permission.Global)
            }
        }

        test("managed profiles only watch, and nobody gets into the profiles of others") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)
                val profile = createProfile(viewer)
                val other = createProfile(viewer)
                val token = switchProfile(viewer, profile).body<SwitchProfileResponse>().token

                suspend fun statuses(
                    session: String,
                    userId: UserId,
                ) = listOf(
                    send(session, HttpMethod.Put, "/profiles/$userId", ProfileBody("Name")).status,
                    setPin(session, userId, null),
                    send(session, HttpMethod.Delete, "/profiles/$userId").status,
                ).distinct()

                listOf(viewerId, profile, other).forEach { statuses(token, it) shouldBe listOf(HttpStatusCode.NotFound) }
                send(token, HttpMethod.Post, "/profiles", ProfileBody("Name")).status shouldBe HttpStatusCode.Conflict
                // Not even an administrator, who can only do it as one.
                listOf(viewerId, profile).forEach { statuses(admin, it) shouldBe listOf(HttpStatusCode.NotFound) }
                listOf(viewerId, profile, UserId("unknown")).forEach { switchProfile(admin, it).status shouldBe HttpStatusCode.NotFound }
                getProfiles(admin) shouldHaveSize 1
                getProfiles(token).flatMap { listOfNotNull(it.access, it.limits) }.shouldBeEmpty()
                client.get("/api/users/admin") { withSession(token) }.status shouldBe HttpStatusCode.Forbidden
                client.request("/api/household/profiles").status shouldBe HttpStatusCode.Unauthorized
                // It has no password that could be set.
                updateUser(token, UpdateUserBody("Name", "password", "password")).status shouldBe HttpStatusCode.UnprocessableEntity

                val again = checkNotNull(login("viewer").headers[SESSION_HEADER])
                send(again, HttpMethod.Delete, "/profiles/$viewerId").status shouldBe HttpStatusCode.Forbidden
                send(again, HttpMethod.Delete, "/profiles/$profile").status shouldBe HttpStatusCode.OK
                sessionStatus(token) shouldBe HttpStatusCode.Unauthorized
                switchProfile(again, profile).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("invalid profiles are refused") {
            integrationTest {
                val viewer = signupInvited(signupAdmin(), "viewer")
                listOf(
                    ProfileBody(" "),
                    ProfileBody("a".repeat(25)),
                    ProfileBody("Name", access = ContentAccess(maxAge = -1)),
                    ProfileBody("Name", ownerPin = "12"),
                ).forEach {
                    send(viewer, HttpMethod.Post, "/profiles", it).status shouldBe HttpStatusCode.UnprocessableEntity
                }
                val body = ProfileBody("Name", ownerPin = OWNER_PIN)
                coroutineScope { List(12) { async { send(viewer, HttpMethod.Post, "/profiles", body).status } }.awaitAll() }
                    .count { it == HttpStatusCode.OK } shouldBe 10
                getProfiles(viewer) shouldHaveSize 11
            }
        }

        test("the limits of a profile and of the user who manages it both apply") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)
                val profile = createProfile(viewer, ProfileBody("Lea", access = ContentAccess(maxAge = 12)))

                suspend fun limits() = getProfiles(viewer).single { it.user.isManaged }.run { access to limits }

                suspend fun limitViewer(access: ContentAccess) =
                    client.request("/api/users/$viewerId/access") {
                        method = HttpMethod.Put
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(access)
                    }
                limits() shouldBe (ContentAccess(maxAge = 12) to ContentAccess(maxAge = 12))

                limitViewer(ContentAccess(maxAge = 6))
                limits() shouldBe (ContentAccess(maxAge = 6) to ContentAccess(maxAge = 12))

                send(viewer, HttpMethod.Put, "/profiles/$profile", ProfileBody("Lea", access = ContentAccess.All))
                limits() shouldBe (ContentAccess(maxAge = 6) to ContentAccess.All)
                limitViewer(ContentAccess.All)
                limits() shouldBe (ContentAccess.All to ContentAccess.All)
            }
        }

        test("signing out the user who manages profiles ends the sessions of the profiles") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)
                val profile = createProfile(viewer, ProfileBody("Lea"))

                suspend fun openProfile(password: String = "supersecret"): String {
                    val session = checkNotNull(login("viewer", password).headers[SESSION_HEADER])
                    return switchProfile(session, profile).body<SwitchProfileResponse>().token
                }

                val listed = openProfile()
                val device = getDevices(viewer).single { !it.isCurrent }
                device.profileName shouldBe "Lea"
                getDevices(listed).map { it.isCurrent to it.profileName } shouldBe listOf(true to null)
                signOutDevice(viewer, device.id) shouldBe HttpStatusCode.OK
                sessionStatus(listed) shouldBe HttpStatusCode.Unauthorized

                val beforePassword = openProfile()
                updateUser(viewer, UpdateUserBody("viewer", "new-password", "supersecret")).status shouldBe HttpStatusCode.OK
                sessionStatus(beforePassword) shouldBe HttpStatusCode.Unauthorized
                sessionStatus(viewer) shouldBe HttpStatusCode.OK

                val beforeDisabled = openProfile("new-password")
                disableUser(admin, viewerId).status shouldBe HttpStatusCode.OK
                sessionStatus(beforeDisabled) shouldBe HttpStatusCode.Unauthorized
            }
        }

        test("administrators see managed profiles as users that older apps can read") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)
                val profile = createProfile(viewer)

                val response = client.get("/api/users/admin") { withSession(admin) }
                response.bodyAsText() shouldNotContain "MANAGED"
                val users = response.body<List<ManagedUser>>()
                users.map { it.user.id to it.managedBy } shouldBe
                    listOf(currentUserId(admin) to null, viewerId to null, profile to viewerId)
                users.last().authSource shouldBe AuthSource.INTERNAL

                resetPassword(admin, profile, "new-password").status shouldBe HttpStatusCode.Conflict
                client
                    .request("/api/users/$profile/permissions") {
                        method = HttpMethod.Put
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(setOf<Permission>(Permission.Global))
                    }.status shouldBe HttpStatusCode.Conflict

                disableUser(admin, profile).status shouldBe HttpStatusCode.OK
                getProfiles(viewer) shouldHaveSize 1
                switchProfile(viewer, profile).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a device that is paired from a managed profile gets the same profile") {
            integrationTest {
                val admin = signupAdmin()
                val adminId = currentUserId(admin)
                setPin(admin, adminId, "1234")
                val profile = createProfile(admin)
                val token = switchProfile(admin, profile).body<SwitchProfileResponse>().token
                val socket = openPairing()
                val code = socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Started>().pairingCode

                login(profile.value, code, token).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Success>()
                val paired = pair(socket.receiveMessage().shouldBeInstanceOf<PairingMessage.Authorized>())

                paired.body<CreateSessionResponse.Success>().run {
                    user.id shouldBe profile
                    permissions shouldBe setOf(Permission.ViewCollection)
                }
                val session = checkNotNull(paired.headers[SESSION_HEADER])
                switchProfile(session, adminId).status shouldBe HttpStatusCode.Forbidden
                switchProfile(session, adminId, "1234").body<SwitchProfileResponse>().permissions shouldBe setOf(Permission.Global)
                // The username of a profile is no way to log in.
                login(profile.value).body<CreateSessionResponse>().shouldBeInstanceOf<CreateSessionResponse.Error>()
            }
        }

        test("switching back doesn't give more permissions than the login did") {
            integrationTest {
                val admin = signupAdmin()
                val adminId = currentUserId(admin)
                setPin(admin, adminId, "1234")
                val profile = createProfile(admin)
                // Like a login of a linked account whose groups at the provider allow less.
                db.execute("UPDATE session SET data = replace(data, 'Global', 'ViewCollection')")
                getSessionPermissions(admin) shouldBe setOf(Permission.ViewCollection)

                val token = switchProfile(admin, profile).body<SwitchProfileResponse>().token
                val back = switchProfile(token, adminId, "1234").body<SwitchProfileResponse>()

                back.permissions shouldBe setOf(Permission.ViewCollection)
                getSessionPermissions(back.token) shouldBe setOf(Permission.ViewCollection)
            }
        }

        test("who can manage the server needs a PIN before they share their device, and keeps it") {
            integrationTest {
                val viewer = signupInvited(signupAdmin(), "viewer", Permission.Global)
                val viewerId = currentUserId(viewer)
                getProfiles(viewer).single().needsPin shouldBe true
                val refused = send(viewer, HttpMethod.Post, "/profiles", ProfileBody("Lea"))
                refused.status shouldBe HttpStatusCode.PreconditionFailed
                refused.body<HouseholdError>().reason shouldBe HouseholdError.Reason.OWNER_PIN_REQUIRED
                getProfiles(viewer).map { it.hasPin } shouldBe listOf(false)

                val profile = createProfile(viewer)
                getProfiles(viewer).first().hasPin shouldBe true
                // It doesn't replace the one that is there.
                send(viewer, HttpMethod.Post, "/profiles", ProfileBody("Tom", ownerPin = "9999")).status shouldBe HttpStatusCode.OK
                setPin(viewer, viewerId, null) shouldBe HttpStatusCode.PreconditionFailed
                val token = switchProfile(viewer, profile).body<SwitchProfileResponse>().token
                val back = switchProfile(token, viewerId, OWNER_PIN).body<SwitchProfileResponse>().token

                db.execute("UPDATE user SET pin_hash = NULL")
                switchProfile(back, profile).status shouldBe HttpStatusCode.PreconditionFailed
                sessionStatus(back) shouldBe HttpStatusCode.OK
                setPin(back, viewerId, "4321") shouldBe HttpStatusCode.OK
                switchProfile(back, profile).status shouldBe HttpStatusCode.OK
            }
        }

        test("who can only watch shares their device without a PIN, and can remove it") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)
                val friend = signupInvited(admin, "friend")
                val friendId = currentUserId(friend)
                val child = send(viewer, HttpMethod.Post, "/profiles", ProfileBody("Lea")).body<Profile>().user.id
                addAccount(viewer, AddAccountBody("friend", PASSWORD)).body<Profile>().hasPin shouldBe false
                getProfiles(viewer).map { it.hasPin to it.needsPin } shouldBe listOf(false to false, false to null, false to null)

                val token = switchProfile(viewer, child).body<SwitchProfileResponse>().token
                val friendToken = switchProfile(token, friendId).body<SwitchProfileResponse>().token
                val back = switchProfile(friendToken, viewerId).body<SwitchProfileResponse>().token

                listOf(back to viewerId, friend to friendId).forEach { (session, id) ->
                    setPin(session, id, "4321") shouldBe HttpStatusCode.OK
                    setPin(session, id, null) shouldBe HttpStatusCode.OK
                }
                getProfiles(back).map { it.hasPin } shouldBe listOf(false, false, false)
            }
        }

        test("an account is added by its password, and its PIN only lets others watch") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)
                val editor = signupInvited(admin, "editor", Permission.Global)
                val editorId = currentUserId(editor)
                val child = createProfile(viewer)

                suspend fun refusal(body: AddAccountBody) = addAccount(viewer, body).body<HouseholdError>()
                refusal(AddAccountBody("editor", "wrong-password")).run {
                    reason shouldBe HouseholdError.Reason.LOGIN_REFUSED
                    login?.passwordError shouldBe CreateSessionResponse.PasswordError.INCORRECT
                }
                refusal(AddAccountBody("editor", PASSWORD)).reason shouldBe HouseholdError.Reason.PIN_REQUIRED
                refusal(AddAccountBody("viewer", PASSWORD)).reason shouldBe HouseholdError.Reason.IN_HOUSEHOLD
                getProfiles(viewer) shouldHaveSize 2
                val added = addAccount(viewer, AddAccountBody("editor", PASSWORD, pin = "5678")).body<Profile>()
                listOf(added.user.id, added.user.isManaged, added.hasPin, added.addedTo) shouldBe listOf(editorId, false, true, "viewer")
                refusal(AddAccountBody("editor", PASSWORD)).reason shouldBe HouseholdError.Reason.IN_HOUSEHOLD
                getProfiles(viewer).map { it.user.id }.toSet() shouldBe setOf(viewerId, child, editorId)

                // Nobody else changes it, and it can't remove its PIN.
                setPin(viewer, editorId, null) shouldBe HttpStatusCode.NotFound
                send(viewer, HttpMethod.Delete, "/profiles/$editorId").status shouldBe HttpStatusCode.NotFound
                setPin(editor, editorId, null) shouldBe HttpStatusCode.PreconditionFailed
                val childToken = switchProfile(viewer, child).body<SwitchProfileResponse>().token
                switchProfile(childToken, editorId).status shouldBe HttpStatusCode.Forbidden
                send(childToken, HttpMethod.Delete, "/accounts/$editorId").status shouldBe HttpStatusCode.NotFound
                addAccount(childToken, AddAccountBody("editor", PASSWORD)).status shouldBe HttpStatusCode.Conflict

                val switched = switchProfile(childToken, editorId, "5678").body<SwitchProfileResponse>()
                switched.permissions shouldBe setOf(Permission.ViewCollection)
                getSessionPermissions(switched.token) shouldBe setOf(Permission.ViewCollection)
                client.get("/api/users/admin") { withSession(switched.token) }.status shouldBe HttpStatusCode.Forbidden
                getSessionPermissions(editor) shouldBe setOf(Permission.Global)
                send(switched.token, HttpMethod.Post, "/profiles", ProfileBody("Name", ownerPin = "1111")).status shouldBe
                    HttpStatusCode.Conflict
                setPin(switched.token, viewerId, "1111") shouldBe HttpStatusCode.NotFound
                switchProfile(switched.token, viewerId).status shouldBe HttpStatusCode.Forbidden
                switchProfile(switched.token, viewerId, OWNER_PIN).body<SwitchProfileResponse>().permissions shouldBe
                    setOf(Permission.ViewCollection)

                // Where the account signed in, it doesn't get to the others.
                getProfiles(editor).map { it.user.id } shouldBe listOf(editorId)
                switchProfile(editor, viewerId, OWNER_PIN).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("nobody switches to an account that can manage the server without its PIN") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val friend = signupInvited(admin, "friend", Permission.Global)
                val friendId = currentUserId(friend)
                val child = createProfile(viewer)
                addAccount(viewer, AddAccountBody("friend", PASSWORD)).body<HouseholdError>().reason shouldBe
                    HouseholdError.Reason.PIN_REQUIRED
                addAccount(viewer, AddAccountBody("friend", PASSWORD, pin = "5678")).body<Profile>().hasPin shouldBe true
                setPin(friend, friendId, null) shouldBe HttpStatusCode.PreconditionFailed

                val token = switchProfile(viewer, child).body<SwitchProfileResponse>().token
                switchProfile(token, friendId).status shouldBe HttpStatusCode.Forbidden
                // Like an account that was allowed more after it was added.
                db.execute("UPDATE user SET pin_hash = NULL WHERE id = ?", friendId.value)
                switchProfile(token, friendId).status shouldBe HttpStatusCode.Conflict
                sessionStatus(token) shouldBe HttpStatusCode.OK
            }
        }

        test("nothing that is created with the PIN of an account outlives its time in the household") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val friend = signupInvited(admin, "friend")
                val child = createProfile(viewer)
                addAccount(viewer, AddAccountBody("friend", PASSWORD, pin = "5678")).status shouldBe HttpStatusCode.OK
                val calendar = "/api/new-episodes/calendar"

                suspend fun statuses(session: String) =
                    listOf(
                        HttpMethod.Post to "/api/api-keys",
                        HttpMethod.Put to "/api/scrobbling/TRAKT",
                        HttpMethod.Post to "/api/scrobbling/TRAKT/login",
                        HttpMethod.Post to calendar,
                        HttpMethod.Get to calendar,
                    ).map { (method, path) ->
                        client
                            .request(path) {
                                this.method = method
                                withSession(session)
                                if (path.endsWith("api-keys")) {
                                    contentType(ContentType.Application.Json)
                                    setBody(CreateApiKeyBody("Kodi"))
                                }
                            }.status
                    }
                statuses(friend) shouldNotContain HttpStatusCode.Forbidden
                val childToken = switchProfile(viewer, child).body<SwitchProfileResponse>().token
                statuses(childToken) shouldNotContain HttpStatusCode.Forbidden

                val token = switchProfile(childToken, currentUserId(friend), "5678").body<SwitchProfileResponse>().token
                statuses(token).distinct() shouldBe listOf(HttpStatusCode.Forbidden)

                val friendId = currentUserId(friend)
                setPin(token, friendId, "9999") shouldBe HttpStatusCode.Forbidden
                send(token, HttpMethod.Delete, "/accounts/$friendId").status shouldBe HttpStatusCode.Forbidden
                client.post("/api/users/session/revoke-others") { withSession(token) }.status shouldBe HttpStatusCode.Forbidden
                client.delete("/api/users/session/list/unknown") { withSession(token) }.status shouldBe HttpStatusCode.Forbidden
                setPin(friend, friendId, "9999") shouldBe HttpStatusCode.OK
            }
        }

        test("both sides end it, which signs out the devices of the household and keeps the account") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val friend = signupInvited(admin, "friend")
                val friendId = currentUserId(friend)

                suspend fun openFriend(): String {
                    addAccount(viewer, AddAccountBody("friend", PASSWORD, pin = "5678", ownerPin = OWNER_PIN)).status shouldBe
                        HttpStatusCode.OK
                    val device = checkNotNull(login("viewer").headers[SESSION_HEADER])
                    return switchProfile(device, friendId, "5678").body<SwitchProfileResponse>().token
                }
                listOf(viewer, friend).forEach { side ->
                    val token = openFriend()
                    getDevices(viewer).mapNotNull { it.profileName } shouldBe listOf("friend")
                    send(admin, HttpMethod.Delete, "/accounts/$friendId").status shouldBe HttpStatusCode.NotFound
                    send(side, HttpMethod.Delete, "/accounts/$friendId").status shouldBe HttpStatusCode.OK
                    sessionStatus(token) shouldBe HttpStatusCode.Unauthorized
                    sessionStatus(friend) shouldBe HttpStatusCode.OK
                    getProfiles(viewer) shouldHaveSize 1
                }

                val token = openFriend()
                updateUser(viewer, UpdateUserBody("viewer", "new-password", PASSWORD)).status shouldBe HttpStatusCode.OK
                sessionStatus(token) shouldBe HttpStatusCode.Unauthorized
                sessionStatus(friend) shouldBe HttpStatusCode.OK
            }
        }

        test("an account with its own profiles stays apart, and is kept when the household is deleted") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)
                val friend = signupInvited(admin, "friend")
                val profile = createProfile(friend)
                val body = AddAccountBody("friend", PASSWORD, ownerPin = OWNER_PIN)
                addAccount(viewer, body).body<HouseholdError>().reason shouldBe HouseholdError.Reason.HAS_PROFILES
                send(friend, HttpMethod.Delete, "/profiles/$profile").status shouldBe HttpStatusCode.OK
                addAccount(viewer, body).status shouldBe HttpStatusCode.OK
                val token = switchProfile(viewer, currentUserId(friend), OWNER_PIN).body<SwitchProfileResponse>().token

                client
                    .request("/api/users/$viewerId") {
                        method = HttpMethod.Delete
                        withSession(admin)
                    }.status shouldBe HttpStatusCode.OK

                sessionStatus(token) shouldBe HttpStatusCode.Unauthorized
                getProfiles(friend).single().addedTo.shouldBeNull()
            }
        }
    })

/** Of the users who manage profiles in these tests. */
private const val OWNER_PIN = "1234"
private const val PASSWORD = "supersecret"

private suspend fun IntegrationTestScope.addAccount(
    session: String,
    body: AddAccountBody,
): HttpResponse = send(session, HttpMethod.Post, "/accounts", body)

private suspend fun IntegrationTestScope.getSessionPermissions(session: String): Set<Permission> =
    client.get("/api/users/session") { withSession(session) }.body<CreateSessionResponse.Success>().permissions

private suspend fun IntegrationTestScope.send(
    session: String,
    method: HttpMethod,
    path: String,
    body: Any? = null,
): HttpResponse =
    client.request("/api/household$path") {
        this.method = method
        withSession(session)
        if (body != null) {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

private suspend fun IntegrationTestScope.getProfiles(session: String): List<Profile> = send(session, HttpMethod.Get, "/profiles").body()

internal suspend fun IntegrationTestScope.createProfile(
    session: String,
    body: ProfileBody = ProfileBody("Profile"),
): UserId =
    send(session, HttpMethod.Post, "/profiles", ProfileBody(body.name, body.avatarColor, body.access, OWNER_PIN))
        .body<Profile>()
        .user.id

private suspend fun IntegrationTestScope.setPin(
    session: String,
    userId: UserId,
    pin: String?,
): HttpStatusCode = send(session, HttpMethod.Put, "/profiles/$userId/pin", PinBody(pin)).status

internal suspend fun IntegrationTestScope.switchProfile(
    session: String,
    userId: UserId,
    pin: String? = null,
): HttpResponse = send(session, HttpMethod.Post, "/switch", SwitchProfileBody(userId, pin))
