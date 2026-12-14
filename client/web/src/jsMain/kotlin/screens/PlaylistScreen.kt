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
import anystream.components.ContextMenuItem
import anystream.components.ContextMenuState
import anystream.components.Dialog
import anystream.components.HomePinMenu
import anystream.components.LinkedText
import anystream.components.WatchedOverlay
import anystream.components.media.MediaArtwork
import anystream.components.media.MediaBackButton
import anystream.components.media.MediaEmpty
import anystream.components.media.MediaIcon
import anystream.components.media.MediaPageError
import anystream.components.media.MediaPageLoading
import anystream.components.media.count
import anystream.components.rememberContextMenuState
import anystream.models.MetadataId
import anystream.playFromPlaylist
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlaylistEdit
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.state.PlaybackEndEffect
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.Article
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement

@Composable
fun PlaylistScreen(model: PlaylistScreenModel) {
    when (model) {
        PlaylistScreenModel.Loading -> MediaPageLoading("Loading playlist")
        PlaylistScreenModel.NotFound -> MediaPageError("Playlist not found", "It doesn't exist anymore.", onRetry = null)
        is PlaylistScreenModel.LoadingFailed -> MediaPageError("Playlist", model.message, model.onRetry)
        is PlaylistScreenModel.Loaded -> key(model.id) { PlaylistPage(model) }
    }
}

@Composable
private fun PlaylistPage(model: PlaylistScreenModel.Loaded) {
    var isRenaming by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    val menu = rememberContextMenuState()
    PlaylistMessage(model.message, model.onMessageShown)
    PlaybackEndEffect(model.onRefresh)
    Div({ classes("as-media-page", "as-media-page-plain") }) {
        Section({ classes("as-media-hero") }) {
            MediaBackButton()
            Div({ classes("as-person-header") }) {
                Div {
                    H1 { Text(model.name) }
                    P({ classes("as-media-muted") }) { Text(count(model.cards.size, "title")) }
                    Div({ classes("as-media-actions") }) {
                        model.play?.let { play ->
                            Button({
                                classes("as-media-play")
                                onClick { playFromPlaylist(play.mediaLinkId, model.id) }
                            }) {
                                MediaIcon("play-fill")
                                Text(play.label)
                            }
                        }
                        PlaylistButton("Rename", "pencil") { isRenaming = true }
                        PlaylistButton("Delete", "trash") { isDeleting = true }
                        model.homePin?.let { HomePinMenu(it) }
                    }
                }
            }
        }
        Div({ classes("as-person-titles") }) {
            if (model.cards.isEmpty()) {
                MediaEmpty("Nothing here yet. Open a movie, show or episode and choose \"Add to playlist\".")
            }
            var movedId by remember { mutableStateOf<MetadataId?>(null) }
            model.cards.forEachIndexed { index, card ->
                key(card.metadataId) {
                    PlaylistRow(
                        card = card,
                        index = index,
                        model = model,
                        menu = menu,
                        isMoved = card.metadataId == movedId,
                        onMove = { movedId = card.metadataId },
                    )
                }
            }
        }
    }
    menu.Render()
    if (isRenaming) PlaylistNameDialog("Rename playlist", "Rename", model.onRename, onClose = { isRenaming = false }, name = model.name)
    if (isDeleting) DeletePlaylistDialog(model.name, model.onDelete, onClose = { isDeleting = false })
}

@Composable
internal fun DeletePlaylistDialog(
    name: String,
    onDelete: () -> Unit,
    onClose: () -> Unit,
) {
    Dialog("Delete $name?", onClose) {
        P { Text("The titles stay in your library.") }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                classes("as-btn-primary")
                onClick {
                    onClose()
                    onDelete()
                }
            }) { Text("Delete") }
        }
    }
}

@Composable
private fun PlaylistRow(
    card: MediaCardModel,
    index: Int,
    model: PlaylistScreenModel.Loaded,
    menu: ContextMenuState,
    isMoved: Boolean,
    onMove: () -> Unit,
) {
    val router = Router.current
    val url = "/media/${card.metadataId}"
    var menuButton by remember { mutableStateOf<HTMLElement?>(null) }
    LaunchedEffect(index) {
        // The browser takes the focus away from elements that change their place.
        if (isMoved) menuButton?.focus()
    }
    Article({ classes("as-media-episode") }) {
        LinkedText(url, attrs = {
            classes("as-media-episode-image")
            attr("aria-label", "Details for ${card.title}")
        }) {
            MediaArtwork(card.metadataId, if (card.showId == null) "backdrop" else "poster", "", 480)
            WatchedOverlay(card.state)
        }
        Div({ classes("as-media-episode-copy") }) {
            H3 { LinkedText(url) { Text(card.title) } }
            Div({ classes("as-media-episode-meta") }) {
                card.subtitle?.let { Span { Text(it) } }
                if (card.state?.isWatched == true) Span({ classes("visually-hidden") }) { Text("Watched") }
                if (card.mediaLinkId == null) Span({ classes("as-media-unavailable") }) { Text("Unavailable in library") }
            }
        }
        Div({ classes("as-media-episode-actions") }) {
            card.mediaLinkId?.let { mediaLinkId ->
                Button({
                    classes("as-media-episode-button", "as-media-episode-play")
                    attr("aria-label", "${if (card.state?.progress == null) "Play" else "Resume"} ${card.title}")
                    onClick { playFromPlaylist(mediaLinkId, model.id) }
                }) { MediaIcon("play-fill") }
            }
            Button({
                classes("as-media-episode-button")
                attr("aria-label", "More options for ${card.title}")
                attr("aria-haspopup", "menu")
                attr("aria-expanded", menu.isOpenFrom(menuButton).toString())
                ref {
                    menuButton = it
                    onDispose { menuButton = null }
                }
                onClick {
                    val element = menuButton ?: return@onClick
                    val items = card.actions.map { action ->
                        ContextMenuItem.action(action.label, icon = "bi-${action.icon}") {
                            when (action) {
                                is MediaCardAction.Play -> {
                                    playFromPlaylist(action.mediaLinkId, model.id)
                                }

                                is MediaCardAction.Open -> {
                                    router.navigate("/media/${action.metadataId}")
                                }

                                is MediaCardAction.Change -> {
                                    model.onChange(action)
                                }

                                is MediaCardAction.EditPlaylist -> {
                                    onMove()
                                    model.onEdit(action)
                                }
                            }
                        }
                    }
                    menu.openFrom(element, items)
                }
            }) { MediaIcon("three-dots") }
        }
    }
}

internal val MediaCardAction.icon: String
    get() = when (this) {
        is MediaCardAction.Play -> "play-fill"

        is MediaCardAction.Open -> "arrow-right"

        is MediaCardAction.SetWatched -> if (isWatched) "check-circle" else "eye-slash"

        is MediaCardAction.EditPlaylist -> when (edit) {
            PlaylistEdit.MOVE_UP -> "arrow-up"
            PlaylistEdit.MOVE_DOWN -> "arrow-down"
            PlaylistEdit.MOVE_TO_TOP -> "chevron-bar-up"
            PlaylistEdit.MOVE_TO_END -> "chevron-bar-down"
            PlaylistEdit.REMOVE -> "x-lg"
        }

        is MediaCardAction.SetRating -> "star"

        is MediaCardAction.SetInWatchlist, is MediaCardAction.RemoveFromWatching -> "x-lg"
    }
