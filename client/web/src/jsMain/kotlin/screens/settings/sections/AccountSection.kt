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
import anystream.LocalAnyStreamClient
import anystream.models.api.UserDevice
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.AccountScreenPresenter
import anystream.presentation.account.AccountScreenProps
import anystream.presentation.account.details
import anystream.presentation.account.title
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsSubheading
import org.jetbrains.compose.web.attributes.AutoComplete
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.autoComplete
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import kotlin.time.Clock

/** The devices, the password, the two-step login and the API keys of the user who is signed in. */
@Composable
fun AccountSection() {
    val client = LocalAnyStreamClient.current
    val presenter = remember(client) { AccountScreenPresenter(client) }
    val model = presenter.model(AccountScreenProps)
    SettingsSection(
        title = "Your account",
        subtitle = "Where you are signed in, your password, and keys for other programs.",
    ) {
        SettingsSubheading("Signed in devices")
        DeviceList(model)
        if (model.hasPassword) {
            SettingsSubheading("Change password")
            PasswordForm(model)
        }
        TwoStepSection(model.twoStep)
        // Older servers have none.
        if (model.apiKeys != null) {
            SettingsSubheading("API keys")
            ApiKeyList(model)
        }
    }
}

@Composable
private fun DeviceList(model: AccountScreenModel) {
    val devices = model.devices
    if (devices == null && !model.hasFailedToLoad) P { Text("Loading…") }
    if (!devices.isNullOrEmpty()) {
        Ul({ classes("list-unstyled", "mb-3") }) {
            devices.forEach { DeviceRow(it, onSignOut = { model.onSignOutDevice(it) }) }
        }
    }
    if (model.hasFailedToLoad) {
        FormMessage("Your devices could not be loaded.", isError = true)
        SettingsButton("Retry", onClick = model.onRetry)
    }
    if (model.hasFailedToSignOut) FormMessage("The device could not be signed out.", isError = true)
    if (devices.orEmpty().any { !it.isCurrent }) {
        SettingsButton("Sign out all other devices", onClick = model.onSignOutOthers)
    }
}

@Composable
private fun DeviceRow(
    device: UserDevice,
    onSignOut: () -> Unit,
) {
    Li({
        classes("d-flex", "align-items-center", "border-bottom", "py-3")
        style { gap(16.px) }
    }) {
        Div({
            classes("flex-grow-1")
            style { property("overflow-wrap", "anywhere") }
        }) {
            Div { Text(device.title) }
            Small({ classes("text-secondary") }) { Text(device.details(Clock.System.now())) }
        }
        if (!device.isCurrent) SettingsButton("Sign out", "Sign out ${device.title}", onClick = onSignOut)
    }
}

@Composable
private fun PasswordForm(model: AccountScreenModel) {
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var isVisible by remember { mutableStateOf(false) }
    val result = model.passwordResult
    LaunchedEffect(result) {
        if (result?.isChanged == true) {
            currentPassword = ""
            newPassword = ""
        }
    }
    Form(attrs = {
        style { maxWidth(420.px) }
        onSubmit {
            it.preventDefault()
            if (currentPassword.isNotEmpty() && newPassword.isNotEmpty()) model.onChangePassword(currentPassword, newPassword)
        }
    }) {
        PasswordField("Current password", currentPassword, AutoComplete.currentPassword, isVisible) { currentPassword = it }
        PasswordField("New password", newPassword, AutoComplete.newPassword, isVisible) { newPassword = it }
        Label(attrs = { classes("form-check", "mb-3") }) {
            CheckboxInput(checked = isVisible) {
                classes("form-check-input")
                onChange { isVisible = it.value }
            }
            Text("Show passwords")
        }
        if (result != null) FormMessage(result.message, isError = !result.isChanged)
        Button({
            type(ButtonType.Submit)
            classes("as-btn-primary")
            if (model.isChangingPassword || currentPassword.isEmpty() || newPassword.isEmpty()) disabled()
        }) { Text("Change password") }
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
