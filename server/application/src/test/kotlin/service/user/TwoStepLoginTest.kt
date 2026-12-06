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
package anystream.service.user

import anystream.config.AnyStreamConfig
import anystream.data.UserLogin
import anystream.db.InviteCodeDao
import anystream.db.SessionsDao
import anystream.db.TwoStepDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.UserLimitsDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createUserObject
import anystream.models.AuthSource
import anystream.models.User
import anystream.models.UserId
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.CreateSessionResponse.CodeError
import anystream.models.api.TwoStepError
import anystream.models.api.TwoStepRecoveryCodes
import anystream.models.api.TwoStepResult
import anystream.models.api.TwoStepSetup
import anystream.models.api.TwoStepStatus
import anystream.util.ClientAddress
import anystream.util.SqlSessionStorage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val PASSWORD = "password"

class TwoStepLoginTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val server by bindForTest({ TwoStepServer(db) })

        test("codes are needed once one was confirmed") {
            val user = server.insertUser()
            server.twoStep.fetchStatus(user.id) shouldBe TwoStepStatus(isAvailable = true, isEnabled = false)

            val setup = server.startSetup(user)
            setup.uri shouldBe "otpauth://totp/AnyStream:test0?secret=${setup.secret}&issuer=AnyStream"
            server.login().shouldBeInstanceOf<LoginResult.Success>()
            server.refusal(server.twoStep.confirmSetup(user.id, "wrong")) shouldBe TwoStepError.Reason.WRONG_CODE
            server.login().shouldBeInstanceOf<LoginResult.Success>()

            val codes = server.confirmSetup(user, setup)
            codes shouldHaveSize 10
            codes.toSet() shouldHaveSize 10
            codes.forEach { it shouldMatch "([A-Z2-7]{4}-){3}[A-Z2-7]{4}" }
            server.twoStep.fetchStatus(user.id) shouldBe TwoStepStatus(isAvailable = true, isEnabled = true, recoveryCodesLeft = 10)
            server.loginError() shouldBe CodeError.REQUIRED
            server.loginError(" ") shouldBe CodeError.REQUIRED
            server.login(password = "wrong-password").error.codeError shouldBe null
        }

        test("a code only works once, also at the same time and for the setup") {
            val user = server.insertUser()
            val setup = server.startSetup(user)
            server.confirmSetup(user, setup)
            server.loginError(server.code(setup)) shouldBe CodeError.INCORRECT

            server.now += 30.seconds
            val code = server.code(setup)
            val logins = coroutineScope { List(5) { async { server.login(code) } }.awaitAll() }

            logins.count { it is LoginResult.Success } shouldBe 1
            server.now += 30.seconds
            server.login(server.code(setup).chunked(3).joinToString(" ")).shouldBeInstanceOf<LoginResult.Success>()
        }

        test("clocks can differ by one step, but no code before the last one works") {
            val user = server.insertUser()
            val setup = server.startSetup(user)
            server.confirmSetup(user, setup)
            server.now += 300.seconds

            server.loginError(server.code(setup, steps = 2)) shouldBe CodeError.INCORRECT
            server.login(server.code(setup, steps = 1)).shouldBeInstanceOf<LoginResult.Success>()
            server.loginError(server.code(setup)) shouldBe CodeError.INCORRECT
            server.now += 90.seconds
            server.loginError(server.code(setup, steps = -2)) shouldBe CodeError.INCORRECT
            server.login(server.code(setup, steps = -1)).shouldBeInstanceOf<LoginResult.Success>()
        }

        test("each recovery code works once, however it is typed") {
            val user = server.insertUser()
            val codes = server.confirmSetup(user, server.startSetup(user))

            server.login(codes[0]).shouldBeInstanceOf<LoginResult.Success>()
            server.loginError(codes[0]) shouldBe CodeError.INCORRECT
            server.login(codes[1].lowercase().replace('-', ' ')).shouldBeInstanceOf<LoginResult.Success>()
            server.twoStep.fetchStatus(user.id).recoveryCodesLeft shouldBe 8

            val next = server.twoStep
                .replaceRecoveryCodes(user.id, PASSWORD)
                .shouldBeInstanceOf<TwoStepResult.Done<TwoStepRecoveryCodes>>()
                .value.codes
            server.twoStep.fetchStatus(user.id).recoveryCodesLeft shouldBe 10
            server.loginError(codes[2]) shouldBe CodeError.INCORRECT
            server.login(next[2]).shouldBeInstanceOf<LoginResult.Success>()
        }

        test("the database has no recovery codes in plain text") {
            val user = server.insertUser()
            val codes = server.confirmSetup(user, server.startSetup(user)).map { it.replace("-", "") }

            val stored = db.fetch("SELECT code_hash FROM user_recovery_code").map { it.get(0, String::class.java) }

            stored shouldHaveSize 10
            stored.none { hash -> codes.any { it.equals(hash, ignoreCase = true) } } shouldBe true
        }

        test("wrong codes have to wait, also from other addresses") {
            val user = server.insertUser()
            val setup = server.startSetup(user)
            server.confirmSetup(user, setup)
            server.now += 60.seconds

            repeat(10) { server.login("wrong", address = "10.0.0.$it").error.retryAfterSeconds shouldBe null }

            val refused = server.login(server.code(setup), address = "10.0.0.20").error
            refused.retryAfterSeconds.shouldNotBeNull()
            refused.codeError shouldBe CodeError.INCORRECT
            // Older apps only know this one.
            refused.passwordError shouldBe CreateSessionResponse.PasswordError.INCORRECT
        }

        test("the right password doesn't give attempts back") {
            val user = server.insertUser()
            server.confirmSetup(user, server.startSetup(user))

            List(20) { server.login().error.retryAfterSeconds }.count { it == null } shouldBe 10
        }

        test("changes need the password") {
            val user = server.insertUser()
            val twoStep = server.twoStep
            val wrong = TwoStepError.Reason.WRONG_PASSWORD
            server.refusal(twoStep.startSetup(user.id, "wrong")) shouldBe wrong
            server.refusal(twoStep.replaceRecoveryCodes(user.id, PASSWORD)) shouldBe TwoStepError.Reason.NOT_ENABLED
            server.confirmSetup(user, server.startSetup(user))

            server.refusal(twoStep.disable(user.id, "wrong")) shouldBe wrong
            server.refusal(twoStep.replaceRecoveryCodes(user.id, "wrong")) shouldBe wrong
            server.refusal(twoStep.startSetup(user.id, PASSWORD)) shouldBe TwoStepError.Reason.ALREADY_ENABLED
            server.loginError() shouldBe CodeError.REQUIRED

            twoStep.disable(user.id, PASSWORD) shouldBe TwoStepResult.Done(Unit)
            server.login().shouldBeInstanceOf<LoginResult.Success>()
            repeat(10) { server.refusal(twoStep.disable(user.id, "wrong")) shouldBe wrong }
            server.refusal(twoStep.startSetup(user.id, PASSWORD)) shouldBe TwoStepError.Reason.TOO_MANY_ATTEMPTS
        }

        test("only the last setup can be confirmed, and only once") {
            val user = server.insertUser()
            server.refusal(server.twoStep.confirmSetup(user.id, "123456")) shouldBe TwoStepError.Reason.SETUP_EXPIRED
            val first = server.startSetup(user)
            val second = server.startSetup(user)

            server.refusal(server.twoStep.confirmSetup(user.id, server.code(first))) shouldBe TwoStepError.Reason.WRONG_CODE
            server.confirmSetup(user, second)
            server.refusal(server.twoStep.confirmSetup(user.id, server.code(second))) shouldBe TwoStepError.Reason.ALREADY_ENABLED

            server.twoStep.fetchStatus(user.id).recoveryCodesLeft shouldBe 10
        }

        test("a login that began when the password was enough gets no session") {
            val user = server.insertUser()
            val login = server.login().shouldBeInstanceOf<LoginResult.Success>().login

            server.confirmSetup(user, server.startSetup(user))

            server.sessions.create(login, null) shouldBe null
        }

        test("users without a password never need a code") {
            listOf(AuthSource.OIDC to "hash from before", AuthSource.MANAGED to null).forEachIndexed { index, (source, hash) ->
                val user = server.users.insertUser(createUserObject(index).copy(passwordHash = hash, authSource = source), emptySet())
                server.twoStep.fetchStatus(user.id) shouldBe TwoStepStatus(isAvailable = false, isEnabled = false)
                server.refusal(server.twoStep.startSetup(user.id, PASSWORD)) shouldBe TwoStepError.Reason.NO_PASSWORD
            }
            server.twoStep.fetchStatus(UserId("missing")).isAvailable shouldBe false
        }

        test("an administrator removes it and signs the user out") {
            val user = server.insertUser()
            val admin = server.users.insertUser(createUserObject(1), emptySet())
            val setup = server.startSetup(user)
            server.confirmSetup(user, setup)
            server.now += 30.seconds
            val login = server.login(server.code(setup)).shouldBeInstanceOf<LoginResult.Success>().login
            val session = server.sessions.create(login, null).shouldNotBeNull()
            server.service
                .getManagedUsers()
                .filter { it.hasTwoStepLogin }
                .map { it.user.id } shouldBe listOf(user.id)

            server.service.removeTwoStepLogin(user.id, user.id).shouldBeInstanceOf<ManageUserResult.Refused>()
            server.sessions.find(session).shouldNotBeNull()
            server.service.removeTwoStepLogin(user.id, admin.id) shouldBe ManageUserResult.Changed

            server.sessions.find(session) shouldBe null
            val next = server.login().shouldBeInstanceOf<LoginResult.Success>().login
            val nextSession = server.sessions.create(next, null).shouldNotBeNull()
            // Nothing is left to remove, so nobody has to sign in again.
            server.service.removeTwoStepLogin(user.id, admin.id) shouldBe ManageUserResult.Changed
            server.sessions.find(nextSession).shouldNotBeNull()
        }

        test("a disabled user is told so without a code") {
            val user = server.insertUser()
            server.confirmSetup(user, server.startSetup(user))
            server.users.insertUser(createUserObject(1), emptySet())
            server.users.updateDisabled(user.id, isDisabled = true, isOidcEnabled = false)

            val error = server.login().error

            error.isDisabled shouldBe true
            error.codeError shouldBe null
        }

        test("a paired device needs no code") {
            val user = server.insertUser()
            server.confirmSetup(user, server.startSetup(user))
            val stored = server.users.fetchUser(user.id).shouldNotBeNull()
            val session = server.sessions.create(UserLogin(stored, emptySet()), null).shouldNotBeNull()
            val code = server.service.pairingCodes.start()

            server.service
                .login(CreateSessionBody(user.username, code), session, ClientAddress("address"))
                .shouldBeInstanceOf<LoginResult.Paired>()
        }
    })

