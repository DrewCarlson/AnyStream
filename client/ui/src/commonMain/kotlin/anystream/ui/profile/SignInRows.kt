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
package anystream.ui.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.details
import anystream.presentation.account.title
import anystream.ui.forms.FormSheet
import anystream.ui.settings.pages.OpenRow
import anystream.ui.settings.pages.REQUIRED
import anystream.ui.settings.pages.RowLine
import anystream.ui.settings.pages.rememberReturningFocus
import anystream.ui.settings.pages.secretRow
import anystream.ui.settings.pages.smallForm

/** How the user signs in: their password and two-step login. */
@Composable
internal fun SignInRows(
    model: AccountScreenModel,
    isFirst: Boolean = false,
) {
    val hasTwoStep = model.twoStep.state != null
    if (model.hasPassword) PasswordRow(model, isFirst)
    if (model.hasPassword && hasTwoStep) RowLine()
    if (hasTwoStep) TwoStepRow(model.twoStep, isFirst = isFirst && !model.hasPassword)
}

@Composable
private fun PasswordRow(
    model: AccountScreenModel,
    isFirst: Boolean,
) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    val focus = rememberReturningFocus(isOpen)
    OpenRow(
        title = "Change password",
        onClick = { isOpen = true },
        detail = model.passwordResult?.takeIf { it.isChanged }?.message,
        isFirst = isFirst,
        modifier = Modifier.focusRequester(focus),
    )
    if (isOpen) PasswordSheet(model, onClose = { isOpen = false })
}

@Composable
private fun PasswordSheet(
    model: AccountScreenModel,
    onClose: () -> Unit,
) {
    // Never in the saved state.
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var hasTried by remember { mutableStateOf(false) }
    var errorCount by remember { mutableIntStateOf(0) }
    val earlier = remember { model.passwordResult }
    val result = model.passwordResult.takeIf { it !== earlier }
    val currentOnClose by rememberUpdatedState(onClose)
    LaunchedEffect(result) {
        when (result?.isChanged) {
            true -> {
                currentOnClose()
            }

            false -> {
                errorCount += 1
            }

            null -> {}
        }
    }

    fun missing(text: String) = REQUIRED.takeIf { hasTried && text.isEmpty() }

    val form = smallForm(
        id = "password",
        title = "Change password",
        help = "This signs you out on all other devices.",
        rows = listOf(
            secretRow("current", "Current password", current, missing(current)) { current = it },
            secretRow("new", "New password", new, missing(new)) { new = it },
        ),
        mainText = "Change password",
        onMain = {
            if (current.isEmpty() || new.isEmpty()) {
                hasTried = true
                errorCount += 1
            } else {
                model.onChangePassword(current, new)
            }
        },
        onClose = onClose,
        isBusy = model.isChangingPassword,
        hasChanges = current.isNotEmpty() || new.isNotEmpty(),
        error = result?.takeUnless { it.isChanged }?.message,
        errorCount = errorCount,
    )
    FormSheet(form)
}
