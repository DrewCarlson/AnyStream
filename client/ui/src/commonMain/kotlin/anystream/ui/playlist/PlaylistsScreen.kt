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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.UserListId
import anystream.models.api.Playlist
import anystream.models.api.PlaylistBody
import anystream.presentation.playlist.PlaylistPickerModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.ui.components.BottomSheet
import anystream.ui.components.MessageBar
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.login.OutlineTextField
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.contentWidth
import anystream.ui.util.arrowKeys
import anystream.ui.util.keepsFocus
import anystream.ui.util.takesFocus

@Composable
fun PlaylistsScreen(
    model: PlaylistsScreenModel,
    onPlaylistClick: (UserListId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Playlists",
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.contentWidth()) {
            ScreenHeader(title, onBackClick)
            when (model) {
                PlaylistsScreenModel.Loading -> StatusScreen()
                is PlaylistsScreenModel.LoadingFailed -> StatusScreen(message = model.message, onRetry = model.onRetry)
                is PlaylistsScreenModel.Loaded -> PlaylistList(model, onPlaylistClick)
            }
        }
        if (model is PlaylistsScreenModel.Loaded) {
            MessageBar(
                message = model.message,
                onDismiss = model.onMessageShown,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
            )
        }
    }
}

@Composable
private fun PlaylistList(
    model: PlaylistsScreenModel.Loaded,
    onPlaylistClick: (UserListId) -> Unit,
) {
    var isCreating by rememberSaveable { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp + navigationBarHeight())) {
        items(model.playlists, key = { it.id.value }) { playlist ->
            PlaylistRow(
                text = playlist.name,
                onClick = { onPlaylistClick(playlist.id) },
                detail = playlist.sizeText,
                modifier = Modifier.keepsFocus(isFirst = playlist == model.playlists.first()),
            )
        }
        item(key = "new") {
            PlaylistRow(
                text = "New playlist",
                onClick = { isCreating = true },
                icon = Icons.Default.Add,
                modifier = Modifier.keepsFocus(isFirst = model.playlists.isEmpty()),
            )
        }
    }
    if (isCreating) PlaylistNameDialog("New playlist", "Create", model.onCreate, onDismiss = { isCreating = false })
}

/** Lets the user choose a playlist, or name a new one. */
@Composable
internal fun PlaylistPicker(model: PlaylistPickerModel) {
    ListPicker(
        title = "Add to playlist",
        newLabel = "New playlist",
        loadingLabel = "Loading playlists",
        lists = model.playlists,
        failure = model.failure,
        name = Playlist::name,
        detail = { it.sizeText },
        onSelect = model.onSelect,
        onCreate = model.onCreate,
        onDismiss = model.onDismiss,
    )
}

/** @param lists null until they are loaded. */
@Composable
internal fun <T> ListPicker(
    title: String,
    newLabel: String,
    loadingLabel: String,
    lists: List<T>?,
    failure: String?,
    name: (T) -> String,
    detail: (T) -> String,
    onSelect: (T) -> Unit,
    onCreate: (name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var isCreating by rememberSaveable { mutableStateOf(false) }
    if (isCreating) {
        PlaylistNameDialog(newLabel, "Add", onCreate, onDismiss)
        return
    }
    BottomSheet(onDismiss) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp).semantics { heading() },
        )
        when {
            failure != null -> {
                Text(failure, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                PlaylistRow("Close", onDismiss, Modifier.takesFocus())
            }

            lists == null -> {
                CircularProgressIndicator(
                    Modifier
                        .padding(16.dp)
                        .align(Alignment.CenterHorizontally)
                        .semantics { contentDescription = loadingLabel },
                )
            }

            else -> {
                lists.forEachIndexed { index, list ->
                    PlaylistRow(
                        text = name(list),
                        onClick = { onSelect(list) },
                        detail = detail(list),
                        modifier = Modifier.takesFocus(index == 0),
                    )
                }
                PlaylistRow(newLabel, { isCreating = true }, Modifier.takesFocus(lists.isEmpty()), icon = Icons.Default.Add)
            }
        }
    }
}

private val Playlist.sizeText: String
    get() = if (size == 1) "1 title" else "$size titles"

@Composable
private fun PlaylistRow(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    icon: ImageVector? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null)
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = SecondaryTextColor)
    }
}

@Composable
internal fun PlaylistNameDialog(
    title: String,
    confirmLabel: String,
    onConfirm: (name: String) -> Unit,
    onDismiss: () -> Unit,
    name: String = "",
) {
    var value by remember { mutableStateOf(TextFieldValue(name, TextRange(name.length))) }
    val canConfirm = value.text.isNotBlank()

    fun confirm() {
        if (!canConfirm) return
        onDismiss()
        onConfirm(value.text.trim())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.arrowKeys(),
        title = { Text(title) },
        text = {
            OutlineTextField(
                textFieldValue = value,
                onValueChange = { if (it.text.length <= PlaylistBody.MAX_NAME_LENGTH) value = it },
                leadingIcon = null,
                label = "Name",
                isError = false,
                readOnly = false,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { confirm() }),
                modifier = Modifier.takesFocus(),
            )
        },
        confirmButton = { TextButton(onClick = ::confirm, enabled = canConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
