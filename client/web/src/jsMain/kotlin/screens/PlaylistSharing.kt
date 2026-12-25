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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.media.MediaLoading
import anystream.components.menuItem
import anystream.models.USERNAME_LENGTH_MAX
import anystream.presentation.home.HomePin
import anystream.presentation.playlist.PlaylistPeopleModel
import anystream.presentation.playlist.PlaylistSharingModel
import anystream.presentation.playlist.playlistRightOptions
import anystream.screens.settings.sections.SelectRow
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput

/** What can be done with a playlist besides playing it, which depends on whose it is. */
internal fun PlaylistSharingModel.menuItems(
    homePin: HomePin? = null,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onLeave: () -> Unit,
): List<List<ContextMenuItem>> =
    if (isOwn) {
        listOf(
            listOfNotNull(
                ContextMenuItem.action("Rename", icon = "bi-pencil", onClick = onRename),
                ContextMenuItem.action("Share", icon = "bi-person-plus", onClick = onShare),
                homePin?.menuItem(),
            ),
            listOf(ContextMenuItem.action("Delete playlist", icon = "bi-trash", danger = true, onClick = onDelete)),
        )
    } else {
        listOf(
            listOfNotNull(homePin?.menuItem()),
            listOf(ContextMenuItem.action("Leave playlist", icon = "bi-box-arrow-right", danger = true, onClick = onLeave)),
        )
    }

@Composable
internal fun LeavePlaylistDialog(
    name: String,
    onLeave: () -> Unit,
    onClose: () -> Unit,
) {
    Dialog("Leave $name?", onClose) {
        P { Text("You can only rejoin if the owner shares it with you again.") }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                classes("as-btn-primary")
                onClick {
                    onClose()
                    onLeave()
                }
            }) { Text("Leave") }
        }
    }
}

/** Lets the owner of a playlist choose who else sees and changes it. */
@Composable
internal fun PlaylistPeopleDialog(model: PlaylistPeopleModel) {
    val people = model.people
    Dialog("Share playlist", model.onDismiss) {
        P { Text("People only see titles they have access to.") }
        model.message?.let { DialogError(it) }
        if (people != null) {
            people.forEach { person ->
                // After a failure the browser would still show what was chosen.
                key(person.id, model.message) {
                    SelectRow(
                        label = person.name,
                        description = null,
                        options = playlistRightOptions,
                        selected = person.right,
                        isEnabled = true,
                        onSelect = { model.onSetRight(person.id, it) },
                    )
                }
            }
            if (model.canInvite) {
                InviteForm(model.onInvite)
            } else if (people.isEmpty()) {
                P { Text("There's no one to share it with yet.") }
            }
        } else if (model.message == null) {
            MediaLoading("Loading")
        }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { model.onDismiss() }
            }) { Text("Close") }
        }
    }
}

@Composable
private fun InviteForm(onInvite: (username: String) -> Unit) {
    var username by remember { mutableStateOf("") }
    Form(attrs = {
        classes("mt-3")
        addEventListener("submit") {
            it.preventDefault()
            if (username.isNotBlank()) {
                onInvite(username.trim())
                username = ""
            }
        }
    }) {
        Label(null, { classes("as-dialog-field") }) {
            Text("Username of another person")
            Div({ classes("d-flex", "gap-2") }) {
                TextInput(username) {
                    classes("form-control")
                    maxLength(USERNAME_LENGTH_MAX)
                    attr("autocomplete", "off")
                    attr("autocapitalize", "none")
                    onInput { username = it.value }
                }
                Button({
                    classes("as-btn-secondary")
                    type(ButtonType.Submit)
                    if (username.isBlank()) disabled()
                }) { Text("Share") }
            }
        }
    }
}
