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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ErrorBar
import anystream.libs.QRCodeImage
import anystream.presentation.account.TwoStepModel
import anystream.presentation.account.TwoStepState
import anystream.screens.settings.SettingsGroup
import org.jetbrains.compose.web.attributes.AutoComplete
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

private const val CODE_GROUP = 4

/** Lets the user ask for a code of an authenticator app after their password. */
@Composable
internal fun TwoStepGroup(model: TwoStepModel) {
    val state = model.state ?: return
    SettingsGroup("Two-step login") { TwoStepContent(model, state) }
}

@Composable
private fun TwoStepContent(
    model: TwoStepModel,
    state: TwoStepState,
) {
    when (state) {
        TwoStepState.FailedToLoad -> {
            ErrorBar("Couldn't load two-step login.", model.onRetry)
        }

        TwoStepState.Off -> {
            P { Text("Protect your account with a code from an authenticator app when you sign in with your password.") }
            PasswordAction(model, "Set up two-step login", model.onStartSetup)
        }

        is TwoStepState.Confirming -> {
            Setup(model, state)
        }

        is TwoStepState.RecoveryCodes -> {
            P {
                Text(
                    "Two-step login is on. Save these recovery codes now. They won't be shown again. " +
                        "Each code lets you sign in once if you don't have your phone.",
                )
            }
            Pre { Text(state.codes.joinToString("\n")) }
            SettingsButton("I've saved them", isEnabled = !model.isBusy, onClick = model.onClose)
        }

        is TwoStepState.On -> {
            P { Text("Two-step login is on. Recovery codes left: ${state.recoveryCodesLeft}.") }
            PasswordAction(model, "New recovery codes", model.onReplaceRecoveryCodes, "Turn off two-step login", model.onDisable)
        }
    }
}

/** What needs the password, with a less prominent [otherText] that needs it as well. */
@Composable
private fun PasswordAction(
    model: TwoStepModel,
    text: String,
    onClick: (String) -> Unit,
    otherText: String? = null,
    onOtherClick: (String) -> Unit = {},
) {
    var password by remember { mutableStateOf("") }
    val canSubmit = password.isNotEmpty() && !model.isBusy
    TwoStepForm(model, text, canSubmit, onDone = { onClick(password) }, otherButton = {
        if (otherText != null) {
            SettingsButton(otherText, isEnabled = canSubmit, isDangerous = true) { onOtherClick(password) }
        }
    }) {
        PasswordField("Your password", password, AutoComplete.currentPassword, isVisible = false) { password = it }
    }
}

@Composable
private fun Setup(
    model: TwoStepModel,
    state: TwoStepState.Confirming,
) {
    var code by remember { mutableStateOf("") }
    P { Text("Scan this code with your authenticator app, or enter the key manually.") }
    QRCodeImage(state.uri) {
        attr("role", "img")
        attr("aria-label", "QR code for your authenticator app")
    }
    P { Code { Text(state.secret.chunked(CODE_GROUP).joinToString(" ")) } }
    TwoStepForm(
        model = model,
        text = "Turn on two-step login",
        canSubmit = code.isNotBlank() && !model.isBusy,
        onDone = { model.onConfirmSetup(code) },
        otherButton = { SettingsButton("Cancel", isEnabled = !model.isBusy, onClick = model.onClose) },
    ) {
        Label(attrs = { classes("d-block", "mb-3") }) {
            Text("Code from the app")
            Input(InputType.Text) {
                value(code)
                attr("autocomplete", "one-time-code")
                attr("inputmode", "numeric")
                classes("form-control", "mt-1")
                onInput { code = it.value }
            }
        }
    }
}

@Composable
private fun TwoStepForm(
    model: TwoStepModel,
    text: String,
    canSubmit: Boolean,
    onDone: () -> Unit,
    otherButton: @Composable () -> Unit,
    field: @Composable () -> Unit,
) {
    Form(attrs = {
        classes("as-settings-form")
        onSubmit {
            it.preventDefault()
            if (canSubmit) onDone()
        }
    }) {
        field()
        model.error?.let { FormMessage(it, isError = true) }
        Div({
            classes("d-flex", "flex-wrap")
            style { gap(10.px) }
        }) {
            Button({
                type(ButtonType.Submit)
                classes("as-btn-primary")
                if (!canSubmit) disabled()
            }) { Text(text) }
            otherButton()
        }
    }
}
