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
import anystream.models.api.MANAGED_PROFILES_MAX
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
        /** While the user has to choose a PIN for themself, before they add or switch to somebody. */
        val ownPin: PinPrompt? = null,
        /** The profile that is added or changed. */
        val editor: ProfileEditorModel? = null,
        /** The account of somebody else that is added. */
        val addAccount: AddAccountModel? = null,
        /** Whether the user can't change anything on the server. */
        val canOnlyWatch: Boolean = true,
        /** Only for those with [canEdit]. */
        val onEdit: (Profile) -> Unit = {},
        /** A new profile, only for users with [canAdd] like [onAddAccount]. */
        val onAdd: () -> Unit = {},
        val onAddAccount: () -> Unit = {},
    ) : ProfilesScreenModel {
        private val current = profiles.find { it.user.id == currentUserId }

        /** Managed profiles and added accounts can't change others. */
        val canManage: Boolean = current != null && !current.user.isManaged && current.addedTo == null
        val canAdd: Boolean = canManage && profiles.size <= MANAGED_PROFILES_MAX

        /** Accounts that were added only change themselves, but can be removed. */
        fun canEdit(profile: Profile): Boolean = canManage || (profile.addedTo != null && profile.user.id == currentUserId)

        fun pinReason(profile: Profile): String? = pinReason(profile, profiles.size, canOnlyWatch)
    }
}

/** Why the user can't remove the PIN of their own [profile], null when they can or when it is managed. */
internal fun pinReason(
    profile: Profile,
    householdSize: Int,
    canOnlyWatch: Boolean,
): String? =
    when {
        profile.user.isManaged -> null
        profile.addedTo != null -> if (canOnlyWatch) null else "You can do more than watch, so you can change your PIN but not remove it."
        householdSize > 1 -> "You need it to switch back to yourself, so you can change it but not remove it."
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
            "$name can do more than watch and has no PIN, so this device can't switch to them. " +
                "To set one, $name has to sign in with their password."
        }

        SwitchProfileResult.OwnPinRequired -> {
            "Set a PIN for yourself first. You need it to switch back."
        }

        SwitchProfileResult.NotFound -> {
            "$name is no longer available."
        }

        is SwitchProfileResult.TooManyAttempts -> {
            tooManyAttemptsMessage(wait, secrets = "PINs")
        }
    }
}
