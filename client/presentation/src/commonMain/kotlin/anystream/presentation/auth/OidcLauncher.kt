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
package anystream.presentation.auth

import anystream.client.SessionDataStore
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onEach
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

interface OidcLauncher {
    fun observeOidcResult(): Flow<OidcLaunchResult>

    fun launchOidcLogin()

    fun onAuthResult(urlString: String): Boolean

    fun clearAuthResult(urlString: String): String

    companion object {
        const val MOBILE_CALLBACK_URI = "anystream://auth/callback"
    }
}

private const val STARTED_KEY = "OIDC_LOGIN_STARTED"

/** As long as the server waits. */
private val LOGIN_TIMEOUT = 10.minutes

abstract class BaseOidcLauncher(
    // The app can be ended while the browser is open.
    private val dataStore: SessionDataStore,
) : OidcLauncher {
    private val oidcResult = MutableSharedFlow<OidcLaunchResult>(replay = 1)

    protected abstract fun openLogin()

    final override fun launchOidcLogin() {
        dataStore.write(STARTED_KEY, "${Clock.System.now().epochSeconds}")
        openLogin()
    }

    /** Any page can open the address with a code, which would sign the user in as somebody else. */
    private fun isExpectingResult(): Boolean {
        val startedAt = dataStore.read(STARTED_KEY)?.toLongOrNull() ?: return false
        return Clock.System.now() - Instant.fromEpochSeconds(startedAt) in Duration.ZERO..LOGIN_TIMEOUT
    }

    internal fun extractAuthResult(urlString: String): OidcLaunchResult? {
        val parameters = try {
            Url(urlString).parameters
        } catch (_: Exception) {
            return null
        }
        val code = parameters["code"]
        val isNewUser = parameters["isNewUser"]?.toBoolean()
        return when {
            code != null && isNewUser != null -> {
                OidcLaunchResult.LoginComplete(code, isNewUser)
            }

            else -> {
                null // no auth result details available, not an auth result
            }
        }
    }

    override fun clearAuthResult(urlString: String): String {
        return URLBuilder(urlString)
            .apply {
                parameters.remove("code")
                parameters.remove("isNewUser")
            }.buildString()
    }

    override fun onAuthResult(urlString: String): Boolean {
        val result = extractAuthResult(urlString)?.takeIf { isExpectingResult() } ?: return false
        dataStore.remove(STARTED_KEY)
        oidcResult.tryEmit(result)
        return true
    }

    override fun observeOidcResult(): Flow<OidcLaunchResult> {
        return oidcResult.onEach { oidcResult.resetReplayCache() }
    }
}

sealed class OidcLaunchResult {
    data class LoginComplete(
        val code: String,
        val isNewUser: Boolean,
    ) : OidcLaunchResult()

    data class LoginFailed(
        val error: String,
    ) : OidcLaunchResult()
}
