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
package anystream.presentation.auth.signup

import anystream.models.PASSWORD_LENGTH_MAX
import anystream.models.PASSWORD_LENGTH_MIN
import anystream.models.USERNAME_LENGTH_MAX
import anystream.models.USERNAME_LENGTH_MIN
import anystream.models.api.CreateUserResponse

val CreateUserResponse.UsernameError.message: String
    get() = when (this) {
        CreateUserResponse.UsernameError.BLANK -> "Username cannot be blank."
        CreateUserResponse.UsernameError.TOO_SHORT -> "Username must be at least $USERNAME_LENGTH_MIN characters."
        CreateUserResponse.UsernameError.TOO_LONG -> "Username must be $USERNAME_LENGTH_MAX or fewer characters."
        CreateUserResponse.UsernameError.ALREADY_EXISTS -> "Username already exists."
    }

val CreateUserResponse.PasswordError.message: String
    get() = when (this) {
        CreateUserResponse.PasswordError.BLANK -> "Password cannot be blank."
        CreateUserResponse.PasswordError.TOO_SHORT -> "Password must be at least $PASSWORD_LENGTH_MIN characters."
        CreateUserResponse.PasswordError.TOO_LONG -> "Password must be $PASSWORD_LENGTH_MAX or fewer characters."
    }

/** The message for a failure that is not caused by the username or password, or null when one of them is. */
val CreateUserResponse.Error.generalMessage: String?
    get() = when (val reason = reason) {
        is CreateUserResponse.ErrorReason.MissingOidcGroup -> "Missing groups: ${reason.groups}"

        // The server also answers with this when the invite code is missing, used or wrong.
        CreateUserResponse.ErrorReason.SignupDisabled -> "A valid invite code is required to join this server."

        null -> "Something went wrong creating your account.".takeIf { usernameError == null && passwordError == null }
    }
