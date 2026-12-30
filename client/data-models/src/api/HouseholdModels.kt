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
package anystream.models.api

import anystream.models.AvatarColor
import anystream.models.AvatarColorSerializer
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

const val PROFILE_NAME_LENGTH_MAX = 24

/** How many others can be in the household of a user. */
const val MANAGED_PROFILES_MAX = 10

const val PIN_LENGTH_MIN = 4
const val PIN_LENGTH_MAX = 8

fun isValidPin(pin: String): Boolean = pin.length in PIN_LENGTH_MIN..PIN_LENGTH_MAX && pin.all { it in '0'..'9' }

/** Someone who a device can switch to without signing out. */
@Poko
@Serializable
class Profile(
    val user: UserPublic,
    val hasPin: Boolean,
    /** What the profile can see, only for the user who manages it. */
    val access: ContentAccess? = null,
    /** What that user chose for the profile. Their own limits also apply to [access]. */
    val limits: ContentAccess? = null,
    /** The name of the user whose household this account was added to. Null for that user and the profiles they manage. */
    val addedTo: String? = null,
    /** Another one after each change of the PIN, so that devices forget the one before. Null without one and for older servers. */
    val pinVersion: String? = null,
    /** Whether the user can't share their device without a PIN. Only for the user who asks, and null for older servers. */
    val needsPin: Boolean? = null,
)

@Poko
@Serializable
class ProfileBody(
    val name: String,
    @Serializable(AvatarColorSerializer::class)
    val avatarColor: AvatarColor? = null,
    /** The [Profile.limits], only for managed profiles. Null leaves them as they are. */
    val access: ContentAccess? = null,
    /** For a new profile, when the user who creates it has no PIN. */
    val ownerPin: String? = null,
)

/** Adds the account of somebody else to the household, who agrees by signing in. */
@Serializable
class AddAccountBody(
    val username: String,
    val password: String,
    /** Like [CreateSessionBody.code]. */
    val code: String? = null,
    /** For the account, when it has none. */
    val pin: String? = null,
    /** Like [ProfileBody.ownerPin]. */
    val ownerPin: String? = null,
)

/** Why a household wasn't changed. */
@Poko
@Serializable
class HouseholdError(
    val reason: Reason,
    /** With [Reason.LOGIN_REFUSED]. */
    val login: CreateSessionResponse.Error? = null,
) {
    enum class Reason {
        /** The user can manage the server and needs a PIN before others use the device. */
        OWNER_PIN_REQUIRED,

        /** The account has none and can manage the server, so others in the household need one to switch to it. */
        PIN_REQUIRED,
        LOGIN_REFUSED,
        TOO_MANY_PROFILES,

        /** The account can only be in one. */
        IN_HOUSEHOLD,

        /** The account has a household of its own. */
        HAS_PROFILES,

        /** Managed profiles and added accounts can't add others. */
        NOT_ALLOWED,
    }
}

@Serializable
class PinBody(
    /** Null removes it. */
    val pin: String?,
)

@Serializable
class SwitchProfileBody(
    val userId: UserId,
    val pin: String? = null,
)

/** The session before has ended, unless it is of the same user. */
@Serializable
class SwitchProfileResponse(
    val token: String,
    val user: UserPublic,
    val permissions: Set<Permission>,
)
