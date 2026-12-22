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

import anystream.models.Permission
import anystream.models.UserPublic
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

@Poko
@Serializable
class CreateSessionBody(
    val username: String,
    val password: String,
    /** Of the authenticator app or a recovery code, for users with two-step login. */
    val code: String? = null,
)

/** Exchanges the single-use [code] from an OIDC login redirect for a session. */
@Poko
@Serializable
class CreateOidcSessionBody(
    val code: String,
    /** The secret whose SHA-256 the login was started with, null for apps from before it was sent. */
    val codeVerifier: String? = null,
)

@Serializable
sealed class CreateSessionResponse {
    @Poko
    @Serializable
    class Success(
        val user: UserPublic,
        val permissions: Set<Permission>,
    ) : CreateSessionResponse()

    @Poko
    @Serializable
    class Error(
        val usernameError: UsernameError? = null,
        val passwordError: PasswordError? = null,
        val reason: ErrorReason? = null,
        /** Set after too many failed logins, the password wasn't checked. */
        val retryAfterSeconds: Int? = null,
        /** The password was right, but an administrator disabled the account. */
        val isDisabled: Boolean = false,
        /** The password was right. Older apps don't know this, so there is also a [passwordError]. */
        val codeError: CodeError? = null,
    ) : CreateSessionResponse()

    @Serializable
    sealed class ErrorReason {
        @Serializable
        data object OidcRequired : ErrorReason()
    }

    enum class UsernameError {
        INVALID,
        NOT_FOUND,
    }

    enum class PasswordError {
        INVALID,
        INCORRECT,
    }

    enum class CodeError {
        /** The user has two-step login, and no code was sent. */
        REQUIRED,

        /** Also when it was used before. */
        INCORRECT,
    }
}
