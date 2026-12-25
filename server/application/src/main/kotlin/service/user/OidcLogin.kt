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

import anystream.data.UserLogin
import anystream.models.api.OidcLoginError
import anystream.util.secureRandom
import java.net.URI
import java.security.MessageDigest
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

private const val MOBILE_CALLBACK_URI = "anystream://auth/callback"
private const val LOGIN_CODE_BYTES = 32
private const val CODE_VERIFIER_BYTES = 32
internal val LOGIN_TIMEOUT = 10.minutes
private val LOGIN_CODE_TIMEOUT = 1.minutes
private val LOOPBACK_HOSTS = setOf("127.0.0.1", "[::1]", "localhost")

data class OidcIdentity(
    val issuer: String,
    val subject: String,
    val username: String?,
    val groups: List<String>,
)

sealed class OidcLoginResult {
    data class Success(
        val login: UserLogin,
        val isNewUser: Boolean,
    ) : OidcLoginResult()

    data class Denied(
        val error: OidcLoginError,
    ) : OidcLoginResult()
}

class PendingOidcLogin(
    val redirectUrl: String?,
    /** Of the client, null for apps from before it was sent. */
    val codeChallenge: String?,
    /** What this server proves to the provider. */
    val codeVerifier: String,
    /** Apps from before errors were sent to [redirectUrl] would ignore them there. */
    val redirectsErrors: Boolean = false,
)

private class CompletedOidcLogin(
    val login: UserLogin,
    val codeChallenge: String?,
)

/** A secret as in RFC 7636, whoever starts a login keeps it until the code is exchanged. */
fun createCodeVerifier(): String = secureRandom.nextBytes(CODE_VERIFIER_BYTES).toHexString()

fun codeChallengeOf(codeVerifier: String): String =
    Base64.UrlSafe
        .withPadding(Base64.PaddingOption.ABSENT)
        .encode(MessageDigest.getInstance("SHA-256").digest(codeVerifier.encodeToByteArray()))

/** Tracks pending logins, and single-use codes that clients exchange for a session. */
class OidcLoginStore(
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val pending = ExpiringMap<PendingOidcLogin>(LOGIN_TIMEOUT, timeSource)
    private val completed = ExpiringMap<CompletedOidcLogin>(LOGIN_CODE_TIMEOUT, timeSource)

    fun start(
        state: String,
        login: PendingOidcLogin,
    ) = pending.put(state, login)

    fun find(state: String): PendingOidcLogin? = pending[state]

    fun finish(state: String): PendingOidcLogin? = pending.remove(state)

    fun createCode(
        login: UserLogin,
        codeChallenge: String?,
    ): String {
        val code = secureRandom.nextBytes(LOGIN_CODE_BYTES).toHexString()
        completed.put(code, CompletedOidcLogin(login, codeChallenge))
        return code
    }

    /** A verifier without a challenge is refused too, as the code then isn't from the login that the client started. */
    fun redeemCode(
        code: String,
        codeVerifier: String?,
    ): UserLogin? = completed.remove(code)?.takeIf { it.codeChallenge == codeVerifier?.let(::codeChallengeOf) }?.login
}

/** Allows pages of this server, the mobile app callback and loopback addresses. */
fun isTrustedRedirect(
    redirectUrl: String,
    serverUrl: String,
): Boolean {
    if (redirectUrl == MOBILE_CALLBACK_URI) return true
    val redirect = runCatching { URI(redirectUrl) }.getOrNull() ?: return false
    val scheme = redirect.scheme?.lowercase()
    if (redirect.host == null || redirect.rawUserInfo != null || (scheme != "http" && scheme != "https")) return false
    if (scheme == "http" && redirect.host.lowercase() in LOOPBACK_HOSTS) return true
    val server = runCatching { URI(serverUrl) }.getOrNull() ?: return false
    return scheme == server.scheme?.lowercase() &&
        redirect.host.equals(server.host, ignoreCase = true) &&
        redirect.effectivePort() == server.effectivePort()
}

private fun URI.effectivePort(): Int =
    when {
        port != -1 -> port
        scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }
