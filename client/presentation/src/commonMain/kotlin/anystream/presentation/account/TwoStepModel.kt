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
package anystream.presentation.account

import anystream.models.api.TwoStepError
import kotlin.time.Duration.Companion.seconds

/** The codes that the user enters after their password. */
data class TwoStepModel(
    /** Null until it is loaded, and for users and servers without it. */
    val state: TwoStepState? = null,
    /** Null until it is known, and for older servers. */
    val hasPassword: Boolean? = null,
    val isBusy: Boolean = false,
    /** Why the last change was refused. */
    val error: String? = null,
    val onRetry: () -> Unit = {},
    val onStartSetup: (password: String) -> Unit = {},
    val onConfirmSetup: (code: String) -> Unit = {},
    /** Goes back from [TwoStepState.Confirming] and [TwoStepState.RecoveryCodes]. */
    val onClose: () -> Unit = {},
    val onReplaceRecoveryCodes: (password: String) -> Unit = {},
    val onDisable: (password: String) -> Unit = {},
)

sealed class TwoStepState {
    data object FailedToLoad : TwoStepState()

    data object Off : TwoStepState()

    /** Nothing has changed yet, the user adds the account to an app and enters its first code. */
    data class Confirming(
        val secret: String,
        /** The content of the QR code. */
        val uri: String,
    ) : TwoStepState()

    /** They are only shown this time. */
    data class RecoveryCodes(
        val codes: List<String>,
    ) : TwoStepState()

    data class On(
        val recoveryCodesLeft: Int,
    ) : TwoStepState()
}

internal val TwoStepError.message: String
    get() = when (reason) {
        TwoStepError.Reason.WRONG_PASSWORD -> "Incorrect password."
        TwoStepError.Reason.TOO_MANY_ATTEMPTS -> tooManyAttemptsMessage((retryAfterSeconds ?: 60).seconds)
        TwoStepError.Reason.WRONG_CODE -> "Incorrect code. Make sure your device's clock is correct."
        TwoStepError.Reason.SETUP_EXPIRED -> "Setup timed out. Remove the old entry from your authenticator app and start again."
        TwoStepError.Reason.ALREADY_ENABLED -> "Two-step login is already on. If you don't have recovery codes, create new ones."
        TwoStepError.Reason.NOT_ENABLED -> "Two-step login is off."
        TwoStepError.Reason.NO_PASSWORD -> "Your account doesn't have a password because you sign in with another service."
    }
