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
import kotlinx.serialization.SerialName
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

const val INVITE_NAME_LENGTH_MAX = 64

/** Lets others create an account with the [secret]. */
@Poko
@Serializable
class Invite(
    val secret: String,
    val permissions: Set<Permission>,
    val createdByUserId: UserId,
    /** Null when it doesn't expire. */
    val expiresAt: Instant? = null,
    val access: ContentAccess? = null,
    val name: String? = null,
    /** How many accounts can be created with it, null for any number. */
    val maxUses: Int? = 1,
    /** How many were, also those that were deleted since then. */
    val useCount: Int = 0,
    /** Null for invites from older versions. */
    val createdAt: Instant? = null,
    /** When somebody ended it. */
    val endedAt: Instant? = null,
    /** The accounts that are still there, the first one first. */
    val users: List<InvitedUser> = emptyList(),
) {
    val isUsedUp: Boolean get() = maxUses?.let { useCount >= it } == true

    /** Whether nobody can use it any more. */
    fun isPast(now: Instant): Boolean = endedAt != null || isUsedUp || expiresAt?.let { it <= now } == true
}

@Poko
@Serializable
class InvitedUser(
    val user: UserPublic,
    val joinedAt: Instant,
)

/** Older clients only send the first two. */
@Poko
@Serializable
class CreateInviteBody(
    val permissions: Set<Permission>,
    val access: ContentAccess = ContentAccess.All,
    val name: String? = null,
    /** Like [Invite.maxUses]. */
    val maxUses: Int? = 1,
    /** Null for the usual time. */
    val expiry: InviteExpiry? = null,
)

@Serializable
sealed class InviteExpiry {
    @Serializable
    @SerialName("never")
    data object Never : InviteExpiry()

    @Poko
    @Serializable
    @SerialName("after")
    class After(
        val seconds: Long,
    ) : InviteExpiry()
}

/** What can be chosen for an invite. */
@Poko
@Serializable
class InviteOptions(
    /** For those who can only watch. */
    val viewers: InviteLimits,
    /** For those who can do more, as a stranger who finds the link could then change the server or its files. */
    val others: InviteLimits,
    val defaultSeconds: Long,
) {
    fun limitsFor(permissions: Set<Permission>): InviteLimits = if ((permissions - Permission.ViewCollection).isEmpty()) viewers else others
}

@Poko
@Serializable
class InviteLimits(
    /** The largest number of accounts, apart from [allowsAnyUses]. */
    val maxUses: Int,
    val allowsAnyUses: Boolean,
    val minSeconds: Long,
    val maxSeconds: Long,
    val allowsNever: Boolean,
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
