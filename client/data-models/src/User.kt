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
package anystream.models

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

const val USERNAME_LENGTH_MIN = 4
const val USERNAME_LENGTH_MAX = 64
const val PASSWORD_LENGTH_MIN = 6
const val PASSWORD_LENGTH_MAX = 64

@Poko
@Serializable
class UserPublic(
    val id: UserId,
    val username: String,
    val displayName: String,
    /** Null when the user didn't choose one. */
    @Serializable(AvatarColorSerializer::class)
    val avatarColor: AvatarColor? = null,
    /** Another user manages this profile, which can't sign in. Its [username] is only its id. */
    val isManaged: Boolean = false,
)

enum class AuthSource {
    INTERNAL,
    OIDC,
    BOTH,

    /** A profile without a login of its own. Never sent, because older apps can't read it. */
    MANAGED,
}

/** Behind the first letter of a name, which is white. */
enum class AvatarColor(
    val label: String,
    val rgb: Int,
) {
    BLUE("Blue", 0x1D64C8),
    TEAL("Teal", 0x0B7285),
    GREEN("Green", 0x2B7A35),
    ORANGE("Orange", 0xB3500B),
    RED("Red", 0xC22F2F),
    PINK("Pink", 0xB8327A),
    PURPLE("Purple", 0x7A43C0),
    GRAY("Gray", 0x5C6670),
}

internal object AvatarColorSerializer : TolerantEnumSerializer<AvatarColor>(AvatarColor.entries)

fun User.toPublic(): UserPublic {
    return UserPublic(
        id = id,
        username = username,
        displayName = displayName,
        avatarColor = avatarColor,
        isManaged = householdId != null,
    )
}

@Poko
@Serializable
class UpdateUserBody(
    val displayName: String,
    val password: String?,
    val currentPassword: String?,
)

/** Why the server refused an [UpdateUserBody], nothing was changed. */
@Poko
@Serializable
class UpdateUserError(
    val passwordError: PasswordError,
) {
    enum class PasswordError {
        /** Your current password is incorrect. */
        INCORRECT,
        TOO_SHORT,
        TOO_LONG,

        /** The user has no password, they log in with OIDC. */
        NO_PASSWORD,
    }
}
