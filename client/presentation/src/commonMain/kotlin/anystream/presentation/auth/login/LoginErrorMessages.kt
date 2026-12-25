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
package anystream.presentation.auth.login

import anystream.models.api.CreateSessionResponse
import anystream.presentation.account.tooManyAttemptsMessage
import kotlin.time.Duration.Companion.seconds

/** Doesn't tell whether the username or the password is wrong, like the server. */
val CreateSessionResponse.Error.message: String
    get() {
        val retryAfter = retryAfterSeconds
        return when {
            isDisabled -> "Your account is disabled. Contact your server administrator."
            codeError != null && retryAfter != null -> tooManyAttemptsMessage(retryAfter.seconds, "codes")
            codeError != null -> "Incorrect code. Each code only works once."
            retryAfter != null -> tooManyAttemptsMessage(retryAfter.seconds)
            usernameError != null || passwordError != null -> "Incorrect username or password."
            else -> "Couldn't sign you in. Try again."
        }
    }
