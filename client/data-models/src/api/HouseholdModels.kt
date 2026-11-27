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

/** How many profiles one user can manage. */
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
)

@Poko
@Serializable
class ProfileBody(
    val name: String,
    @Serializable(AvatarColorSerializer::class)
    val avatarColor: AvatarColor? = null,
    /** The [Profile.limits], only for managed profiles. Null leaves them as they are. */
    val access: ContentAccess? = null,
)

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

/** The session before has ended. */
@Serializable
class SwitchProfileResponse(
    val token: String,
    val user: UserPublic,
    val permissions: Set<Permission>,
)
