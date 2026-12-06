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

import anystream.db.TwoStepDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.AuthSource
import anystream.models.User
import anystream.models.UserId
import anystream.models.api.CreateSessionResponse
import anystream.models.api.CreateSessionResponse.CodeError
import anystream.models.api.TwoStepError
import anystream.models.api.TwoStepRecoveryCodes
import anystream.models.api.TwoStepResult
import anystream.models.api.TwoStepSetup
import anystream.models.api.TwoStepStatus
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

private const val ISSUER = "AnyStream"

/** 160 bits like RFC 4226 recommends. */
private const val SECRET_LENGTH = 32

/** 80 bits, which are too many to find a code from its hash. */
private const val RECOVERY_CODE_LENGTH = 16
private const val RECOVERY_CODE_GROUP = 4
private const val RECOVERY_CODE_COUNT = 10
private val SETUP_TIMEOUT = 15.minutes

/** Codes that users enter after their password, from an authenticator app or from their list of recovery codes. */
@SingleIn(ServerScope::class)
class TwoStepLogin(
    private val twoStepDao: TwoStepDao,
    private val userDao: UserDao,
    private val loginThrottle: LoginThrottle,
    private val clock: Clock,
) {
    @Inject
    constructor(
        twoStepDao: TwoStepDao,
        userDao: UserDao,
        loginThrottle: LoginThrottle,
    ) : this(twoStepDao, userDao, loginThrottle, Clock.System)

    /** Secrets that no code has confirmed yet, by user. */
    private val setups = ExpiringMap<String>(SETUP_TIMEOUT, TimeSource.Monotonic)

    suspend fun fetchStatus(userId: UserId): TwoStepStatus {
        val isEnabled = twoStepDao.fetchSecret(userId) != null
        return TwoStepStatus(
            isAvailable = userDao.fetchUser(userId)?.usablePasswordHash != null,
            isEnabled = isEnabled,
            recoveryCodesLeft = if (isEnabled) twoStepDao.countRecoveryCodes(userId) else 0,
        )
    }

    suspend fun fetchUserIds(): Set<UserId> = twoStepDao.fetchUserIds()

    /** Needs the password, as someone who found an open session could lock the user out. */
    suspend fun startSetup(
        userId: UserId,
        password: String,
    ): TwoStepResult<TwoStepSetup> =
        withPassword(userId, password) { user ->
            if (twoStepDao.fetchSecret(userId) != null) return@withPassword refuse(TwoStepError.Reason.ALREADY_ENABLED)
            val secret = randomBase32(SECRET_LENGTH)
            setups.put(userId.value, secret)
            val account = user.username.encodeURLParameter()
            TwoStepResult.Done(TwoStepSetup(secret, "otpauth://totp/$ISSUER:$account?secret=$secret&issuer=$ISSUER"))
        }

    /** Codes are needed from now on, when [code] shows that the user can create them. */
    suspend fun confirmSetup(
        userId: UserId,
        code: String,
    ): TwoStepResult<TwoStepRecoveryCodes> {
        val secret = setups[userId.value]
        if (secret == null) {
            // The answer to the code that confirmed it can have been lost.
            val isEnabled = twoStepDao.fetchSecret(userId) != null
            return refuse(if (isEnabled) TwoStepError.Reason.ALREADY_ENABLED else TwoStepError.Reason.SETUP_EXPIRED)
        }
        val step = findTimeStep(secret, normalize(code), clock.now()) ?: return refuse(TwoStepError.Reason.WRONG_CODE)
        val recoveryCodes = createRecoveryCodes()
        if (!twoStepDao.enable(userId, secret, step, recoveryCodes.map(::hash))) return refuse(TwoStepError.Reason.ALREADY_ENABLED)
        setups.remove(userId.value)
        return TwoStepResult.Done(recoveryCodes.format())
    }

    /** The ones from before no longer work. */
    suspend fun replaceRecoveryCodes(
        userId: UserId,
        password: String,
    ): TwoStepResult<TwoStepRecoveryCodes> =
        withPassword(userId, password) {
            val recoveryCodes = createRecoveryCodes()
            if (twoStepDao.replaceRecoveryCodes(userId, recoveryCodes.map(::hash))) {
                TwoStepResult.Done(recoveryCodes.format())
            } else {
                refuse(TwoStepError.Reason.NOT_ENABLED)
            }
        }

    suspend fun disable(
        userId: UserId,
        password: String,
    ): TwoStepResult<Unit> = withPassword(userId, password) { TwoStepResult.Done(twoStepDao.remove(userId)) }

    /** For someone who lost their device and the recovery codes, by an administrator. Signs the user out everywhere. */
    suspend fun reset(userId: UserId) = twoStepDao.removeAndEndLogins(userId)

    /**
     * For a login whose password was right. A correct [code] is used up by this.
     *
     * @return why the login is refused, null when it isn't.
     */
    suspend fun checkLogin(
        userId: UserId,
        code: String?,
    ): CreateSessionResponse.Error? {
        val secret = twoStepDao.fetchSecret(userId) ?: return null
        val entered = normalize(code.orEmpty())
        if (entered.isEmpty()) return loginError(CodeError.REQUIRED)
        loginThrottle.startCode(userId)?.let { return loginError(CodeError.INCORRECT, it) }
        val isCorrect = if (isOneTimeCode(entered)) {
            findTimeStep(secret, entered, clock.now())?.let { twoStepDao.useStep(userId, secret, it) } == true
        } else {
            twoStepDao.useRecoveryCode(userId, hash(entered))
        }
        if (!isCorrect) return loginError(CodeError.INCORRECT)
        loginThrottle.succeedCode(userId)
        return null
    }

    private fun loginError(
        error: CodeError,
        wait: Duration? = null,
    ) = CreateSessionResponse.Error(
        // Older apps only show this one.
        passwordError = CreateSessionResponse.PasswordError.INCORRECT,
        retryAfterSeconds = wait?.toRetrySeconds(),
        codeError = error,
    )

    /** Someone who found an open session must not be able to guess the password, see [LoginThrottle.startPasswordChange]. */
    private suspend fun <T> withPassword(
        userId: UserId,
        password: String,
        change: suspend (User) -> TwoStepResult<T>,
    ): TwoStepResult<T> {
        val user = userDao.fetchUser(userId) ?: return refuse(TwoStepError.Reason.NO_PASSWORD)
        val passwordHash = user.usablePasswordHash ?: return refuse(TwoStepError.Reason.NO_PASSWORD)
        loginThrottle.startPasswordChange(userId)?.let { wait ->
            return TwoStepResult.Refused(TwoStepError(TwoStepError.Reason.TOO_MANY_ATTEMPTS, wait.toRetrySeconds()))
        }
        if (!withContext(Dispatchers.Default) { isSecretOf(password, passwordHash) }) return refuse(TwoStepError.Reason.WRONG_PASSWORD)
        loginThrottle.succeedPasswordChange(userId)
        return change(user)
    }

    private fun refuse(reason: TwoStepError.Reason) = TwoStepResult.Refused(TwoStepError(reason))

    private fun createRecoveryCodes(): List<String> = List(RECOVERY_CODE_COUNT) { randomBase32(RECOVERY_CODE_LENGTH) }

    /** In groups that are easier to read. */
    private fun List<String>.format() = TwoStepRecoveryCodes(map { it.chunked(RECOVERY_CODE_GROUP).joinToString("-") })

    /** Users type codes with the spaces and dashes that they see, or in lowercase. */
    private fun normalize(code: String): String = code.filter(Char::isLetterOrDigit).uppercase()

    private fun hash(code: String): String = MessageDigest.getInstance("SHA-256").digest(code.encodeToByteArray()).toHexString()

    /** Users who only sign in with OIDC can have one from before. */
    private val User.usablePasswordHash: String?
        get() = passwordHash?.takeIf { authSource != AuthSource.OIDC }

    private fun Duration.toRetrySeconds(): Int = inWholeSeconds.toInt() + 1
}
