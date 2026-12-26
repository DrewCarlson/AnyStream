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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import anystream.models.api.PIN_LENGTH_MAX
import anystream.models.api.PIN_LENGTH_MIN
import anystream.presentation.profile.AddAccountModel
import anystream.ui.components.PrimaryButton
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.SettingsRow
import anystream.ui.settings.SettingsScreen
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.takesFocus

/** Asks who the new profile is for. */
@Composable
internal fun AddProfileDialog(
    onAdd: () -> Unit,
    onAddAccount: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.arrowKeys(),
        title = { Text("Add profile") },
        text = {
            Column {
                SettingsRow(
                    label = "New profile",
                    description = "Has no password. You choose what it can see.",
                    isEnabled = true,
                    modifier = Modifier.takesFocus().focusShape(Corners.medium).clickable(role = Role.Button) {
                        onDismiss()
                        onAdd()
                    },
                ) {}
                SettingsRow(
                    label = "Add existing account",
                    description = "Keeps its own password and history. Can only watch on your devices.",
                    isEnabled = true,
                    modifier = Modifier.focusShape(Corners.medium).clickable(role = Role.Button) {
                        onDismiss()
                        onAddAccount()
                    },
                ) {}
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun AddAccountScreen(
    model: AddAccountModel,
    modifier: Modifier = Modifier,
) {
    val draft = model.draft
    SettingsScreen("Add existing account", model.onClose, modifier.imePadding()) {
        SettingsMessage("The other person signs in here once to agree.")
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.xs),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            AccountField(
                label = "Username",
                value = draft.username,
                model = model,
                keyboardType = KeyboardType.Text,
                isFirst = true,
                onChange = { username -> model.onDraftChange { it.copy(username = username) } },
            )
            AccountField(
                label = "Password",
                value = draft.password,
                model = model,
                keyboardType = KeyboardType.Password,
                obfuscation = TextObfuscationMode.Hidden,
                onChange = { password -> model.onDraftChange { it.copy(password = password) } },
            )
            if (model.needsPin) {
                SettingsMessage("Choose a PIN that others in the household need to switch to this account.")
                AccountField(
                    label = "New PIN with $PIN_LENGTH_MIN to $PIN_LENGTH_MAX digits",
                    value = draft.pin,
                    model = model,
                    keyboardType = KeyboardType.NumberPassword,
                    obfuscation = TextObfuscationMode.Hidden,
                    accepts = { text -> text.length <= PIN_LENGTH_MAX && text.all { it in '0'..'9' } },
                    modifier = Modifier.takesFocus(),
                    onChange = { pin -> model.onDraftChange { it.copy(pin = pin) } },
                )
            }
            if (model.needsCode) {
                SettingsMessage("Enter the code from the authenticator app, or a recovery code.")
                AccountField(
                    label = "Code",
                    value = draft.code,
                    model = model,
                    // Recovery codes have letters, too.
                    keyboardType = KeyboardType.Text,
                    modifier = Modifier.takesFocus(),
                    onChange = { code -> model.onDraftChange { it.copy(code = code) } },
                )
            }
        }
        model.error?.let { SettingsMessage(it, isError = true) }
        PrimaryButton(
            text = "Add",
            onClick = model.onAdd,
            enabled = model.canAdd || model.isBusy,
            isLoading = model.isBusy,
            modifier = Modifier.fillMaxWidth().padding(Space.m).keepsFocus(),
        )
    }
}

@Composable
private fun AccountField(
    label: String,
    value: String,
    model: AddAccountModel,
    keyboardType: KeyboardType,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    obfuscation: TextObfuscationMode? = null,
    accepts: (String) -> Boolean = { true },
    isFirst: Boolean = false,
) {
    var fieldValue by remember { mutableStateOf(TextFieldValue(value)) }
    OutlineTextField(
        textFieldValue = fieldValue,
        onValueChange = {
            val isChanged = it.text != fieldValue.text
            fieldValue = it
            if (isChanged) onChange(it.text)
        },
        leadingIcon = null,
        label = label,
        isError = false,
        readOnly = model.isBusy,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = keyboardType,
            imeAction = if (model.canAdd) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(onDone = { model.onAdd() }),
        obfuscation = obfuscation,
        accepts = accepts,
        isFirst = isFirst,
        modifier = modifier,
    )
}
