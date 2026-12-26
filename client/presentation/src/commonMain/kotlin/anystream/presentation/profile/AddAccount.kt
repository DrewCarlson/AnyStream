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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.AddProfileResult
import anystream.models.api.AddAccountBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.HouseholdError
import anystream.models.api.MANAGED_PROFILES_MAX
import anystream.models.api.isValidPin
import anystream.presentation.auth.login.message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the other person enters. */
data class AccountDraft(
    val username: String = "",
    val password: String = "",
    val code: String = "",
    val pin: String = "",
)

/** Adds an account with its own login to the household. */
data class AddAccountModel(
    val draft: AccountDraft = AccountDraft(),
    /** The password was right, and the account has two-step login. */
    val needsCode: Boolean = false,
    /** The password was right, and others may only switch to the account with a PIN. */
    val needsPin: Boolean = false,
    val error: String? = null,
    val isBusy: Boolean = false,
    val onDraftChange: (change: (AccountDraft) -> AccountDraft) -> Unit = {},
    val onAdd: () -> Unit = {},
    val onClose: () -> Unit = {},
) {
    val canAdd: Boolean
        get() = !isBusy && draft.username.isNotBlank() && draft.password.isNotEmpty() &&
            (!needsCode || draft.code.isNotBlank()) &&
            (!needsPin || isValidPin(draft.pin))
}

val HouseholdError.message: String
    get() = when (reason) {
        HouseholdError.Reason.OWNER_PIN_REQUIRED -> "Set a PIN for yourself first."
        HouseholdError.Reason.PIN_REQUIRED -> "This account needs a PIN."
        HouseholdError.Reason.LOGIN_REFUSED -> (login ?: CreateSessionResponse.Error()).message
        HouseholdError.Reason.TOO_MANY_PROFILES -> "You can only have $MANAGED_PROFILES_MAX profiles. Delete one first."
        HouseholdError.Reason.IN_HOUSEHOLD -> "This account is already in a household."
        HouseholdError.Reason.HAS_PROFILES -> "This account has its own profiles. Delete them first."
        HouseholdError.Reason.NOT_ALLOWED -> "You can't add profiles here."
    }

/** @param ownPin what the user chose for themself, null when they have one. */
@Composable
internal fun produceAddAccount(
    client: AnyStreamClient,
    ownPin: String?,
    onAdd: () -> Unit,
    onClose: () -> Unit,
): AddAccountModel {
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(AccountDraft()) }
    var needsCode by remember { mutableStateOf(false) }
    var needsPin by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    fun add() {
        val body = AddAccountBody(
            username = draft.username.trim(),
            password = draft.password,
            code = draft.code.takeIf { needsCode },
            pin = draft.pin.takeIf { needsPin },
            ownerPin = ownPin,
        )
        isBusy = true
        error = null
        scope.launch {
            try {
                // Closing the screen doesn't take it back.
                val result = withContext(NonCancellable) {
                    client.household.addAccount(body).also { if (it is AddProfileResult.Added) onAdd() }
                }
                val refusal = (result as? AddProfileResult.Refused)?.error
                when {
                    refusal == null -> onClose()
                    refusal.reason == HouseholdError.Reason.PIN_REQUIRED -> needsPin = true
                    refusal.login?.codeError == CreateSessionResponse.CodeError.REQUIRED -> needsCode = true
                    else -> error = refusal.message
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                error = "Couldn't add the account. Try again."
            } finally {
                isBusy = false
            }
        }
    }

    val model = AddAccountModel(
        draft = draft,
        needsCode = needsCode,
        needsPin = needsPin,
        error = error,
        isBusy = isBusy,
        onDraftChange = { change ->
            val changed = change(draft)
            if (changed.username != draft.username) {
                needsCode = false
                needsPin = false
            }
            draft = changed
        },
        onClose = onClose,
    )
    return model.copy(onAdd = { if (model.canAdd) add() })
}
