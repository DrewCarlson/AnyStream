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

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

/** Whether a user enters a code after their password. */
@Poko
@Serializable
class TwoStepStatus(
    /** Only users with a password can, the others never enter one. */
    val isAvailable: Boolean,
    val isEnabled: Boolean,
    val recoveryCodesLeft: Int = 0,
)

/** What an authenticator app needs to create the codes. Nothing changes until one of them confirms it. */
@Poko
@Serializable
class TwoStepSetup(
    /** In base32, for those who type it. */
    val secret: String,
    /** The content of the QR code. */
    val uri: String,
)

/** Each signs in once without the device. The server only knows their hashes, so they are shown a single time. */
@Poko
@Serializable
class TwoStepRecoveryCodes(
    val codes: List<String>,
)

@Poko
@Serializable
class TwoStepPasswordBody(
    val password: String,
)

@Poko
@Serializable
class TwoStepCodeBody(
    val code: String,
)

/** Why the server refused to change it. */
@Poko
@Serializable
class TwoStepError(
    val reason: Reason,
    /** Set for [Reason.TOO_MANY_ATTEMPTS]. */
    val retryAfterSeconds: Int? = null,
) {
    enum class Reason {
        WRONG_PASSWORD,
        TOO_MANY_ATTEMPTS,

        /** Also when it was used before. */
        WRONG_CODE,

        /** The code came too late, or another setup was started since. */
        SETUP_EXPIRED,
        ALREADY_ENABLED,
        NOT_ENABLED,

        /** The user signs in with another service, or with the profile of someone else. */
        NO_PASSWORD,
    }
}

sealed class TwoStepResult<out T> {
    data class Done<out T>(
        val value: T,
    ) : TwoStepResult<T>()

    data class Refused(
        val error: TwoStepError,
    ) : TwoStepResult<Nothing>()
}
