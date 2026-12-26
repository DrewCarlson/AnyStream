/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.data

import anystream.models.Permission
import anystream.models.User
import anystream.models.UserId
import kotlinx.serialization.Serializable
import kotlin.time.Clock

@Serializable
data class UserSession(
    val userId: UserId,
    val permissions: Set<Permission>,
    val sessionStarted: Long = Clock.System.now().epochSeconds,
    /** After switching to somebody else, what the user who signed in can do in this session after switching back. */
    val ownerPermissions: Set<Permission>? = null,
    /** The user who signed in then. Null in older sessions, which are only of the profiles they manage. */
    val ownerId: UserId? = null,
) {
    companion object {
        const val KEY = "as-user-session"
    }
}

/**
 * A [user] who proved who they are, but has no session yet.
 *
 * @param user read before the proof was checked, so a change of their account since then refuses the session.
 */
class UserLogin(
    val user: User,
    val permissions: Set<Permission>,
    val ownerPermissions: Set<Permission>? = null,
    val ownerId: UserId? = null,
)
