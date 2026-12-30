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
package anystream.presentation.profile

import anystream.client.api.SwitchProfileResult
import anystream.models.UserId
import anystream.models.api.Profile
import anystream.presentation.account.tooManyAttemptsMessage
import anystream.presentation.app.SignOutModel
import anystream.presentation.core.ScreenModel

/** The people who use this device. */
sealed interface ProfilesScreenModel : ScreenModel {
    /** Only at the start of the app, when nothing else is shown yet. */
    val signOut: SignOutModel?

    data class Loading(
        override val signOut: SignOutModel? = null,
    ) : ProfilesScreenModel

    data class LoadingFailed(
        val message: String,
        val onRetry: () -> Unit,
        override val signOut: SignOutModel? = null,
    ) : ProfilesScreenModel

    data class Loaded(
        val profiles: List<Profile>,
        val currentUserId: UserId?,
        val isSwitching: Boolean = false,
        /** Whose PIN is needed. */
        val pinPrompt: PinPrompt? = null,
        val message: String? = null,
        val onSelect: (Profile) -> Unit = {},
        val onMessageShown: () -> Unit = {},
        /** While the user has to choose a PIN for themself, before they add or switch to somebody. */
        val ownPin: PinPrompt? = null,
        /** Leads to where they are added and changed, null for managed profiles, which can't do that. */
        val onManage: (() -> Unit)? = null,
        override val signOut: SignOutModel? = null,
    ) : ProfilesScreenModel
}

/** Older servers don't tell it, and need one from everyone. */
internal val Profile.mustHavePin: Boolean get() = needsPin != false

/** Why the user can't remove the PIN of their own [profile], null when they can or when it is managed. */
internal fun pinReason(
    profile: Profile,
    householdSize: Int,
): String? =
    when {
        profile.user.isManaged || !profile.mustHavePin -> null
        profile.addedTo != null || householdSize > 1 -> "You can manage the server, so you can change it but not remove it."
        else -> null
    }

data class PinPrompt(
    val profile: Profile,
    val error: String? = null,
    /** What the PIN is for. */
    val hint: String? = null,
    val onConfirm: (pin: String) -> Unit = {},
    val onDismiss: () -> Unit = {},
)

/** Null when it worked. */
fun SwitchProfileResult.failure(profile: Profile): String? {
    val name = profile.user.displayName
    return when (this) {
        SwitchProfileResult.Switched -> {
            null
        }

        SwitchProfileResult.WrongPin -> {
            "Incorrect PIN."
        }

        SwitchProfileResult.PinRequired -> {
            "$name has no PIN, so this device can't switch to them. " +
                "To set one, $name has to sign in with their password."
        }

        SwitchProfileResult.OwnPinRequired -> {
            "Set a PIN for yourself first."
        }

        SwitchProfileResult.NotFound -> {
            "$name is no longer available."
        }

        is SwitchProfileResult.TooManyAttempts -> {
            tooManyAttemptsMessage(wait, secrets = "PINs")
        }

        SwitchProfileResult.Unreachable -> {
            "Couldn't reach your server to check the PIN. Try again."
        }
    }
}
