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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.UserId
import anystream.models.api.PIN_LENGTH_MAX
import anystream.models.api.PIN_LENGTH_MIN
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
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.BackHandler
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.bottomInset
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.takesFocus

@Composable
fun ProfilesScreen(
    model: ProfilesScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loaded = model as? ProfilesScreenModel.Loaded
    val editor = loaded?.editor
    val addAccount = loaded?.addAccount
    val onShowViewingTime = loaded?.onShowViewingTime
    var wantsToEdit by rememberSaveable { mutableStateOf(false) }
    val isEditing = wantsToEdit && loaded != null && loaded.profiles.any(loaded::canEdit)
    // The focus returns to it.
    var lastEdited by remember { mutableStateOf<UserId?>(null) }
    BackHandler(
        enabled = editor != null || addAccount != null || isEditing,
        onBack = {
            when {
                editor != null -> editor.onClose()
                addAccount != null -> addAccount.onClose()
                else -> wantsToEdit = false
            }
        },
    )
    Box(modifier.fillMaxSize()) {
        if (editor != null) {
            LaunchedEffect(editor.profile?.user?.id) { lastEdited = editor.profile?.user?.id }
            ProfileEditor(editor, onShowViewingTime)
        } else if (addAccount != null) {
            AddAccountScreen(addAccount)
        } else {
            Column {
                ScreenHeader(
                    title = if (isEditing) "Edit profiles" else "Who's watching?",
                    onBackClick = { if (isEditing) wantsToEdit = false else onBackClick() },
                    modifier = Modifier.listWidth(),
                )
                when (model) {
                    ProfilesScreenModel.Loading -> StatusScreen()
                    is ProfilesScreenModel.LoadingFailed -> ErrorState(model.message, model.onRetry)
                    is ProfilesScreenModel.Loaded -> ProfileList(model, isEditing, lastEdited, onEditingChange = { wantsToEdit = it })
                }
            }
        }
        if (loaded != null) {
            MessageBar(loaded.message, loaded.onMessageShown, Modifier.align(Alignment.BottomCenter).bottomInset())
            loaded.pinPrompt?.let {
                PinDialog(it, isLocked = loaded.isSwitching, title = "PIN for ${it.profile.user.displayName}", action = "Switch")
            }
            loaded.ownPin?.let {
                PinDialog(it, isLocked = loaded.isSwitching, title = "Set a PIN for yourself", action = "Continue", isNew = true)
            }
            loaded.viewingTime?.let { ViewingTimeDialog(it) }
        }
    }
}

@Composable
private fun ProfileList(
    model: ProfilesScreenModel.Loaded,
    isEditing: Boolean,
    lastEdited: UserId?,
    onEditingChange: (Boolean) -> Unit,
) {
    var isAdding by remember { mutableStateOf(false) }
    val profiles = if (isEditing) model.profiles.filter(model::canEdit) else model.profiles
    val firstId = listOf(lastEdited.takeIf { isEditing }, model.currentUserId)
        .firstOrNull { id -> id != null && profiles.any { it.user.id == id } }
        ?: profiles
            .firstOrNull()
            ?.user
            ?.id
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .listWidth()
            .padding(horizontal = Space.m, vertical = Space.l)
            .bottomInset(),
        verticalArrangement = Arrangement.spacedBy(Space.l),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().then(if (isEditing) Modifier else Modifier.selectableGroup()),
            horizontalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            profiles.forEach { profile ->
                key(profile.user.id.value) {
                    ProfileTile(
                        profile = profile,
                        isCurrent = profile.user.id == model.currentUserId,
                        isEditing = isEditing,
                        onClick = { if (isEditing) model.onEdit(profile) else model.onSelect(profile) },
                        modifier = Modifier.keepsFocus(isFirst = profile.user.id == firstId),
                    )
                }
            }
            if (model.canAdd && (isEditing || model.profiles.size == 1)) AddTile { isAdding = true }
        }
        if (model.profiles.any(model::canEdit)) {
            TextButton(onClick = { onEditingChange(!isEditing) }, modifier = Modifier.keepsFocus()) {
                Text(if (isEditing) "Done" else "Edit profiles")
            }
        }
    }
    if (isAdding) AddProfileDialog(model.onAdd, model.onAddAccount, onDismiss = { isAdding = false })
}

@Composable
private fun ProfileTile(
    profile: Profile,
    isCurrent: Boolean,
    isEditing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = modifier.tileShape()
    Tile(
        name = profile.user.displayName,
        details = if (profile.hasPin) "Needs a PIN" else null,
        modifier = if (isEditing) {
            shape.clickable(onClickLabel = "Edit", role = Role.Button, onClick = onClick)
        } else {
            shape.selectable(selected = isCurrent, role = Role.RadioButton, onClick = onClick)
        },
    ) {
        val ringColor = if (isCurrent && !isEditing) MaterialTheme.colorScheme.onBackground else Color.Transparent
        Avatar(profile.user, size = 80.dp, modifier = Modifier.border(2.dp, ringColor, Corners.full).padding(Space.xxs))
        if (isEditing) {
            Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = null,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
                    .padding(6.dp)
                    .size(16.dp),
            )
        }
    }
}

@Composable
private fun AddTile(onClick: () -> Unit) {
    Tile(
        name = "Add profile",
        details = null,
        modifier = Modifier.keepsFocus().tileShape().clickable(role = Role.Button, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .padding(Space.xxs)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Add, contentDescription = null) }
    }
}

private fun Modifier.tileShape(): Modifier = width(112.dp).clip(Corners.medium)

@Composable
private fun Tile(
    name: String,
    details: String?,
    modifier: Modifier = Modifier,
    picture: @Composable BoxScope.() -> Unit,
) {
    Column(
        modifier = modifier.padding(Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xxs),
    ) {
        Box(content = picture)
        Text(
            text = name,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (details != null) {
            Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** @param isNew keeps the PIN after an error, which isn't about the PIN then. */
@Composable
internal fun PinDialog(
    prompt: PinPrompt,
    isLocked: Boolean,
    title: String,
    action: String,
    isNew: Boolean = false,
) {
    var pin by remember { mutableStateOf(TextFieldValue()) }
    val field = remember { FocusRequester() }
    val keyFocus = LocalKeyFocus.current
    LaunchedEffect(prompt.error, isLocked) {
        if (prompt.error == null || isLocked) return@LaunchedEffect
        if (!isNew) pin = TextFieldValue()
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
        title = { Text(title) },
        text = {
            Column {
                prompt.hint?.let { Text(it, Modifier.padding(bottom = Space.m)) }
                OutlineTextField(
                    textFieldValue = pin,
                    onValueChange = { pin = it },
                    leadingIcon = null,
                    label = if (isNew) "$PIN_LENGTH_MIN to $PIN_LENGTH_MAX digits" else "PIN",
                    isError = prompt.error != null,
                    readOnly = isLocked,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { confirm() }),
                    obfuscation = TextObfuscationMode.Hidden,
                    accepts = { text -> text.length <= PIN_LENGTH_MAX && text.all { it in '0'..'9' } },
                    modifier = Modifier.takesFocus().focusRequester(field),
                )
                prompt.error?.let { SettingsMessage(it, isError = true) }
            }
        },
        confirmButton = { TextButton(onClick = ::confirm, enabled = canConfirm) { Text(action) } },
        dismissButton = { TextButton(onClick = prompt.onDismiss) { Text("Cancel") } },
    )
}
