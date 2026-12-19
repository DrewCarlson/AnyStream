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
package anystream.service.subsonic

import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.service.user.ApiKeys
import anystream.util.findAccess
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.Parameters

private const val ENCODED = "enc:"

/** What changes something, and is refused for keys that can only read. */
private val CHANGES = setOf("scrobble", "createPlaylist", "updatePlaylist", "deletePlaylist")

/** Apps sign in with an API key, either on its own or in the place of the password. */
@SingleIn(ServerScope::class)
@Inject
class SubsonicLogin(
    private val apiKeys: ApiKeys,
    private val userDao: UserDao,
    private val userAccessDao: UserAccessDao,
) {
    /** @throws SubsonicException when the user can't do that. */
    internal suspend fun authenticate(
        method: String,
        parameters: Parameters,
    ): SubsonicRequest {
        val password = parameters["p"]
        val apiKey = parameters["apiKey"]
        if (apiKey != null && listOf("u", "p", "t", "s").any { it in parameters }) {
            throw SubsonicException(SubsonicError.CONFLICTING_LOGIN, "An API key needs no user name, password or token")
        }
        if (password == null && "t" in parameters) {
            throw SubsonicException(
                SubsonicError.UNSUPPORTED_LOGIN,
                "AnyStream only stores a hash of your API key and can't check tokens. Turn on the login with a plain password " +
                    "in the app, often called legacy login, and enter your API key as the password.",
            )
        }
        val username = parameters["u"]
        if (apiKey == null && (username == null || password == null)) {
            throw SubsonicException(SubsonicError.MISSING_PARAMETER, "The user name or the password is missing")
        }
        val login = (apiKey ?: password?.let(::decodePassword))?.let { apiKeys.authenticate(it) }
        val user = login?.let { userDao.fetchUser(it.session.userId) }
        if (login == null || user == null || (username != null && !username.equals(user.username, ignoreCase = true))) {
            throw if (apiKey == null) {
                SubsonicException(SubsonicError.WRONG_LOGIN, "Wrong user name or password. Use an API key of AnyStream as the password.")
            } else {
                SubsonicException(SubsonicError.INVALID_KEY, "The API key is not valid")
            }
        }
        if (!Permission.check(Permission.ViewCollection, login.session.permissions)) {
            throw SubsonicException(SubsonicError.NOT_ALLOWED, "Your account can't play music")
        }
        if (login.isReadOnly && method in CHANGES) throw SubsonicException(SubsonicError.NOT_ALLOWED, "The API key is read only")
        return SubsonicRequest(
            parameters = parameters,
            userId = login.session.userId,
            username = user.username,
            permissions = login.session.permissions,
            access = userAccessDao.findAccess(login.session),
        )
    }
}

/** Null when it can't be read. */
internal fun decodePassword(password: String): String? =
    if (password.startsWith(ENCODED)) {
        runCatching { password.removePrefix(ENCODED).hexToByteArray().decodeToString() }.getOrNull()
    } else {
        password
    }
