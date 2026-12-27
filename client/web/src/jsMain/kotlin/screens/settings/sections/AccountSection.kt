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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.DialogFrame
import anystream.components.settings.FooterButton
import anystream.components.settings.SubmitButton
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.details
import org.jetbrains.compose.web.attributes.AutoComplete
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.autoComplete
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.*

/** Closes itself once the password is changed. */
@Composable
internal fun PasswordDialog(
    model: AccountScreenModel,
    onClose: () -> Unit,
) {
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var isVisible by remember { mutableStateOf(false) }
    val earlier = remember { model.passwordResult }
    val result = model.passwordResult.takeIf { it !== earlier }
    LaunchedEffect(result) { if (result?.isChanged == true) onClose() }
    val canSubmit = !model.isChangingPassword && currentPassword.isNotEmpty() && newPassword.isNotEmpty()
    DialogFrame("Change password", onClose, attrs = { classes("as-form-dialog", "is-small") }) {
        Form(attrs = {
            classes("as-form")
            onSubmit {
                it.preventDefault()
                if (canSubmit) model.onChangePassword(currentPassword, newPassword)
            }
        }) {
            Div({ classes("as-form-header") }) { H2 { Text("Change password") } }
            Div({ classes("as-form-body") }) {
                P { Text("This signs you out on all other devices.") }
                PasswordField("Current password", currentPassword, AutoComplete.currentPassword, isVisible) { currentPassword = it }
                PasswordField("New password", newPassword, AutoComplete.newPassword, isVisible) { newPassword = it }
                Label(attrs = { classes("form-check", "mb-3") }) {
                    CheckboxInput(checked = isVisible) {
                        classes("form-check-input")
                        onChange { isVisible = it.value }
                    }
                    Text("Show passwords")
                }
                if (result?.isChanged == false) FormMessage(result.message, isError = true)
            }
            Div({ classes("as-form-footer") }) {
                FooterButton("Cancel", onClick = onClose)
                SubmitButton("Change password", canSubmit)
            }
        }
    }
}

@Composable
internal fun PasswordField(
    label: String,
    value: String,
    autoComplete: AutoComplete,
    isVisible: Boolean,
    onChange: (String) -> Unit,
) {
    Label(attrs = { classes("d-block", "mb-3") }) {
        Text(label)
        Input(if (isVisible) InputType.Text else InputType.Password) {
            value(value)
            autoComplete(autoComplete)
            classes("form-control", "mt-1")
            onInput { onChange(it.value) }
        }
    }
}

/** Read aloud when it appears. */
@Composable
internal fun FormMessage(
    text: String,
    isError: Boolean,
) {
    P({
        attr("role", if (isError) "alert" else "status")
        if (isError) classes("text-danger")
    }) { Text(text) }
}

@Composable
internal fun SettingsButton(
    text: String,
    label: String? = null,
    isEnabled: Boolean = true,
    isDangerous: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        type(ButtonType.Button)
        classes("as-btn-secondary", "flex-shrink-0")
        if (isDangerous) classes("text-danger")
        if (label != null) attr("aria-label", label)
        if (!isEnabled) disabled()
        onClick { onClick() }
    }) { Text(text) }
}
