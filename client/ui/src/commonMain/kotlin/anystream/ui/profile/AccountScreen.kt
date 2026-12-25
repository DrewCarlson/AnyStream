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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.details
import anystream.presentation.account.title
import anystream.ui.components.PrimaryButton
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.ActionRow
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.SettingsScreen
import anystream.ui.settings.ToggleRow
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsWithKeys
import kotlin.time.Clock

@Composable
internal fun AccountScreen(
    model: AccountScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScreen("Account", onBackClick, modifier.imePadding()) {
        if (model.hasPassword || model.twoStep.state != null) {
            SettingsGroup("Signing in") {
                if (model.hasPassword) PasswordRows(model)
                TwoStepRows(model.twoStep)
            }
        }
        SettingsGroup("Your devices") { DeviceRows(model) }
        ScrobblingGroup(model.scrobbling)
        if (!model.apiKeys.isNullOrEmpty() || model.hasFailedToRevoke) {
            SettingsGroup("API keys", description = "Other programs use your account with them. Create new ones in the web app.") {
                ApiKeyRows(model)
            }
        }
    }
}

@Composable
private fun ColumnScope.DeviceRows(model: AccountScreenModel) {
    val devices = model.devices
    if (devices == null && !model.hasFailedToLoad) LoadingRows(count = 2)
    devices.orEmpty().forEachIndexed { index, device ->
        AccessRow(
            title = device.title,
            details = device.details(Clock.System.now()),
            action = "Sign out",
            onRemove = if (device.isCurrent) null else ({ model.onSignOutDevice(device) }),
            isFirst = index == 0 && !model.hasPassword,
        )
    }
    if (model.hasFailedToLoad) {
        RetryMessage("Couldn't load your devices.", model.onRetry, isFirst = devices == null && !model.hasPassword)
    }
    if (model.hasFailedToSignOut) SettingsMessage("Couldn't sign out the device. Try again.", isError = true)
    if (devices.orEmpty().any { !it.isCurrent }) ActionRow("Sign out all other devices", model.onSignOutOthers)
}

@Composable
private fun ColumnScope.ApiKeyRows(model: AccountScreenModel) {
    model.apiKeys.orEmpty().forEach { key ->
        AccessRow(key.name, key.details(Clock.System.now()), "Revoke", onRemove = { model.onRevokeApiKey(key) })
    }
    if (model.hasFailedToRevoke) SettingsMessage("Couldn't revoke the key. Try again.", isError = true)
}

/** Something with access to the account, which the user can end unless [onRemove] is null. */
@Composable
private fun AccessRow(
    title: String,
    details: String,
    action: String,
    onRemove: (() -> Unit)?,
    isFirst: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = Space.m, end = Space.xxs, top = Space.xs, bottom = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Column(modifier = Modifier.weight(1f).scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {}) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onRemove != null) {
            TextButton(
                onClick = onRemove,
                modifier = Modifier.semantics { contentDescription = "$action $title" },
            ) { Text(action) }
        }
    }
}

@Composable
private fun ColumnScope.PasswordRows(model: AccountScreenModel) {
    var isOpen by remember { mutableStateOf(false) }
    val row = remember { FocusRequester() }
    val keyFocus = LocalKeyFocus.current
    val result = model.passwordResult
    LaunchedEffect(result) {
        if (result?.isChanged != true || !isOpen) return@LaunchedEffect
        // The form with the focus disappears.
        if (keyFocus.isShown) row.requestFocus()
        isOpen = false
    }
    ExpandableRow(
        label = "Change password",
        isExpanded = isOpen,
        onClick = { isOpen = !isOpen },
        modifier = Modifier.focusRequester(row),
        isFirst = true,
    )
    if (isOpen) {
        PasswordForm(model)
    } else if (result?.isChanged == true) {
        SettingsMessage(result.message)
    }
}

@Composable
private fun ColumnScope.PasswordForm(model: AccountScreenModel) {
    var currentPassword by remember { mutableStateOf(TextFieldValue()) }
    var newPassword by remember { mutableStateOf(TextFieldValue()) }
    var isVisible by remember { mutableStateOf(false) }
    val canSubmit = currentPassword.text.isNotEmpty() && newPassword.text.isNotEmpty()
    val keyFocus = LocalKeyFocus.current
    val lastOption = remember { FocusRequester() }
    val submit = {
        if (canSubmit) {
            // The result is shown above the button.
            if (keyFocus.isShown) lastOption.requestFocus()
            model.onChangePassword(currentPassword.text, newPassword.text)
        }
    }

    Column(
        modifier = Modifier.padding(horizontal = Space.m, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        PasswordField("Current password", currentPassword, ContentType.Password, isVisible, model.isChangingPassword) {
            currentPassword = it
        }
        PasswordField("New password", newPassword, ContentType.NewPassword, isVisible, model.isChangingPassword, onDone = submit) {
            newPassword = it
        }
    }
    ToggleRow(
        label = "Show passwords",
        description = null,
        isChecked = isVisible,
        isEnabled = true,
        onCheckedChange = { isVisible = it },
        modifier = Modifier.focusRequester(lastOption),
    )
    model.passwordResult?.takeUnless { it.isChanged }?.let { SettingsMessage(it.message, isError = true) }
    PrimaryButton(
        text = "Save password",
        onClick = submit,
        enabled = canSubmit,
        isLoading = model.isChangingPassword,
        modifier = Modifier.fillMaxWidth().padding(Space.m).keepsFocus(),
    )
}

@Composable
internal fun PasswordField(
    label: String,
    value: TextFieldValue,
    autofill: ContentType,
    isVisible: Boolean,
    isLocked: Boolean,
    onDone: (() -> Unit)? = null,
    onValueChange: (TextFieldValue) -> Unit,
) {
    OutlineTextField(
        textFieldValue = value,
        onValueChange = onValueChange,
        leadingIcon = Icons.Rounded.Lock,
        label = label,
        isError = false,
        readOnly = isLocked,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        visualTransformation = if (isVisible) VisualTransformation.None else PasswordVisualTransformation(),
        modifier = Modifier.semantics { contentType = autofill },
    )
}
