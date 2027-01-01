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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import anystream.models.UserListId
import anystream.models.api.Playlist
import anystream.models.api.PlaylistBody
import anystream.presentation.playlist.PlaylistPickerModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.playlist.sharingLabel
import anystream.ui.components.BottomSheet
import anystream.ui.components.CoverCard
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuRow
import anystream.ui.components.MessageBar
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.SheetTitle
import anystream.ui.components.minCoverCardWidth
import anystream.ui.login.OutlineTextField
import anystream.ui.music.CoverGrid
import anystream.ui.music.LoadingCovers
import anystream.ui.music.cardMotion
import anystream.ui.theme.Space
import anystream.ui.util.arrowKeys
import anystream.ui.util.fittingInto
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.takesFocus

@Composable
fun PlaylistsScreen(
    model: PlaylistsScreenModel,
    onPlaylistClick: (UserListId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Playlists",
    emptyMessage: String = "No playlists yet. Create one to watch movies, shows and episodes in the order you like.",
) {
    var isCreating by rememberSaveable { mutableStateOf(false) }
    val loaded = model as? PlaylistsScreenModel.Loaded
    Box(modifier.fillMaxSize()) {
        Column {
            ScreenHeader(title, onBackClick) {
                if (!loaded?.playlists.isNullOrEmpty()) {
                    RoundIconButton(Icons.Rounded.Add, "New playlist", onClick = { isCreating = true }, isFilled = false)
                }
            }
            when (model) {
                PlaylistsScreenModel.Loading -> LoadingCovers(aspectRatio = 16f / 9f, minCardWidth = minCoverCardWidth)
                is PlaylistsScreenModel.LoadingFailed -> ErrorState(model.message, model.onRetry)
                is PlaylistsScreenModel.Loaded -> PlaylistGrid(model.playlists, emptyMessage, onPlaylistClick) { isCreating = true }
            }
        }
        MessageBar(
            message = loaded?.message,
            onDismiss = { loaded?.onMessageShown?.invoke() },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
        )
    }
    if (isCreating && loaded != null) {
        PlaylistNameDialog("New playlist", "Create", loaded.onCreate, onDismiss = { isCreating = false })
    }
}

@Composable
private fun PlaylistGrid(
    playlists: List<Playlist>,
    emptyMessage: String,
    onPlaylistClick: (UserListId) -> Unit,
    onCreateClick: () -> Unit,
) {
    if (playlists.isEmpty()) {
        EmptyState(
            message = emptyMessage,
            icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
            actionLabel = "New playlist",
            onAction = onCreateClick,
        )
        return
    }
    CoverGrid(minCardWidth = minCoverCardWidth) {
        itemsIndexed(playlists, key = { _, playlist -> playlist.id.value }, contentType = { _, _ -> "card" }) { index, playlist ->
            CoverCard(
                title = playlist.name,
                subtitle = listOfNotNull(playlist.sizeText, playlist.sharingLabel).joinToString(" · "),
                posterIds = playlist.posterIds,
                onClick = { onPlaylistClick(playlist.id) },
                onClickLabel = "Open playlist",
                isFirst = index == 0,
                emptyIcon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                modifier = Modifier.cardMotion(),
            )
        }
    }
}

/** Lets the user choose a playlist, or name a new one. */
@Composable
internal fun PlaylistPicker(model: PlaylistPickerModel) {
    ListPicker(
        title = "Add to playlist",
        icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
        newLabel = "New playlist",
        loadingLabel = "Loading playlists",
        lists = model.playlists,
        failure = model.failure,
        name = Playlist::name,
        detail = { listOfNotNull(it.sizeText, it.sharingLabel).joinToString(" · ") },
        onSelect = model.onSelect,
        onCreate = model.onCreate,
        onDismiss = model.onDismiss,
    )
}

/** @param lists null until they are loaded. */
@Composable
internal fun <T> ListPicker(
    title: String,
    icon: ImageVector,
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
        SheetTitle(title)
        when {
            failure != null -> {
                Text(failure, Modifier.padding(horizontal = Space.l, vertical = Space.s))
                MenuRow("Close", Icons.Rounded.Close, onDismiss, Modifier.takesFocus())
            }

            lists == null -> {
                CircularProgressIndicator(
                    Modifier
                        .padding(Space.m)
                        .align(Alignment.CenterHorizontally)
                        .semantics { contentDescription = loadingLabel },
                )
            }

            else -> {
                lists.forEachIndexed { index, list ->
                    MenuRow(
                        label = name(list),
                        icon = icon,
                        onClick = { onSelect(list) },
                        modifier = Modifier.takesFocus(index == 0),
                        detail = detail(list),
                    )
                }
                MenuRow(newLabel, Icons.Rounded.Add, { isCreating = true }, Modifier.takesFocus(lists.isEmpty()))
            }
        }
    }
}

private val Playlist.sizeText: String
    get() = if (size == 1) "1 title" else "$size titles"

@Composable
internal fun PlaylistNameDialog(
    title: String,
    confirmLabel: String,
    onConfirm: (name: String) -> Unit,
    onDismiss: () -> Unit,
    name: String = "",
    label: String = "Name",
    maxLength: Int = PlaylistBody.MAX_NAME_LENGTH,
    keyboardOptions: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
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
                onValueChange = { value = it.fittingInto(maxLength) },
                leadingIcon = null,
                label = label,
                isError = false,
                readOnly = false,
                keyboardOptions = keyboardOptions,
                keyboardActions = KeyboardActions(onDone = { confirm() }),
                modifier = Modifier.takesFocus(),
            )
        },
        confirmButton = { TextButton(onClick = ::confirm, enabled = canConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
