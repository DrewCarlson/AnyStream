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
const val USERNAME_LENGTH_MAX = 12
const val PASSWORD_LENGTH_MIN = 6
const val PASSWORD_LENGTH_MAX = 64

@Poko
@Serializable
class UserPublic(
    val id: UserId,
    val username: String,
    val displayName: String,
)

enum class AuthSource {
    INTERNAL,
    OIDC,
    BOTH,
}

fun User.toPublic(): UserPublic {
    return UserPublic(
        id = id,
        username = username,
        displayName = displayName,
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
        /** The current password is wrong. */
        INCORRECT,
        TOO_SHORT,
        TOO_LONG,

        /** The user has no password, they log in with OIDC. */
        NO_PASSWORD,
    }
}
