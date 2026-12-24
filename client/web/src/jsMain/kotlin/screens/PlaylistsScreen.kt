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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CoverCard
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.LocalToaster
import anystream.components.PosterGridSkeleton
import anystream.components.ToastLevel
import anystream.components.media.MediaIcon
import anystream.components.media.MediaLoading
import anystream.components.media.count
import anystream.models.api.Playlist
import anystream.models.api.PlaylistBody
import anystream.presentation.playlist.PlaylistPickerModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.playlist.sharingLabel
import anystream.routing.Routes
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput

internal const val PLAYLIST_ICON = "bi-list-ul"

/** @param path where the pages of the playlists are. */
@Composable
fun PlaylistsScreen(
    model: PlaylistsScreenModel,
    title: String = "Playlists",
    path: String = Routes.Playlists.path,
    advice: String = "Put movies and episodes in the order you want to watch them.",
    hasBackButton: Boolean = false,
) {
    when (model) {
        PlaylistsScreenModel.Loading -> ListPage(title, hasBackButton = hasBackButton) { Loading { PosterGridSkeleton(isSquare = true) } }
        is PlaylistsScreenModel.LoadingFailed -> ListPageError(title, model.message, hasBackButton, model.onRetry)
        is PlaylistsScreenModel.Loaded -> PlaylistsPage(model, title, path, advice, hasBackButton)
    }
}

@Composable
private fun PlaylistsPage(
    model: PlaylistsScreenModel.Loaded,
    title: String,
    path: String,
    advice: String,
    hasBackButton: Boolean,
) {
    var isCreating by remember { mutableStateOf(false) }
    val playlists = model.playlists
    PlaylistMessage(model.message, model.onMessageShown)
    ListPage(
        title = title,
        count = playlists.size.toString().takeIf { playlists.isNotEmpty() },
        hasBackButton = hasBackButton,
        actions = { if (playlists.isNotEmpty()) NewButton("New playlist") { isCreating = true } },
    ) {
        if (playlists.isEmpty()) {
            EmptyState(
                icon = PLAYLIST_ICON,
                title = "No playlists yet",
                body = advice,
                action = EmptyAction("New playlist", icon = "bi-plus-lg") { isCreating = true },
            )
        } else {
            Div({ classes("as-poster-grid") }) {
                playlists.forEach { playlist ->
                    key(playlist.id) {
                        CoverCard(
                            title = playlist.name,
                            url = "/$path/${playlist.id}",
                            subtitle = playlist.detail,
                            posterIds = playlist.posterIds,
                            icon = PLAYLIST_ICON,
                        )
                    }
                }
            }
        }
    }
    if (isCreating) PlaylistNameDialog("New playlist", "Create", model.onCreate, onClose = { isCreating = false })
}

/** Lets the user choose a playlist, or name a new one. */
@Composable
internal fun PlaylistPicker(model: PlaylistPickerModel) {
    ListPicker(
        title = "Add to playlist",
        newLabel = "New playlist",
        lists = model.playlists,
        failure = model.failure,
        onSelect = model.onSelect,
        onCreate = model.onCreate,
        onDismiss = model.onDismiss,
    ) { PlaylistName(it) }
}

/** @param lists null until they are loaded. */
@Composable
internal fun <T> ListPicker(
    title: String,
    newLabel: String,
    lists: List<T>?,
    failure: String?,
    onSelect: (T) -> Unit,
    onCreate: (name: String) -> Unit,
    onDismiss: () -> Unit,
    name: @Composable (T) -> Unit,
) {
    var isCreating by remember { mutableStateOf(false) }
    if (isCreating) {
        PlaylistNameDialog(newLabel, "Add", onCreate, onDismiss)
        return
    }
    Dialog(title, onDismiss) {
        when {
            failure != null -> {
                DialogError(failure)
            }

            lists == null -> {
                MediaLoading("Loading")
            }

            else -> {
                lists.forEach { list ->
                    Button({
                        classes("as-playlist-choice")
                        onClick { onSelect(list) }
                    }) { name(list) }
                }
                Button({
                    classes("as-playlist-choice")
                    onClick { isCreating = true }
                }) {
                    Span {
                        MediaIcon("plus-lg")
                        Text(" $newLabel")
                    }
                }
            }
        }
        Div({ classes("as-dialog-actions") }) { CancelButton(onDismiss) }
    }
}

@Composable
private fun PlaylistName(playlist: Playlist) = ListName(playlist.name, playlist.detail)

/** With whose playlist it is when it is shared. */
internal val Playlist.detail: String
    get() = listOfNotNull(count(size, "title"), sharingLabel).joinToString(" · ")

@Composable
internal fun ListName(
    name: String,
    detail: String,
) {
    Span({ classes("text-truncate") }) { Text(name) }
    Span({ classes("as-media-muted") }) { Text(detail) }
}

@Composable
internal fun PlaylistNameDialog(
    title: String,
    confirmLabel: String,
    onConfirm: (name: String) -> Unit,
    onClose: () -> Unit,
    name: String = "",
) {
    var value by remember { mutableStateOf(name) }
    Dialog(title, onClose) {
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                if (value.isNotBlank()) {
                    onClose()
                    onConfirm(value.trim())
                }
            }
        }) {
            Label(null, { classes("as-dialog-field") }) {
                Text("Name")
                TextInput(value) {
                    classes("form-control")
                    maxLength(PlaylistBody.MAX_NAME_LENGTH)
                    onInput { value = it.value }
                }
            }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(onClose)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (value.isBlank()) disabled()
                }) { Text(confirmLabel) }
            }
        }
    }
}

@Composable
internal fun CancelButton(onClick: () -> Unit) {
    Button({
        classes("as-btn-secondary")
        type(ButtonType.Button)
        onClick { onClick() }
    }) { Text("Cancel") }
}

@Composable
internal fun PlaylistMessage(
    message: String?,
    onShown: () -> Unit,
) {
    val toaster = LocalToaster.current
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        toaster.show(message, ToastLevel.Error, "Check your connection and try again.")
        onShown()
    }
}
