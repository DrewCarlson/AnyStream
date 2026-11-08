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

import anystream.data.UserSession
import anystream.util.secureRandom
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val MOBILE_CALLBACK_URI = "anystream://auth/callback"
private const val LOGIN_CODE_BYTES = 32
private val LOGIN_TIMEOUT = 10.minutes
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
        val session: UserSession,
        val isNewUser: Boolean,
    ) : OidcLoginResult()

    data class Denied(
        val message: String,
    ) : OidcLoginResult()
}

class PendingOidcLogin(
    val redirectUrl: String?,
)

/** Tracks pending logins, and single-use codes that clients exchange for a session. */
class OidcLoginStore(
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val pending = ExpiringMap<PendingOidcLogin>(LOGIN_TIMEOUT, timeSource)
    private val completed = ExpiringMap<UserSession>(LOGIN_CODE_TIMEOUT, timeSource)

    fun start(
        state: String,
        redirectUrl: String?,
    ) = pending.put(state, PendingOidcLogin(redirectUrl))

    fun finish(state: String): PendingOidcLogin? = pending.remove(state)

    fun createCode(session: UserSession): String {
        val code = secureRandom.nextBytes(LOGIN_CODE_BYTES).toHexString()
        completed.put(code, session)
        return code
    }

    fun redeemCode(code: String): UserSession? = completed.remove(code)
}

private class ExpiringMap<T : Any>(
    private val timeout: Duration,
    private val timeSource: TimeSource,
) {
    private class Entry<T>(
        val value: T,
        val expiresAt: TimeMark,
    )

    private val entries = ConcurrentHashMap<String, Entry<T>>()

    fun put(
        key: String,
        value: T,
    ) {
        entries.values.removeIf { it.expiresAt.hasPassedNow() }
        entries[key] = Entry(value, timeSource.markNow() + timeout)
    }

    fun remove(key: String): T? = entries.remove(key)?.takeUnless { it.expiresAt.hasPassedNow() }?.value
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
