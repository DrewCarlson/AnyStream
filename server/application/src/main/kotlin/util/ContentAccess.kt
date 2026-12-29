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
import anystream.db.UserAccessDao
import anystream.models.ContentAccess
import anystream.models.MAX_CONTENT_AGE
import io.ktor.server.auth.principal
import io.ktor.server.routing.RoutingContext

val ContentAccess.isValid: Boolean get() = maxAge.let { it == null || it in 0..MAX_CONTENT_AGE }

suspend fun UserAccessDao.findAccess(session: UserSession): ContentAccess = findAccess(session.userId, session.permissions)

/** What the user of an authenticated route can see, read for each request so that a change applies at once. */
suspend fun RoutingContext.contentAccess(userAccessDao: UserAccessDao): ContentAccess =
    userAccessDao.findAccess(checkNotNull(call.principal<UserSession>()))
