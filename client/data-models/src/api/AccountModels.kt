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
package anystream.models.api

import anystream.models.AuthSource
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.UserStreamLimits
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** Names the device of an app for its user, percent-encoded. */
const val DEVICE_HEADER = "as-device"

/** Names the app itself, such as "Android". */
const val CLIENT_HEADER = "as-client"

/** A device that is signed in. */
@Poko
@Serializable
class UserDevice(
    val id: String,
    /** Null for devices that didn't tell, like the [client]. */
    val name: String? = null,
    val client: String? = null,
    val signedInAt: Instant,
    /** Null when it wasn't used since the server remembers it. */
    val lastSeenAt: Instant? = null,
    /** Whether it is the one that asks. */
    val isCurrent: Boolean = false,
    /** The name of the managed profile that uses it, null for the user themself. */
    val profileName: String? = null,
)

/** What administrators see of a user. */
@Poko
@Serializable
class ManagedUser(
    val user: UserPublic,
    val permissions: Set<Permission>,
    val authSource: AuthSource,
    val isDisabled: Boolean,
    val createdAt: Instant,
    val lastLoginAt: Instant? = null,
    /** Whether an administrator chose the permissions. The groups of an identity provider no longer decide then. */
    val arePermissionsManaged: Boolean = false,
    /** Doesn't apply while the [permissions] let them see everything. */
    val access: ContentAccess = ContentAccess.All,
    /** Who manages this profile, null for users who sign in by themselves. */
    val managedBy: UserId? = null,
    /** Unlike [access], they apply to everyone. */
    val limits: UserStreamLimits = UserStreamLimits(),
    val hasTwoStepLogin: Boolean = false,
)

@Poko
@Serializable
class CreateInviteBody(
    val permissions: Set<Permission>,
    val access: ContentAccess = ContentAccess.All,
)

@Poko
@Serializable
class ResetPasswordBody(
    val password: String,
)

/** Why the server refused to change a user. */
@Poko
@Serializable
class ChangeUserError(
    val reason: Reason,
) {
    enum class Reason {
        /** Nobody else could manage the server. */
        LAST_ADMIN,

        /** Administrators can't change these things for themselves. */
        OWN_ACCOUNT,

        /** The user logs in with OIDC, whose provider decides about it. */
        MANAGED_BY_PROVIDER,

        /** Profiles that another user manages can only watch, and don't sign in. */
        MANAGED_PROFILE,
    }
}
