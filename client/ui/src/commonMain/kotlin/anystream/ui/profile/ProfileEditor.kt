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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.PROFILE_NAME_LENGTH_MAX
import anystream.models.api.Profile
import anystream.presentation.profile.ProfileEditorModel
import anystream.presentation.profile.REMOVE_ACCOUNT_TEXT
import anystream.presentation.profile.maxAgeOptions
import anystream.ui.components.Avatar
import anystream.ui.components.DeleteDialog
import anystream.ui.components.PrimaryButton
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.ActionRow
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.SettingsScreen
import anystream.ui.settings.ToggleRow
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus

private const val PIN_DESCRIPTION = "Required to switch to this profile."

/** @param onShowViewingTime null for users who manage no profiles. */
@Composable
internal fun ProfileEditor(
    model: ProfileEditorModel,
    onShowViewingTime: ((Profile) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val profile = model.profile
    val draft = model.draft
    val title = if (profile == null) "New profile" else "Edit ${profile.user.displayName}"
    SettingsScreen(title, model.onClose, modifier.imePadding()) {
        if (profile != null && !model.canChange) {
            SettingsMessage("${profile.user.displayName} has their own account, so only they can change it.")
            AccountActions(model, profile)
            return@SettingsScreen
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.xs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            Avatar(UserPublic(UserId(""), "", draft.name, draft.avatarColor), size = 80.dp)
            NameField(draft.name, isLocked = model.isBusy) { name -> model.onDraftChange { it.copy(name = name) } }
        }
        SettingsGroup("Color") {
            ColorChoice(draft.avatarColor) { avatarColor -> if (!model.isBusy) model.onDraftChange { it.copy(avatarColor = avatarColor) } }
        }
        if (model.isManaged) {
            SettingsGroup("What the profile can see", description = "A profile never sees more than you do.") {
                AccessRows(
                    draft.limits,
                    model.libraries,
                    isEnabled = !model.isBusy,
                ) { limits -> model.onDraftChange { it.copy(limits = limits) } }
            }
        }
        model.error?.let { SettingsMessage(it, Modifier.padding(top = Space.xs), isError = true) }
        PrimaryButton(
            text = if (profile == null) "Add" else "Save",
            onClick = model.onSave,
            enabled = model.canSave || model.isBusy,
            isLoading = model.isBusy,
            modifier = Modifier.fillMaxWidth().padding(Space.m).keepsFocus(),
        )
        if (profile != null) ProfileActions(model, profile, onShowViewingTime)
    }
    model.newPin?.let {
        PinDialog(
            prompt = it,
            isLocked = model.isBusy,
            title = "New PIN for ${it.profile.user.displayName}",
            action = "Save",
            isNew = true,
        )
    }
}

@Composable
private fun NameField(
    name: String,
    isLocked: Boolean,
    onChange: (String) -> Unit,
) {
    var value by remember { mutableStateOf(TextFieldValue(name, TextRange(name.length))) }
    OutlineTextField(
        textFieldValue = value,
        onValueChange = {
            // A name from elsewhere can be longer, but only get shorter here.
            if (it.text.length <= maxOf(PROFILE_NAME_LENGTH_MAX, value.text.length)) {
                val isChanged = it.text != value.text
                value = it
                if (isChanged) onChange(it.text)
            }
        },
        leadingIcon = null,
        label = "Name",
        isError = false,
        readOnly = isLocked,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        isFirst = true,
    )
}

@Composable
private fun ColorChoice(
    selected: AvatarColor?,
    onChange: (AvatarColor?) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(Space.xs).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
        verticalArrangement = Arrangement.spacedBy(Space.xxs),
    ) {
        (listOf(null) + AvatarColor.entries).forEach { color ->
            key(color) {
                val isSelected = color == selected
                Box(
                    modifier = Modifier
                        .keepsFocus()
                        .size(48.dp)
                        .focusShape(CircleShape)
                        .selectable(selected = isSelected, role = Role.RadioButton) { onChange(color) }
                        .semantics { contentDescription = color?.label ?: "Default" },
                ) {
                    val outline = if (isSelected) MaterialTheme.colorScheme.onBackground else Color.Transparent
                    val fill = color?.let { Color(0xFF000000 or it.rgb.toLong()) } ?: MaterialTheme.colorScheme.surfaceContainerHighest
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .border(2.dp, outline, CircleShape)
                            .padding(6.dp)
                            .background(fill, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun AccessRows(
    access: ContentAccess,
    libraries: List<Library>,
    isEnabled: Boolean,
    onChange: (ContentAccess) -> Unit,
) {
    ChoiceRow("Age limit", null, access.maxAgeOptions, access.maxAge, isEnabled, { onChange(access.copy(maxAge = it)) })
    if (access.maxAge != null) {
        ToggleRow(
            label = "Show unrated titles",
            description = "Includes all music, audiobooks and books.",
            isChecked = access.allowsUnrated,
            isEnabled = isEnabled,
            onCheckedChange = { onChange(access.copy(allowsUnrated = it)) },
        )
    }
    ToggleRow(
        label = "All libraries",
        description = "Includes libraries added later.",
        isChecked = access.libraryIds == null,
        isEnabled = isEnabled,
        onCheckedChange = { isAll -> onChange(access.copy(libraryIds = if (isAll) null else libraries.map { it.id }.toSet())) },
    )
    val ids = access.libraryIds ?: return
    libraries.forEach { library ->
        key(library.id.value) {
            ToggleRow(
                label = library.name,
                description = null,
                isChecked = library.id in ids,
                isEnabled = isEnabled,
                onCheckedChange = { onChange(access.copy(libraryIds = if (it) ids + library.id else ids - library.id)) },
            )
        }
    }
}

/** What is changed at once, without saving the rest. */
@Composable
private fun ProfileActions(
    model: ProfileEditorModel,
    profile: Profile,
    onShowViewingTime: ((Profile) -> Unit)?,
) {
    var isDeleting by remember { mutableStateOf(false) }
    SettingsGroup("PIN", description = if (profile.hasPin) model.pinReason ?: PIN_DESCRIPTION else PIN_DESCRIPTION) {
        PinRows(model, profile)
    }
    if (model.isAdded) AccountActions(model, profile)
    if (!model.isManaged) return
    SettingsGroup(title = null) {
        if (onShowViewingTime != null) {
            NavigationRow(
                label = "Viewing time",
                onClick = { onShowViewingTime(profile) },
                description = "Set daily limits and hours, or add time for today",
            )
        }
        ActionRow("Delete profile", onClick = { if (!model.isBusy) isDeleting = true }, icon = Icons.Rounded.Delete)
    }
    if (isDeleting) {
        DeleteDialog(
            name = profile.user.displayName,
            text = "This also deletes the profile's watch history and lists. This can't be undone.",
            onDelete = model.onDelete,
            onDismiss = { isDeleting = false },
        )
    }
}

/** Ends the membership of an account in the household. */
@Composable
private fun AccountActions(
    model: ProfileEditorModel,
    profile: Profile,
) {
    var isRemoving by remember { mutableStateOf(false) }
    SettingsGroup(title = null) {
        ActionRow(
            label = if (model.isOwn) "Leave household" else "Remove from household",
            onClick = { if (!model.isBusy) isRemoving = true },
        )
    }
    if (isRemoving) {
        DeleteDialog(
            name = if (model.isOwn) "${profile.addedTo}'s household" else profile.user.displayName,
            text = REMOVE_ACCOUNT_TEXT,
            onDelete = model.onRemoveAccount,
            onDismiss = { isRemoving = false },
            verb = if (model.isOwn) "Leave" else "Remove",
        )
    }
}

@Composable
private fun PinRows(
    model: ProfileEditorModel,
    profile: Profile,
) {
    ActionRow(if (profile.hasPin) "Change PIN" else "Set PIN", onClick = model.onChangePin)
    if (profile.hasPin && model.pinReason == null) ActionRow("Remove PIN", onClick = model.onRemovePin)
}
