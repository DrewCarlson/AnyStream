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
package anystream.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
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
import anystream.ui.components.ScreenHeader
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_lock
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.SettingsHeading
import anystream.ui.settings.ToggleRow
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.scrollsWithKeys
import kotlin.time.Clock

@Composable
internal fun AccountScreen(
    model: AccountScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize().imePadding()) {
        ScreenHeader(title = "Account", onBackClick = onBackClick, modifier = Modifier.listWidth())
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .listWidth()
                .padding(bottom = 24.dp),
        ) {
            SettingsHeading("Signed in devices")
            DeviceList(model)
            if (!model.apiKeys.isNullOrEmpty() || model.hasFailedToRevoke) {
                SettingsHeading("API keys", Modifier.padding(top = 16.dp))
                ApiKeyList(model)
            }
            if (model.hasPassword) {
                SettingsHeading("Change password", Modifier.padding(top = 16.dp))
                PasswordForm(model)
            }
            TwoStepSection(model.twoStep)
        }
    }
}

@Composable
private fun ColumnScope.DeviceList(model: AccountScreenModel) {
    val devices = model.devices
    if (devices == null && !model.hasFailedToLoad) Message("Loading…")
    devices.orEmpty().forEachIndexed { index, device ->
        AccessRow(
            title = device.title,
            details = device.details(Clock.System.now()),
            action = "Sign out",
            onRemove = if (device.isCurrent) null else ({ model.onSignOutDevice(device) }),
            isFirst = index == 0,
        )
    }
    if (model.hasFailedToLoad) {
        Message("Couldn't load your devices.", isError = true)
        TextButton(
            onClick = model.onRetry,
            modifier = Modifier.padding(horizontal = 4.dp).keepsFocus(isFirst = devices == null),
        ) { Text("Retry") }
    }
    if (model.hasFailedToSignOut) Message("The device could not be signed out.", isError = true)
    if (devices.orEmpty().any { !it.isCurrent }) {
        TextButton(onClick = model.onSignOutOthers, modifier = Modifier.padding(horizontal = 4.dp).keepsFocus()) {
            Text("Sign out all other devices")
        }
    }
}

/** Keys are created in the browser, where they are easy to copy. */
@Composable
private fun ColumnScope.ApiKeyList(model: AccountScreenModel) {
    model.apiKeys.orEmpty().forEach { key ->
        AccessRow(key.name, key.details(Clock.System.now()), "Revoke", onRemove = { model.onRevokeApiKey(key) })
    }
    if (model.hasFailedToRevoke) Message("The key could not be revoked.", isError = true)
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
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f).scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {}) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = details,
                style = MaterialTheme.typography.bodyMedium,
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
private fun ColumnScope.PasswordForm(model: AccountScreenModel) {
    var currentPassword by remember { mutableStateOf(TextFieldValue()) }
    var newPassword by remember { mutableStateOf(TextFieldValue()) }
    var isVisible by remember { mutableStateOf(false) }
    val result = model.passwordResult
    LaunchedEffect(result) {
        if (result?.isChanged == true) {
            currentPassword = TextFieldValue()
            newPassword = TextFieldValue()
        }
    }
    val canSubmit = currentPassword.text.isNotEmpty() && newPassword.text.isNotEmpty()
    val keyFocus = LocalKeyFocus.current
    val lastOption = remember { FocusRequester() }
    val submit = {
        if (canSubmit) {
            // The result is shown above the button, which is disabled once the fields are empty.
            if (keyFocus.isShown) lastOption.requestFocus()
            model.onChangePassword(currentPassword.text, newPassword.text)
        }
    }

    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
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
        description = "Check what you typed before you save it",
        isChecked = isVisible,
        isEnabled = true,
        onCheckedChange = { isVisible = it },
        modifier = Modifier.focusRequester(lastOption),
    )
    if (result != null) Message(result.message, isError = !result.isChanged)
    PrimaryButton(
        text = "Change password",
        onClick = submit,
        enabled = canSubmit,
        isLoading = model.isChangingPassword,
        modifier = Modifier.fillMaxWidth().padding(16.dp).keepsFocus(),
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
        leadingIcon = Res.drawable.ic_lock,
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

@Composable
internal fun Message(
    text: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
