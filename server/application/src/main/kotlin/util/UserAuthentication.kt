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
package anystream.util

import anystream.data.UserSession
import anystream.models.SessionId
import anystream.models.api.API_KEY_HEADER
import anystream.service.user.API_KEY_PREFIX
import anystream.service.user.ApiKeys
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.AuthenticationContext
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.AuthenticationProvider
import io.ktor.server.auth.AuthenticationStrategy
import io.ktor.server.auth.authenticate
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessionId
import io.ktor.server.sessions.sessions

/** For `authenticate`, only signed in devices. API keys must not get more access or change who has it. */
const val DEVICE_ONLY = "device-only"

/** See [authenticateChange]. */
internal const val CHANGES = "changes"

private const val BEARER = "Bearer "
private val READING_METHODS = setOf(HttpMethod.Get, HttpMethod.Head)

private enum class KeyUse { READ_ONLY_BY_METHOD, NEVER_READ_ONLY, NONE }

/** Without a name for routes that signed in devices and API keys can use, see also [DEVICE_ONLY] and [authenticateChange]. */
fun AuthenticationConfig.users(
    apiKeys: ApiKeys,
    sessionStorage: SqlSessionStorage,
) {
    register(UserAuthentication(null, KeyUse.READ_ONLY_BY_METHOD, apiKeys, sessionStorage))
    register(UserAuthentication(CHANGES, KeyUse.NEVER_READ_ONLY, apiKeys, sessionStorage))
    register(UserAuthentication(DEVICE_ONLY, KeyUse.NONE, apiKeys, sessionStorage))
}

/**
 * For a `GET` that changes something, which is refused for read only keys like all other methods. It is required, as one
 * of several nested logins would be enough otherwise.
 */
fun Route.authenticateChange(build: Route.() -> Unit): Route =
    authenticate(CHANGES, strategy = AuthenticationStrategy.Required, build = build)

/** The key is never read from the address, which ends up in logs and histories. */
fun ApplicationCall.apiKey(): String? =
    request.header(API_KEY_HEADER)
        // Proxies have bearer tokens of their own.
        ?: request
            .header(HttpHeaders.Authorization)
            ?.takeIf { it.startsWith(BEARER + API_KEY_PREFIX, ignoreCase = true) }
            ?.drop(BEARER.length)

private class UserAuthentication(
    name: String?,
    private val keyUse: KeyUse,
    private val apiKeys: ApiKeys,
    private val sessionStorage: SqlSessionStorage,
) : AuthenticationProvider(object : AuthenticationProvider.Config(name) {}) {
    override suspend fun onAuthenticate(context: AuthenticationContext) {
        val call = context.call
        val key = call.apiKey()
        if (key == null) {
            val session = call.sessions.get<UserSession>() ?: return context.refuse(HttpStatusCode.Unauthorized)
            call.sessionId<UserSession>()?.let { sessionStorage.markSeen(SessionId(it), call.clientDevice()) }
            context.principal(name, session)
            return
        }
        val login = apiKeys.authenticate(key) ?: return context.refuse(HttpStatusCode.Unauthorized, "The API key isn't valid")
        val isChange = keyUse == KeyUse.NEVER_READ_ONLY || call.request.httpMethod !in READING_METHODS
        when {
            keyUse == KeyUse.NONE -> context.refuse(HttpStatusCode.Forbidden, "API keys can't be used for this")
            login.isReadOnly && isChange -> context.refuse(HttpStatusCode.Forbidden, "This API key is read-only")
            else -> context.principal(name, login.session)
        }
    }

    private fun AuthenticationContext.refuse(
        status: HttpStatusCode,
        message: String = "",
    ) {
        val cause = if (status == HttpStatusCode.Unauthorized && message.isEmpty()) {
            AuthenticationFailedCause.NoCredentials
        } else {
            AuthenticationFailedCause.InvalidCredentials
        }
        challenge(this@UserAuthentication, cause) { challenge, call ->
            call.respond(status, message)
            challenge.complete()
        }
    }
}
