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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import anystream.presentation.account.TwoStepModel
import anystream.presentation.account.TwoStepState
import anystream.ui.components.PrimaryButton
import anystream.ui.components.QrCodeImage
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus

private const val CODE_GROUP = 4
private const val LABEL = "Two-step login"

/** Lets the user ask for a code of an authenticator app after their password. */
@Composable
internal fun ColumnScope.TwoStepRows(model: TwoStepModel) {
    var isOpen by remember(model.state) { mutableStateOf(false) }
    when (val state = model.state) {
        null -> {}

        TwoStepState.FailedToLoad -> {
            RetryMessage("Couldn't load two-step login.", model.onRetry)
        }

        TwoStepState.Off -> {
            ExpandableRow(LABEL, isOpen, onClick = { isOpen = !isOpen }, value = "Off")
            if (isOpen) {
                SettingsMessage("When you sign in with your password, you'll also enter a code from an authenticator app on your phone.")
                PasswordAction(model, "Set up", model.onStartSetup)
            }
        }

        is TwoStepState.Confirming -> {
            StepTitle()
            Setup(model, state)
        }

        is TwoStepState.RecoveryCodes -> {
            StepTitle()
            RecoveryCodes(model, state)
        }

        is TwoStepState.On -> {
            ExpandableRow(LABEL, isOpen, onClick = { isOpen = !isOpen }, value = "On")
            if (isOpen) {
                SettingsMessage("Recovery codes left: ${state.recoveryCodesLeft}")
                PasswordAction(model, "New recovery codes", model.onReplaceRecoveryCodes, "Turn off", model.onDisable)
            }
        }
    }
}

@Composable
private fun StepTitle() {
    Text(LABEL, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = Space.m, top = Space.m, end = Space.m))
}

/** What needs the password, with a less prominent [otherText] that needs it as well. */
@Composable
private fun ColumnScope.PasswordAction(
    model: TwoStepModel,
    text: String,
    onClick: (String) -> Unit,
    otherText: String? = null,
    onOtherClick: (String) -> Unit = {},
) {
    var password by remember { mutableStateOf(TextFieldValue()) }
    val canSubmit = password.text.isNotEmpty()
    Column(modifier = Modifier.padding(horizontal = Space.m, vertical = Space.xs)) {
        PasswordField("Your password", password, ContentType.Password, isVisible = false, isLocked = model.isBusy, onDone = {
            // With two actions the user chooses one of the buttons.
            if (canSubmit && otherText == null) onClick(password.text)
        }) { password = it }
    }
    ActionButton(model, text, canSubmit) { onClick(password.text) }
    if (otherText != null) {
        TextButton(
            onClick = { onOtherClick(password.text) },
            enabled = canSubmit,
            modifier = Modifier.padding(horizontal = Space.xxs).padding(bottom = Space.xs).keepsFocus(),
        ) { Text(otherText) }
    }
}

@Composable
private fun ColumnScope.Setup(
    model: TwoStepModel,
    state: TwoStepState.Confirming,
) {
    var code by remember { mutableStateOf(TextFieldValue()) }
    val canSubmit = code.text.isNotBlank()
    val submit = { if (canSubmit) model.onConfirmSetup(code.text) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .takesFocus()
            .scrollsWithKeys()
            .padding(horizontal = Space.m, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Text("Scan this with your authenticator app, or enter the key there.", style = MaterialTheme.typography.bodyMedium)
        Box(modifier = Modifier.clearAndSetSemantics { contentDescription = "QR code for your authenticator app" }) {
            QrCodeImage(
                content = state.uri,
                modifier = Modifier
                    .size(220.dp)
                    .background(Color.White, Corners.large)
                    .padding(Space.s),
            )
        }
        CopyableText(state.secret.chunked(CODE_GROUP).joinToString(" "))
    }
    Column(modifier = Modifier.padding(horizontal = Space.m, vertical = Space.xs)) {
        OutlineTextField(
            textFieldValue = code,
            onValueChange = { code = it },
            leadingIcon = Icons.Rounded.Password,
            label = "Code from the app",
            isError = false,
            readOnly = model.isBusy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
    }
    ActionButton(model, "Turn on", canSubmit, submit)
    TextButton(
        onClick = model.onClose,
        modifier = Modifier.padding(horizontal = Space.xxs).padding(bottom = Space.xs).keepsFocus(),
    ) { Text("Cancel") }
}

@Composable
private fun ColumnScope.RecoveryCodes(
    model: TwoStepModel,
    state: TwoStepState.RecoveryCodes,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .takesFocus()
            .scrollsWithKeys()
            .padding(horizontal = Space.m, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Text(
            text = "Two-step login is on. Save these recovery codes now because you won't see them again. " +
                "Each one lets you sign in once without your phone.",
            style = MaterialTheme.typography.bodyMedium,
        )
        CopyableText(state.codes.joinToString("\n"))
    }
    ActionButton(model, "I've saved them", isEnabled = true, model.onClose)
}

@Composable
private fun ActionButton(
    model: TwoStepModel,
    text: String,
    isEnabled: Boolean,
    onClick: () -> Unit,
) {
    model.error?.let { SettingsMessage(it, isError = true) }
    PrimaryButton(
        text = text,
        onClick = onClick,
        enabled = isEnabled,
        isLoading = model.isBusy,
        modifier = Modifier.fillMaxWidth().padding(Space.m).keepsFocus(),
    )
}

@Composable
internal fun CopyableText(text: String) {
    val content = @Composable { Text(text, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace) }
    // Nothing can be selected with a remote control, which would only stop here.
    if (LocalKeyFocus.current.isTelevision) content() else SelectionContainer { content() }
}
