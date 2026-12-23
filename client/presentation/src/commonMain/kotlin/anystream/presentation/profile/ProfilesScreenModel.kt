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
import anystream.presentation.core.ScreenModel

/** The people who use this device. */
sealed interface ProfilesScreenModel : ScreenModel {
    data object Loading : ProfilesScreenModel

    data class LoadingFailed(
        val message: String,
        val onRetry: () -> Unit,
    ) : ProfilesScreenModel

    data class Loaded(
        val profiles: List<Profile>,
        val currentUserId: UserId?,
        val isSwitching: Boolean = false,
        /** Whose PIN is needed. */
        val pinPrompt: PinPrompt? = null,
        val message: String? = null,
        val onSelect: (Profile) -> Unit = {},
        val onReload: () -> Unit = {},
        val onMessageShown: () -> Unit = {},
        /** Of the managed profile that was chosen with [onShowViewingTime]. */
        val viewingTime: ViewingTimeModel? = null,
        /** Null for users who manage no profiles. */
        val onShowViewingTime: ((Profile) -> Unit)? = null,
    ) : ProfilesScreenModel {
        /** Managed profiles can't change others. */
        val canManage: Boolean = profiles.any { it.user.id == currentUserId && !it.user.isManaged }
    }
}

data class PinPrompt(
    val profile: Profile,
    val error: String? = null,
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
            "The PIN is wrong."
        }

        SwitchProfileResult.PinRequired -> {
            "$name can manage the server, so a PIN is needed to switch to them. They can set one in the settings of the web app."
        }

        SwitchProfileResult.NotFound -> {
            "$name can't be used anymore."
        }

        is SwitchProfileResult.TooManyAttempts -> {
            tooManyAttemptsMessage(wait, secrets = "PINs")
        }
    }
}
