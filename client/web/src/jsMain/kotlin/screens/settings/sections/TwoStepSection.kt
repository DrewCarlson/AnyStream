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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.ErrorBar
import anystream.components.settings.AskBeforeUnload
import anystream.components.settings.FooterButton
import anystream.components.settings.FormPart
import anystream.components.settings.SubmitButton
import anystream.libs.QRCodeImage
import anystream.presentation.account.TwoStepModel
import anystream.presentation.account.TwoStepState
import anystream.screens.settings.HoldUnsavedChanges
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.AutoComplete
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.*

private const val TITLE = "Two-step login"
private const val CODE_GROUP = 4

/** The recovery codes aren't shown again, so they only go with their own button. */
@Composable
internal fun TwoStepDialog(
    model: TwoStepModel,
    state: TwoStepState,
    onClose: () -> Unit,
) {
    fun close() {
        if (state is TwoStepState.RecoveryCodes) return
        if (state is TwoStepState.Confirming) model.onClose()
        onClose()
    }
    val isLost = state is TwoStepState.RecoveryCodes
    AskBeforeUnload(isLost)
    HoldUnsavedChanges(isLost, remember { window.location.pathname }, isShownOnce = true, onDiscard = {})
    DialogFrame(TITLE, ::close, attrs = { classes("as-form-dialog", "is-small") }) {
        // Another state is another form, whose first field gets the focus.
        key(state::class) { TwoStepPart(model, state, ::close, onSaved = onClose) }
    }
}

@Composable
private fun TwoStepPart(
    model: TwoStepModel,
    state: TwoStepState,
    onClose: () -> Unit,
    onSaved: () -> Unit,
) {
    when (state) {
        TwoStepState.FailedToLoad -> {
            FormPart(TITLE, help = null, onSubmit = {}, footer = { FooterButton("Close", onClick = onClose) }) {
                ErrorBar("Couldn't load two-step login.", model.onRetry)
            }
        }

        TwoStepState.Off -> {
            PasswordPart(
                model = model,
                help = "Protect your account with a code from an authenticator app when you sign in with your password.",
                mainText = "Continue",
                onDone = model.onStartSetup,
                onClose = onClose,
            )
        }

        is TwoStepState.Confirming -> {
            Setup(model, state, onClose)
        }

        is TwoStepState.RecoveryCodes -> {
            FormPart(
                title = "Save your recovery codes",
                help = "Each code lets you sign in once if you don't have your phone. They won't be shown again.",
                isBusy = model.isBusy,
                onSubmit = {
                    model.onClose()
                    onSaved()
                },
                footer = { SubmitButton("I've saved them", isEnabled = !model.isBusy) },
            ) {
                Pre({ classes("as-recovery-codes") }) { Text(state.codes.joinToString("\n")) }
            }
        }

        is TwoStepState.On -> {
            PasswordPart(
                model = model,
                help = "Two-step login is on. Recovery codes left: ${state.recoveryCodesLeft}.",
                mainText = "New recovery codes",
                onDone = model.onReplaceRecoveryCodes,
                onClose = onClose,
                onTurnOff = model.onDisable,
            )
        }
    }
}

/** What needs the password. */
@Composable
private fun PasswordPart(
    model: TwoStepModel,
    help: String,
    mainText: String,
    onDone: (password: String) -> Unit,
    onClose: () -> Unit,
    onTurnOff: ((password: String) -> Unit)? = null,
) {
    var password by remember { mutableStateOf("") }
    val canSubmit = password.isNotEmpty() && !model.isBusy
    FormPart(
        title = TITLE,
        help = help,
        isBusy = model.isBusy,
        onSubmit = { if (canSubmit) onDone(password) },
        footer = {
            if (onTurnOff != null) FooterButton("Turn off", canSubmit, isDangerous = true) { onTurnOff(password) }
            Span({ classes("as-form-space") })
            FooterButton("Cancel", onClick = onClose)
            SubmitButton(mainText, canSubmit)
        },
    ) {
        PasswordField("Your password", password, AutoComplete.currentPassword, isVisible = false) { password = it }
        model.error?.let { DialogError(it) }
    }
}

@Composable
private fun Setup(
    model: TwoStepModel,
    state: TwoStepState.Confirming,
    onClose: () -> Unit,
) {
    var code by remember { mutableStateOf("") }
    val canSubmit = code.isNotBlank() && !model.isBusy
    FormPart(
        title = TITLE,
        help = "Scan this code with your authenticator app, or enter the key manually.",
        isBusy = model.isBusy,
        onSubmit = { if (canSubmit) model.onConfirmSetup(code) },
        footer = {
            FooterButton("Cancel", onClick = onClose)
            SubmitButton("Turn on", canSubmit)
        },
    ) {
        QRCodeImage(state.uri, "QR code for your authenticator app", "as-two-step-code")
        P { Code { Text(state.secret.chunked(CODE_GROUP).joinToString(" ")) } }
        Label(attrs = { classes("d-block") }) {
            Text("Code from the app")
            Input(InputType.Text) {
                value(code)
                attr("autocomplete", "one-time-code")
                attr("inputmode", "numeric")
                classes("form-control", "mt-1")
                onInput { code = it.value }
            }
        }
        model.error?.let { DialogError(it) }
    }
}
