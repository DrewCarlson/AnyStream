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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.PIN_LENGTH_MAX
import anystream.models.api.Profile
import anystream.models.api.isValidPin
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.ui.components.Avatar
import anystream.ui.components.MessageBar
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.login.OutlineTextField
import anystream.ui.media.SecondaryTextColor
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.takesFocus

@Composable
fun ProfilesScreen(
    model: ProfilesScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        Column {
            ScreenHeader("Switch profile", onBackClick, Modifier.listWidth())
            when (model) {
                ProfilesScreenModel.Loading -> StatusScreen()
                is ProfilesScreenModel.LoadingFailed -> StatusScreen(message = model.message, onRetry = model.onRetry)
                is ProfilesScreenModel.Loaded -> ProfileList(model)
            }
        }
        if (model is ProfilesScreenModel.Loaded) {
            MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter))
            model.pinPrompt?.let { PinDialog(it, isLocked = model.isSwitching) }
        }
    }
}

@Composable
private fun ProfileList(model: ProfilesScreenModel.Loaded) {
    val hasCurrent = model.profiles.any { it.user.id == model.currentUserId }
    Column(Modifier.verticalScroll(rememberScrollState()).listWidth().padding(bottom = 24.dp)) {
        Column(Modifier.selectableGroup()) {
            model.profiles.forEachIndexed { index, profile ->
                val isCurrent = profile.user.id == model.currentUserId
                ProfileRow(
                    profile = profile,
                    isCurrent = isCurrent,
                    onClick = { model.onSelect(profile) },
                    modifier = Modifier.keepsFocus(isFirst = isCurrent || (!hasCurrent && index == 0)),
                )
            }
        }
        if (model.canManage) {
            Text(
                text = "Add and change profiles in the web app, in Settings under Account & users.",
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryTextColor,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Composable
private fun ProfileRow(
    profile: Profile,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(selected = isCurrent, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(profile.user, size = 40.dp)
        Column(Modifier.weight(1f)) {
            Text(
                text = profile.user.displayName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (profile.hasPin) Text("Needs a PIN", style = MaterialTheme.typography.bodyMedium, color = SecondaryTextColor)
        }
        if (isCurrent) Icon(Icons.Default.Check, contentDescription = null)
    }
}

@Composable
private fun PinDialog(
    prompt: PinPrompt,
    isLocked: Boolean,
) {
    var pin by remember { mutableStateOf(TextFieldValue()) }
    val field = remember { FocusRequester() }
    val keyFocus = LocalKeyFocus.current
    LaunchedEffect(prompt.error, isLocked) {
        if (prompt.error == null || isLocked) return@LaunchedEffect
        pin = TextFieldValue()
        // The button that had the focus is disabled now.
        if (keyFocus.isShown) field.requestFocus()
    }
    val canConfirm = isValidPin(pin.text) && !isLocked

    fun confirm() {
        if (canConfirm) prompt.onConfirm(pin.text)
    }
    AlertDialog(
        onDismissRequest = prompt.onDismiss,
        modifier = Modifier.arrowKeys(),
        title = { Text("PIN of ${prompt.profile.user.displayName}") },
        text = {
            Column {
                OutlineTextField(
                    textFieldValue = pin,
                    onValueChange = { value -> if (value.text.length <= PIN_LENGTH_MAX && value.text.all { it in '0'..'9' }) pin = value },
                    leadingIcon = null,
                    label = "PIN",
                    isError = prompt.error != null,
                    readOnly = isLocked,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { confirm() }),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.takesFocus().focusRequester(field),
                )
                prompt.error?.let { Message(it, isError = true) }
            }
        },
        confirmButton = { TextButton(onClick = ::confirm, enabled = canConfirm) { Text("Switch") } },
        dismissButton = { TextButton(onClick = prompt.onDismiss) { Text("Cancel") } },
    )
}
