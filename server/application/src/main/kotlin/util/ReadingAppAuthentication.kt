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

import anystream.db.UserDao
import anystream.service.user.ApiKeys
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.basic

/** For `authenticate`, apps that only know a user name and a password. Only for routes that change nothing. */
const val READING_APPS = "reading-apps"

/** The password is an API key, so an app never gets the real one. Profiles are called like in the apps. */
fun AuthenticationConfig.readingApps(
    apiKeys: ApiKeys,
    userDao: UserDao,
) {
    basic(READING_APPS) {
        realm = "AnyStream"
        validate { (name, password) ->
            val session = apiKeys.authenticate(password.trim())?.session ?: return@validate null
            val user = userDao.fetchUser(session.userId) ?: return@validate null
            session.takeIf { listOf(user.username, user.displayName).any { it.equals(name.trim(), ignoreCase = true) } }
        }
    }
}
