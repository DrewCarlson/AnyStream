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
package anystream.service.user

import anystream.config.AnyStreamConfig
import anystream.data.UserLogin
import anystream.db.*
import anystream.models.*
import anystream.models.api.*
import anystream.util.ClientAddress
import anystream.util.ClientDevice
import anystream.util.ObjectId
import anystream.util.SqlSessionStorage
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.jooq.DSLContext
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class UserServiceTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        lateinit var dao: UserDao
        lateinit var inviteDao: InviteCodeDao
        lateinit var sessionStorage: SqlSessionStorage
        lateinit var userService: UserService

        beforeTest {
            dao = UserDao(db)
            inviteDao = InviteCodeDao(db)
            sessionStorage = SqlSessionStorage(SessionsDao(db), CoroutineScope(Dispatchers.Default))
            val loginThrottle = LoginThrottle()
            userService = UserService(
                queries = dao,
                inviteCodeDao = inviteDao,
                config = AnyStreamConfig(),
                sessionStorage = sessionStorage,
                loginThrottle = loginThrottle,
                userAccessDao = UserAccessDao(db),
                userLimitsDao = UserLimitsDao(db),
                twoStepLogin = TwoStepLogin(TwoStepDao(db), dao, loginThrottle),
            )
        }

        test("create user blank validations") {
            val body = CreateUserBody(
                username = "",
                password = "",
                inviteCode = null,
            )

            val response = userService.createUser(body)

            assertIs<CreateUserResponse.Error>(response, "Expected error but response was $response")

            assertEquals(CreateUserResponse.UsernameError.BLANK, response.usernameError)
            assertEquals(CreateUserResponse.PasswordError.BLANK, response.passwordError)
        }

        test("a display name is never blank or longer than a username") {
            val user = dao.insertUser(createUserObject(), emptySet())

            suspend fun rename(name: String): String? {
                userService.updateUser(user.id, UpdateUserBody(name, null, null), null) shouldBe UpdateUserResult.Updated
                return dao.fetchUser(user.id)?.displayName
            }
            rename(" Lea ") shouldBe "Lea"
            rename("  ") shouldBe "Lea"
            rename("a".repeat(USERNAME_LENGTH_MAX + 1)) shouldBe "a".repeat(USERNAME_LENGTH_MAX)
        }

        test("create user length validations") {
            // too short
            val tooShortBody = CreateUserBody(
                username = CharArray(USERNAME_LENGTH_MIN - 1) { '0' }.concatToString(),
                password = CharArray(PASSWORD_LENGTH_MIN - 1) { '0' }.concatToString(),
                inviteCode = null,
            )

            val response1 = userService.createUser(tooShortBody)

            assertIs<CreateUserResponse.Error>(response1, "Expected error but response was $response1")

            assertEquals(CreateUserResponse.UsernameError.TOO_SHORT, response1.usernameError)
            assertEquals(CreateUserResponse.PasswordError.TOO_SHORT, response1.passwordError)

            // too long
            val tooLongBody = CreateUserBody(
                username = CharArray(USERNAME_LENGTH_MAX + 1) { '0' }.concatToString(),
                password = CharArray(PASSWORD_LENGTH_MAX + 1) { '0' }.concatToString(),
                inviteCode = null,
            )

            val response2 = userService.createUser(tooLongBody)

            assertIs<CreateUserResponse.Error>(response2, "Expected error but response was $response2")

            assertEquals(CreateUserResponse.UsernameError.TOO_LONG, response2.usernameError)
            assertEquals(CreateUserResponse.PasswordError.TOO_LONG, response2.passwordError)
        }

        test("create user duplicate username validations") {
            val existingUser = User(
                id = UserId(ObjectId.next()),
                username = "test",
                displayName = "test",
                passwordHash = "123456",
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
                authSource = AuthSource.INTERNAL,
            )
            dao.insertUser(existingUser, emptySet())
            inviteDao.createInviteCode("test", emptySet(), ContentAccess.All, existingUser.id)

            val body = CreateUserBody(
                username = existingUser.username,
                password = "123456",
                inviteCode = "test",
            )

            val response = userService.createUser(body)

            assertIs<CreateUserResponse.Error>(response, "Expected error but response was $response")
            assertEquals(CreateUserResponse.UsernameError.ALREADY_EXISTS, response.usernameError)
            assertNull(response.passwordError)
        }

        test("create first user without invite code succeeds") {
            val body = CreateUserBody(
                username = "firstUser",
                password = "123456",
                inviteCode = null,
            )

            val response = userService.createUser(body)

            assertIs<CreateUserResponse.Success>(response, "Expected success but response was $response")
        }

        test("create second user without invite code fails") {
            val existingUser = User(
                id = UserId(ObjectId.next()),
                username = "test",
                displayName = "test",
                passwordHash = "123456",
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
                authSource = AuthSource.INTERNAL,
            )
            dao.insertUser(existingUser, emptySet())

            val body = CreateUserBody(
                username = "seconduser",
                password = "123456",
                inviteCode = null,
            )

            val response = userService.createUser(body)

            assertIs<CreateUserResponse.Error>(response)
            assertIs<CreateUserResponse.ErrorReason.SignupDisabled>(response.reason)
        }

        test("create second user with invite code succeeds") {
            val existingUser = User(
                id = UserId(ObjectId.next()),
                username = "test",
                displayName = "test",
                passwordHash = "",
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
                authSource = AuthSource.INTERNAL,
            )
            val userId = dao.insertUser(existingUser, emptySet()).shouldNotBeNull().id

            inviteDao.createInviteCode("test", emptySet(), ContentAccess.All, userId)

            val body = CreateUserBody(
                username = "seconduser",
                password = "123456",
                inviteCode = "test",
            )

            val response = userService.createUser(body)

            assertIs<CreateUserResponse.Success>(response, "Expected success response but was $response")
        }

        suspend fun login(user: User): SessionId? = sessionStorage.create(UserLogin(user, emptySet()), null)

        test("deleting a user ends their sessions") {
            val user = dao.insertUser(createUserObject(), emptySet())
            val session = login(user).shouldNotBeNull()
            sessionStorage.find(session).shouldNotBeNull().userId shouldBe user.id

            userService.deleteUser(user.id) shouldBe DeleteUserResult.DELETED

            sessionStorage.find(session) shouldBe null
        }

        test("an open socket doesn't keep a session from getting the name of its device") {
            val user = dao.insertUser(createUserObject(), emptySet())
            val session = login(user).shouldNotBeNull()

            sessionStorage.markSeen(session, device = null)
            sessionStorage.markSeen(session, ClientDevice("TV", "Android"))

            eventually(5.seconds) {
                sessionStorage.fetchSessions(user.id).single().run { deviceName to client } shouldBe ("TV" to "Android")
            }
        }

        test("a response doesn't bring back a session that ended meanwhile") {
            val user = dao.insertUser(createUserObject(), emptySet())
            val id = login(user).shouldNotBeNull().value
            val session = sessionStorage.read(id)

            sessionStorage.invalidate(id)
            sessionStorage.write(id, session)

            shouldThrow<NoSuchElementException> { sessionStorage.read(id) }
        }

        test("waiting for the end of a session notices all ways to end it") {
            val user = dao.insertUser(createUserObject(0), emptySet())
            val admin = dao.insertUser(createUserObject(1), setOf(Permission.Global))
            val current = login(user).shouldNotBeNull()
            val endings = listOf<suspend (SessionId) -> Unit>(
                { sessionStorage.invalidate(it.value) },
                { id -> sessionStorage.endSession(user.id, sessionStorage.fetchSessions(user.id).single { it.id == id }.publicId) },
                { sessionStorage.endOthers(user.id, current) },
                { userService.resetPassword(user.id, "new-password", admin.id) shouldBe ManageUserResult.Changed },
                { userService.changePermissions(user.id, setOf(Permission.ViewCollection), admin.id) shouldBe ManageUserResult.Changed },
                { userService.changeDisabled(user.id, true, admin.id) shouldBe ManageUserResult.Changed },
            )
            endings.forEach { end ->
                val session = login(dao.fetchUser(user.id).shouldNotBeNull()).shouldNotBeNull()
                coroutineScope {
                    val ended = async { sessionStorage.awaitEnd(session) }
                    delay(50.milliseconds)
                    ended.isActive shouldBe true
                    end(session)
                    withTimeout(5.seconds) { ended.await() }
                }
            }
            withTimeout(5.seconds) { sessionStorage.awaitEnd(SessionId("unknown")) }
        }

        test("the last administrator who can log in is kept while OIDC is off") {
            val admin = dao.insertUser(createUserObject(0), setOf(Permission.Global))
            val oidcAdmin = dao.insertUser(
                createUserObject(1).copy(passwordHash = null, authSource = AuthSource.OIDC),
                setOf(Permission.Global),
            )

            userService.deleteUser(admin.id) shouldBe DeleteUserResult.LAST_ADMIN
            userService.deleteUser(oidcAdmin.id) shouldBe DeleteUserResult.DELETED
        }

        test("the last administrator is kept when they can't log in") {
            val admin = dao.insertUser(
                createUserObject().copy(passwordHash = null, authSource = AuthSource.OIDC),
                setOf(Permission.Global),
            )

            userService.deleteUser(admin.id) shouldBe DeleteUserResult.LAST_ADMIN
        }

        test("a login that began before a change of the account gets no session") {
            val user = dao.insertUser(createUserObject(0), emptySet())
            val admin = dao.insertUser(createUserObject(1), setOf(Permission.Global))
            login(user).shouldNotBeNull()
            dao
                .fetchUser(user.id)
                .shouldNotBeNull()
                .lastLoginAt
                .shouldNotBeNull()

            var before = user

            suspend fun shouldRefuse(change: suspend () -> Unit) {
                before = dao.fetchUser(user.id).shouldNotBeNull()
                change()
                login(before) shouldBe null
            }
            shouldRefuse { dao.updatePassword(user.id, "Name", checkNotNull(user.passwordHash), "new-hash", null) shouldBe true }
            shouldRefuse { userService.resetPassword(user.id, "new-password", admin.id) shouldBe ManageUserResult.Changed }
            shouldRefuse { userService.changePermissions(user.id, Permission.all, admin.id) shouldBe ManageUserResult.Changed }
            shouldRefuse { userService.changeDisabled(user.id, true, admin.id) shouldBe ManageUserResult.Changed }
            // Not even with what is known about the user now.
            login(dao.fetchUser(user.id).shouldNotBeNull()) shouldBe null
            userService.changeDisabled(user.id, false, admin.id) shouldBe ManageUserResult.Changed
            login(before) shouldBe null
            login(dao.fetchUser(user.id).shouldNotBeNull()).shouldNotBeNull()
            shouldRefuse { dao.deleteUser(user.id) shouldBe DeleteUserResult.DELETED }
        }

        test("changes by administrators keep one who can log in") {
            val admin = dao.insertUser(createUserObject(0), setOf(Permission.Global))
            val oidcAdmin = dao.insertUser(
                createUserObject(1).copy(passwordHash = null, authSource = AuthSource.OIDC),
                setOf(Permission.Global),
            )
            val disabledAdmin = dao.insertUser(createUserObject(2), setOf(Permission.Global))
            userService.changeDisabled(disabledAdmin.id, true, admin.id) shouldBe ManageUserResult.Changed

            // OIDC is off, so nobody else can log in.
            val refused = ManageUserResult.Refused(ChangeUserError.Reason.LAST_ADMIN)
            userService.changeDisabled(admin.id, true, oidcAdmin.id) shouldBe refused
            userService.changePermissions(admin.id, setOf(Permission.ViewCollection), oidcAdmin.id) shouldBe refused
            userService.deleteUser(admin.id) shouldBe DeleteUserResult.LAST_ADMIN
            dao.fetchPermissions(admin.id) shouldBe setOf(Permission.Global)
        }

        test("a former administrator can't come back with their own invite") {
            val admin = dao.insertUser(createUserObject(0), setOf(Permission.Global))
            listOf(
                suspend { user: User -> userService.changeDisabled(user.id, true, admin.id) },
                suspend { user: User -> userService.changePermissions(user.id, setOf(Permission.ViewCollection), admin.id) },
            ).forEachIndexed { i, change ->
                val other = dao.insertUser(createUserObject(i + 1), setOf(Permission.Global))
                val invite = userService.createInviteCode(other.id, setOf(Permission.Global), ContentAccess.All).shouldNotBeNull()

                change(other) shouldBe ManageUserResult.Changed

                val response = userService.createUser(CreateUserBody("backdoor$i", "password", invite.secret))
                assertIs<CreateUserResponse.Error>(response)
                assertIs<CreateUserResponse.ErrorReason.SignupDisabled>(response.reason)
            }
        }

        test("an invite expires, unless it is from before they did") {
            val admin = dao.insertUser(createUserObject(), setOf(Permission.Global))
            val permissions = setOf(Permission.ViewCollection)
            val now = Clock.System.now()
            inviteDao.createInviteCode("expired", permissions, ContentAccess.All, admin.id, now - 1.seconds)
            inviteDao.createInviteCode("old", permissions, ContentAccess.All, admin.id)
            val invite = userService.createInviteCode(admin.id, permissions, ContentAccess.All).shouldNotBeNull()
            checkNotNull(invite.expiresAt) shouldBeGreaterThan now + 6.days

            val refused = userService.createUser(CreateUserBody("expired", "password", "expired"))
            assertIs<CreateUserResponse.Error>(refused)
            assertIs<CreateUserResponse.ErrorReason.SignupDisabled>(refused.reason)
            assertIs<CreateUserResponse.Success>(userService.createUser(CreateUserBody("invited", "password", "old")))
            assertIs<CreateUserResponse.Success>(userService.createUser(CreateUserBody("invited2", "password", invite.secret)))
        }

        test("a signup without an invite doesn't tell which usernames exist") {
            dao.insertUser(createUserObject(), setOf(Permission.Global))

            val answers = listOf("test0", "unknown", "x").map { userService.createUser(CreateUserBody(it, "password", null)) }

            answers.distinct() shouldBe listOf(CreateUserResponse.Error(reason = CreateUserResponse.ErrorReason.SignupDisabled))
        }

        test("only one person becomes the first administrator") {
            val answers = coroutineScope {
                List(6) { i -> async { userService.createUser(CreateUserBody("first$i", "password", null)) } }.awaitAll()
            }

            answers.filterIsInstance<CreateUserResponse.Success>().size shouldBe 1
            dao.countUsers() shouldBe 1
        }

        suspend fun tryLogin(
            username: String,
            password: String,
            address: String = "address",
        ) = userService.login(CreateSessionBody(username, password), null, ClientAddress(address))

        test("unknown users, users of the provider and wrong passwords get the same answer") {
            val hash = userService.hashPassword("password")
            dao.insertUser(createUserObject(0).copy(passwordHash = hash), emptySet())
            dao.insertUser(createUserObject(1).copy(passwordHash = null, authSource = AuthSource.OIDC), emptySet())

            val answers = listOf("test0", "test1", "unknown").map { name ->
                assertIs<LoginResult.Refused>(tryLogin(name, "wrong-password")).error
            }

            answers.distinct() shouldBe listOf(
                CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INCORRECT),
            )
            assertIs<LoginResult.Success>(tryLogin("test0", "password"))
        }

        test("a disabled user learns it only with the right password") {
            val user = dao.insertUser(createUserObject(0).copy(passwordHash = userService.hashPassword("password")), emptySet())
            val admin = dao.insertUser(createUserObject(1), setOf(Permission.Global))
            userService.changeDisabled(user.id, true, admin.id) shouldBe ManageUserResult.Changed

            assertIs<LoginResult.Refused>(tryLogin("test0", "wrong-password")).error.isDisabled shouldBe false
            assertIs<LoginResult.Refused>(tryLogin("test0", "password")).error.isDisabled shouldBe true
        }

        test("guessing at the same time doesn't get around the limit, and only locks out the guesser") {
            dao.insertUser(createUserObject().copy(passwordHash = userService.hashPassword("password")), emptySet())

            val answers = coroutineScope { List(40) { async { tryLogin("TEST0", "wrong-password") } }.awaitAll() }

            answers.count { (it as LoginResult.Refused).error.retryAfterSeconds == null } shouldBe 10
            assertIs<LoginResult.Refused>(tryLogin("test0", "password")).error.retryAfterSeconds.shouldNotBeNull()
            assertIs<LoginResult.Success>(tryLogin("test0", "password", address = "other"))
        }

        test("an open session can't be used to guess the password") {
            val user = dao.insertUser(createUserObject().copy(passwordHash = userService.hashPassword("password")), emptySet())

            suspend fun update(password: String) = userService.updateUser(user.id, UpdateUserBody("Name", "new-password", password), null)

            // Logins of someone else don't count.
            repeat(20) { tryLogin("test0", "wrong-password") }
            repeat(10) { assertIs<UpdateUserResult.Refused>(update("wrong-password")) }

            assertIs<UpdateUserResult.TooManyAttempts>(update("password"))
        }

        test("create session username invalid") {
            val body = CreateSessionBody(
                username = "",
                password = "",
            )

            val result = assertIs<LoginResult.Refused>(userService.login(body, null, ClientAddress("address"))).error
            assertEquals(CreateSessionResponse.UsernameError.INVALID, result.usernameError)
        }

        test("create session password invalid") {
            val body = CreateSessionBody(
                username = "helloworld",
                password = "",
            )

            val result = assertIs<LoginResult.Refused>(userService.login(body, null, ClientAddress("address"))).error
            assertEquals(CreateSessionResponse.PasswordError.INVALID, result.passwordError)
        }

        test("create session username not found") {
            val existingUser = User(
                id = UserId(ObjectId.next()),
                username = "test",
                displayName = "test",
                passwordHash = "123456",
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
                authSource = AuthSource.INTERNAL,
            )
            dao.insertUser(existingUser, emptySet())
            val body = CreateSessionBody(
                username = "test1",
                password = "123456",
            )

            val result = assertIs<LoginResult.Refused>(userService.login(body, null, ClientAddress("address"))).error
            assertNull(result.usernameError)
            assertEquals(CreateSessionResponse.PasswordError.INCORRECT, result.passwordError)
        }

        test("create session password incorrect") {
            val existingUser = User(
                id = UserId(ObjectId.next()),
                username = "test",
                displayName = "test",
                passwordHash = userService.hashPassword("123456"),
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
                authSource = AuthSource.INTERNAL,
            )
            dao.insertUser(existingUser, emptySet())
            val body = CreateSessionBody(
                username = "test",
                password = "1234567",
            )

            val result = assertIs<LoginResult.Refused>(userService.login(body, null, ClientAddress("address"))).error
            assertNull(result.usernameError)
            assertEquals(CreateSessionResponse.PasswordError.INCORRECT, result.passwordError)
        }

        test("hash password minimum length") {
            val password = CharArray(PASSWORD_LENGTH_MIN - 1) { '0' }.concatToString()
            assertFailsWith<IllegalArgumentException> {
                userService.hashPassword(password)
            }
        }

        test("hash password maximum length") {
            val password = CharArray(PASSWORD_LENGTH_MAX + 1) { '0' }.concatToString()
            assertFailsWith<IllegalArgumentException> {
                userService.hashPassword(password)
            }
        }

        test("hash password") {
            val password = "test123"
            val hashString = userService.hashPassword(password)
            assertNotEquals(password, hashString)
            assertTrue(
                hashString.startsWith("$2y$10$"),
                "Result should be in BCrypt format but was '$hashString'",
            )
        }

        test("hash password verification") {
            val password = "test123"
            val bcryptString = "$2y$10\$uHBdQFb5YgpLrrJzFmPXteBgDxQn6zEoCzcYO1qfVOjYOvCUr.9Qq"

            assertFalse(
                userService.verifyPassword("wrong", bcryptString),
                "Invalid password should not verify",
            )
            assertTrue(
                userService.verifyPassword(password, bcryptString),
                "Valid password should verify",
            )

            assertTrue(
                userService.verifyPassword(
                    checkPassword = password,
                    hashString = userService.hashPassword(password),
                ),
            )
        }
    })
