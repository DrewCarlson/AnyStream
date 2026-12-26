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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.AddProfileResult
import anystream.client.api.HouseholdApiClient
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.UserId
import anystream.models.api.PROFILE_NAME_LENGTH_MAX
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val NOT_SAVED = "Couldn't save your change. Try again."

const val REMOVE_ACCOUNT_TEXT =
    "The account keeps its history and permissions. Devices of the household that are using it are signed out."

/** A profile as it is edited. */
data class ProfileDraft(
    val name: String = "",
    /** Null for the standard color. */
    val avatarColor: AvatarColor? = null,
    /** Only for managed profiles. */
    val limits: ContentAccess = ContentAccess.All,
) {
    constructor(profile: Profile) : this(
        name = profile.user.displayName,
        avatarColor = profile.user.avatarColor,
        limits = profile.limits ?: ContentAccess.All,
    )
}

data class ProfileEditorModel(
    /** As the server has it, null for a new one. */
    val profile: Profile? = null,
    val draft: ProfileDraft = ProfileDraft(),
    /** What the profile can be limited to. */
    val libraries: List<Library> = emptyList(),
    /** Why [draft] wasn't saved. */
    val error: String? = null,
    val isBusy: Boolean = false,
    /** Whether it is the profile of the user, who only removes those of others with an own login. */
    val isOwn: Boolean = false,
    /** Why the PIN can't be removed, null when it can. */
    val pinReason: String? = null,
    /** While a new PIN is entered. */
    val newPin: PinPrompt? = null,
    val onDraftChange: (change: (ProfileDraft) -> ProfileDraft) -> Unit = {},
    val onSave: () -> Unit = {},
    val onChangePin: () -> Unit = {},
    val onRemovePin: () -> Unit = {},
    val onDelete: () -> Unit = {},
    /** For [isAdded], the account itself stays. */
    val onRemoveAccount: () -> Unit = {},
    val onClose: () -> Unit = {},
) {
    /** Whether the user limits and deletes it, unlike the profile of themself. */
    val isManaged: Boolean get() = profile == null || profile.user.isManaged

    /** Whether it has its own login and was added to the household. */
    val isAdded: Boolean get() = profile?.addedTo != null
    val canChange: Boolean get() = isOwn || !isAdded
    val canSave: Boolean get() = !isBusy && draft.name.trim().length in 1..PROFILE_NAME_LENGTH_MAX
}

/**
 * Adds a profile, or changes it.
 *
 * @param profile null for a new one.
 * @param ownPin for a new one, when the user has no PIN yet.
 * @return why it was refused, null when it was saved.
 */
suspend fun HouseholdApiClient.saveProfile(
    profile: Profile?,
    draft: ProfileDraft,
    ownPin: String? = null,
): String? {
    val name = draft.name.trim()
    if (profile == null) {
        val result = createProfile(ProfileBody(name, draft.avatarColor, draft.limits, ownPin))
        return (result as? AddProfileResult.Refused)?.error?.message
    }
    val limits = draft.limits.takeIf { it != profile.limits && profile.user.isManaged }
    updateProfile(profile.user.id, ProfileBody(name, draft.avatarColor, limits))
    return null
}

/**
 * @param profile null for a new one.
 * @param ownPin see [saveProfile].
 * @param onChange also called when the editor was closed meanwhile.
 * @param onFailure for changes that aren't part of the draft.
 */
@Composable
internal fun produceProfileEditor(
    client: AnyStreamClient,
    profile: Profile?,
    ownPin: String?,
    isOwn: Boolean,
    pinReason: String?,
    onChange: () -> Unit,
    onFailure: (message: String) -> Unit,
    onClose: () -> Unit,
): ProfileEditorModel {
    val scope = rememberCoroutineScope()
    val libraries by client.library.libraries.collectAsState()
    var draft by remember { mutableStateOf(if (profile == null) ProfileDraft() else ProfileDraft(profile)) }
    var error by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var isEnteringPin by remember { mutableStateOf(false) }
    var pinError by remember { mutableStateOf<String?>(null) }

    /** @param request returns why it was refused. */
    fun change(
        onDone: () -> Unit,
        onRefused: (message: String) -> Unit,
        request: suspend () -> String?,
    ) {
        if (isBusy) return
        isBusy = true
        scope.launch {
            try {
                // Closing the editor doesn't take it back.
                val refusal = withContext(NonCancellable) { request().also { if (it == null) onChange() } }
                if (refusal == null) onDone() else onRefused(refusal)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                onRefused(NOT_SAVED)
            } finally {
                isBusy = false
            }
        }
    }

    fun setPin(
        userId: UserId,
        pin: String?,
        onRefused: (message: String) -> Unit,
    ) = change(onDone = { isEnteringPin = false }, onRefused) {
        client.household.setPin(userId, pin)
        null
    }

    return ProfileEditorModel(
        profile = profile,
        draft = draft,
        libraries = libraries,
        error = error,
        isBusy = isBusy,
        isOwn = isOwn,
        pinReason = pinReason,
        newPin = profile?.takeIf { isEnteringPin }?.let {
            PinPrompt(
                profile = it,
                error = pinError,
                onConfirm = { pin ->
                    pinError = null
                    setPin(it.user.id, pin, onRefused = { message -> pinError = message })
                },
                onDismiss = { isEnteringPin = false },
            )
        },
        onDraftChange = { change -> draft = change(draft) },
        onSave = {
            error = null
            change(onDone = onClose, onRefused = { error = it }) { client.household.saveProfile(profile, draft, ownPin) }
        },
        onChangePin = {
            pinError = null
            isEnteringPin = true
        },
        onRemovePin = { if (profile != null) setPin(profile.user.id, pin = null, onRefused = onFailure) },
        onDelete = {
            if (profile != null) {
                change(onDone = onClose, onRefused = onFailure) {
                    client.household.deleteProfile(profile.user.id)
                    null
                }
            }
        },
        onRemoveAccount = {
            if (profile != null) {
                change(onDone = onClose, onRefused = onFailure) {
                    client.household.removeAccount(profile.user.id)
                    null
                }
            }
        },
        onClose = onClose,
    )
}
