/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.server

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.presentation.server.ServerInvite
import anystream.presentation.server.ServerScreenModel
import anystream.ui.components.Avatar
import anystream.ui.components.DeleteDialog
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.PrimaryButton
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.InfoRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.ToggleRow
import anystream.ui.theme.Space
import anystream.ui.util.keepsFocus
import anystream.ui.util.rememberLinkSharing

private val AGE_LIMITS = listOf<Pair<Int?, String>>(null to "None", 0 to "For all ages") +
    listOf(6, 10, 12, 14, 16, 18).map { it to "Up to age $it" }

@Composable
internal fun UserRows(model: ServerScreenModel.Users) {
    val users = model.users
    if (users != null) {
        SettingsGroup("Invites", description = "Each code creates one account.") {
            model.invites.forEach { invite -> InviteRow(invite, onDelete = { model.onDeleteInvite(invite) }) }
            InviteForm(model)
        }
    }
    SettingsGroup("Users") {
        if (users == null && !model.hasFailed) LoadingRows(count = 3)
        users.orEmpty().forEach { user ->
            InfoRow(user.user.displayName, listOf(user.details), leading = { Avatar(user.user, size = 40.dp) })
        }
        if (model.hasFailed) RetryMessage("Couldn't load the users.", model.onRetry, isFirst = users == null)
    }
}

@Composable
private fun InviteForm(model: ServerScreenModel.Users) {
    var isOpen by remember { mutableStateOf(false) }
    ExpandableRow("Invite someone", isExpanded = isOpen, onClick = { isOpen = !isOpen }, isFirst = true)
    if (!isOpen) return
    var maxAge by remember { mutableStateOf<Int?>(null) }
    var allowsUnrated by remember { mutableStateOf(false) }
    var hiddenLibraries by remember { mutableStateOf(emptySet<LibraryId>()) }
    SettingsMessage("They can watch but not change anything. You can add permissions in the web app.")
    ChoiceRow("Age limit", null, AGE_LIMITS, maxAge, isEnabled = true, onSelect = { maxAge = it })
    if (maxAge != null) {
        ToggleRow(
            label = "Show unrated titles",
            description = "Includes all music, audiobooks and books.",
            isChecked = allowsUnrated,
            isEnabled = true,
            onCheckedChange = { allowsUnrated = it },
        )
    }
    model.libraries.forEach { library ->
        ToggleRow(
            label = library.name,
            description = null,
            isChecked = library.id !in hiddenLibraries,
            isEnabled = true,
            onCheckedChange = { isShown -> hiddenLibraries = if (isShown) hiddenLibraries - library.id else hiddenLibraries + library.id },
        )
    }
    PrimaryButton(
        text = "Create invite",
        onClick = {
            isOpen = false
            model.onCreateInvite(contentAccess(model.libraries, hiddenLibraries, maxAge, allowsUnrated))
        },
        enabled = model.libraries.isEmpty() || hiddenLibraries.size < model.libraries.size,
        isLoading = model.isBusy,
        modifier = Modifier.fillMaxWidth().padding(Space.m).keepsFocus(),
    )
}

/** Without a hidden library the user also sees those that are added later. */
internal fun contentAccess(
    libraries: List<Library>,
    hidden: Set<LibraryId>,
    maxAge: Int?,
    allowsUnrated: Boolean,
): ContentAccess =
    ContentAccess(
        libraryIds = if (hidden.isEmpty()) null else libraries.map { it.id }.toSet() - hidden,
        maxAge = maxAge,
        allowsUnrated = maxAge != null && allowsUnrated,
    )

@Composable
private fun InviteRow(
    invite: ServerInvite,
    onDelete: () -> Unit,
) {
    val sharing = rememberLinkSharing()
    var isDeleting by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    InfoRow(title = invite.code, details = listOfNotNull(invite.details, message)) {
        OverflowMenu(
            groups = listOf(
                MenuGroup(
                    sharing?.let {
                        MenuAction("Share invite", Icons.Rounded.Share) {
                            message = try {
                                it.share("Join my AnyStream server", invite.url)
                                it.confirmation
                            } catch (_: Exception) {
                                "Couldn't share the invite. Try again."
                            }
                        }
                    },
                ),
                MenuGroup(MenuAction("Delete invite", Icons.Rounded.Delete, isDestructive = true) { isDeleting = true }),
            ),
            label = "More options for this invite",
            isFilled = false,
        )
    }
    if (isDeleting) {
        DeleteDialog(
            name = "invite",
            text = "This code will stop working.",
            onDelete = onDelete,
            onDismiss = { isDeleting = false },
        )
    }
}
