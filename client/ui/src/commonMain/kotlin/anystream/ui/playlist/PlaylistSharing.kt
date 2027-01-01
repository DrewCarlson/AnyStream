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
package anystream.ui.playlist

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import anystream.models.USERNAME_LENGTH_MAX
import anystream.presentation.playlist.PlaylistPeopleModel
import anystream.presentation.playlist.playlistRightOptions
import anystream.ui.components.BottomSheet
import anystream.ui.components.MenuRow
import anystream.ui.components.SheetTitle
import anystream.ui.settings.ChoiceRow
import anystream.ui.theme.Space
import anystream.ui.util.takesFocus

/** Lets the owner of a playlist choose who else sees and changes it. */
@Composable
internal fun PlaylistPeople(model: PlaylistPeopleModel) {
    var isInviting by rememberSaveable { mutableStateOf(false) }
    val people = model.people
    BottomSheet(model.onDismiss) {
        SheetTitle("Share playlist", "People only see titles they have access to.")
        model.message?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = Space.l, vertical = Space.xs)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        when {
            people != null -> {
                people.forEachIndexed { index, person ->
                    key(person.id.value) {
                        ChoiceRow(
                            label = person.name,
                            description = null,
                            options = playlistRightOptions,
                            selected = person.right,
                            isEnabled = true,
                            onSelect = { model.onSetRight(person.id, it) },
                            modifier = Modifier.takesFocus(index == 0).padding(horizontal = Space.xs),
                        )
                    }
                }
                if (model.canInvite) {
                    MenuRow(
                        label = "Share with another user",
                        icon = Icons.Rounded.PersonAdd,
                        onClick = { isInviting = true },
                        modifier = Modifier.takesFocus(people.isEmpty()),
                    )
                } else if (people.isEmpty()) {
                    Text("There's no one to share it with yet.", Modifier.padding(horizontal = Space.l, vertical = Space.s))
                }
            }

            model.message == null -> {
                CircularProgressIndicator(
                    Modifier
                        .padding(Space.m)
                        .align(Alignment.CenterHorizontally)
                        .semantics { contentDescription = "Loading" },
                )
            }
        }
    }
    if (isInviting) {
        PlaylistNameDialog(
            title = "Share with another user",
            confirmLabel = "Share",
            onConfirm = model.onInvite,
            onDismiss = { isInviting = false },
            label = "Username",
            maxLength = USERNAME_LENGTH_MAX,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
        )
    }
}