private val LoginResult.error: CreateSessionResponse.Error get() = shouldBeInstanceOf<LoginResult.Refused>().error

private class TwoStepServer(
    db: DSLContext,
) {
    var now = Instant.fromEpochSeconds(1_800_000_000)
    val users = UserDao(db)
    val sessions = SqlSessionStorage(SessionsDao(db), CoroutineScope(Dispatchers.Default))
    private val throttle = LoginThrottle()
    private val clock = object : Clock {
        override fun now(): Instant = this@TwoStepServer.now
    }
    val twoStep = TwoStepLogin(TwoStepDao(db), users, throttle, clock)
    val service = UserService(
        queries = users,
        inviteCodeDao = InviteCodeDao(db),
        config = AnyStreamConfig(),
        sessionStorage = sessions,
        loginThrottle = throttle,
        userAccessDao = UserAccessDao(db),
        userLimitsDao = UserLimitsDao(db),
        twoStepLogin = twoStep,
    )

    suspend fun insertUser(): User = users.insertUser(createUserObject().copy(passwordHash = hashSecret(PASSWORD)), emptySet())

    suspend fun login(
        code: String? = null,
        password: String = PASSWORD,
        address: String = "10.0.0.1",
    ): LoginResult = service.login(CreateSessionBody("test0", password, code), null, ClientAddress(address))

    suspend fun loginError(code: String? = null): CodeError? = login(code).error.codeError

    suspend fun startSetup(user: User): TwoStepSetup =
        twoStep.startSetup(user.id, PASSWORD).shouldBeInstanceOf<TwoStepResult.Done<TwoStepSetup>>().value

    suspend fun confirmSetup(
        user: User,
        setup: TwoStepSetup,
    ): List<String> =
        twoStep
            .confirmSetup(user.id, code(setup))
            .shouldBeInstanceOf<TwoStepResult.Done<TwoStepRecoveryCodes>>()
            .value.codes

    fun code(
        setup: TwoStepSetup,
        steps: Int = 0,
    ): String = oneTimeCode(decodeBase32(setup.secret), timeStep(now) + steps)

    fun refusal(result: TwoStepResult<*>): TwoStepError.Reason = result.shouldBeInstanceOf<TwoStepResult.Refused>().error.reason
}
