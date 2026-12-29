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
package anystream.service.requests

import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.findCurrentAccess
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** What users can see now, which can be less than when they asked for something. */
@SingleIn(ServerScope::class)
@Inject
class RequestAccess(
    private val userAccessDao: UserAccessDao,
    private val userDao: UserDao,
) {
    /** Null when the user can't log in and watch anymore. */
    suspend fun find(userId: UserId): ContentAccess? = userAccessDao.findCurrentAccess(userId, userDao)

    /** With [NOTHING] for users who can't watch anymore. */
    suspend fun findAll(userIds: Collection<UserId>): Map<UserId, ContentAccess> = userIds.distinct().associateWith { find(it) ?: NOTHING }

    companion object {
        val NOTHING = ContentAccess(libraryIds = emptySet(), maxAge = 0)
    }
}
