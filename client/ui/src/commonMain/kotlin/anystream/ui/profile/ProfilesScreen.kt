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

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.PIN_LENGTH_MAX
import anystream.models.api.Profile
import anystream.models.api.isValidPin
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.ui.components.Avatar
import anystream.ui.components.ErrorState
import anystream.ui.components.MessageBar
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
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
            ScreenHeader("Who's watching?", onBackClick, Modifier.listWidth())
            when (model) {
                ProfilesScreenModel.Loading -> StatusScreen()
                is ProfilesScreenModel.LoadingFailed -> ErrorState(model.message, model.onRetry)
                is ProfilesScreenModel.Loaded -> ProfileList(model)
            }
        }
        if (model is ProfilesScreenModel.Loaded) {
            MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter))
            model.pinPrompt?.let { PinDialog(it, isLocked = model.isSwitching) }
            model.viewingTime?.let { ViewingTimeDialog(it) }
        }
    }
}

@Composable
private fun ProfileList(model: ProfilesScreenModel.Loaded) {
    val hasCurrent = model.profiles.any { it.user.id == model.currentUserId }
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).listWidth().padding(horizontal = Space.m, vertical = Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            model.profiles.forEachIndexed { index, profile ->
                val isCurrent = profile.user.id == model.currentUserId
                ProfileTile(
                    profile = profile,
                    isCurrent = isCurrent,
                    onClick = { model.onSelect(profile) },
                    modifier = Modifier.keepsFocus(isFirst = isCurrent || (!hasCurrent && index == 0)),
                )
            }
        }
        model.onShowViewingTime?.let { onShow ->
            SettingsGroup("Viewing time", description = "How long and when the profiles can watch, and more time for today.") {
                model.profiles.filter { it.user.isManaged }.forEach { profile ->
                    NavigationRow(profile.user.displayName, onClick = { onShow(profile) })
                }
            }
        }
        if (model.canManage) {
            Text(
                text = "Add and change profiles in the settings of the web app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ProfileTile(
    profile: Profile,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(112.dp)
            .clip(Corners.medium)
            .selectable(selected = isCurrent, role = Role.RadioButton, onClick = onClick)
            .padding(Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xxs),
    ) {
        val ringColor = if (isCurrent) MaterialTheme.colorScheme.onBackground else Color.Transparent
        Avatar(profile.user, size = 80.dp, modifier = Modifier.border(2.dp, ringColor, Corners.full).padding(Space.xxs))
        Text(
            text = profile.user.displayName,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (profile.hasPin) {
            Text("Needs a PIN", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
                prompt.error?.let { SettingsMessage(it, isError = true) }
            }
        },
        confirmButton = { TextButton(onClick = ::confirm, enabled = canConfirm) { Text("Switch") } },
        dismissButton = { TextButton(onClick = prompt.onDismiss) { Text("Cancel") } },
    )
}
