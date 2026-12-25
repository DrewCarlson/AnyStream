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
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.ContextMenuState
import anystream.components.Dialog
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.IconButton
import anystream.components.OverflowMenu
import anystream.components.PosterImage
import anystream.components.WatchedOverlay
import anystream.components.activity.BiIcon
import anystream.components.joinGroups
import anystream.components.media.count
import anystream.components.rememberContextMenuState
import anystream.components.wideImages
import anystream.models.MetadataId
import anystream.playFromPlaylist
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlaylistEdit
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.routing.Routes
import anystream.state.PlaybackEndEffect
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Article
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement

@Composable
fun PlaylistScreen(model: PlaylistScreenModel) {
    when (model) {
        PlaylistScreenModel.Loading -> PlaylistLoading()
        PlaylistScreenModel.NotFound -> PlaylistNotFound(Routes.Playlists)
        is PlaylistScreenModel.LoadingFailed -> ListPageError("Playlist", model.message, hasBackButton = true, model.onRetry)
        is PlaylistScreenModel.Loaded -> key(model.id) { PlaylistPage(model) }
    }
}

@Composable
internal fun PlaylistLoading() {
    Loading {
        ListHeaderSkeleton()
        Div({ classes("as-list-body") }) { ListRowsSkeleton() }
    }
}

@Composable
internal fun PlaylistNotFound(playlists: Routes) {
    val router = Router.current
    EmptyState(
        icon = PLAYLIST_ICON,
        title = "This playlist doesn't exist",
        body = "It may have been deleted, or its owner doesn't share it with you anymore.",
        action = EmptyAction("Show all playlists") { router.navigate("/${playlists.path}") },
    )
}

@Composable
private fun PlaylistPage(model: PlaylistScreenModel.Loaded) {
    var isRenaming by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    var isLeaving by remember { mutableStateOf(false) }
    val menu = rememberContextMenuState()
    PlaylistMessage(model.message, model.onMessageShown)
    PlaybackEndEffect(model.onRefresh)
    Div({ classes("as-list-page") }) {
        ListHeader(
            title = model.name,
            details = listOfNotNull(count(model.cards.size, "title"), model.sharing.label).joinToString(" · "),
            posterIds = model.cards.map { it.titleId }.distinct(),
            icon = PLAYLIST_ICON,
        ) {
            model.play?.let { play -> PlayAllButton(play.label) { playFromPlaylist(play.mediaLinkId, model.id) } }
            OverflowMenu(
                model.sharing.menuItems(
                    homePin = model.homePin,
                    onRename = { isRenaming = true },
                    onDelete = { isDeleting = true },
                    onLeave = { isLeaving = true },
                ),
            )
        }
        Div({ classes("as-list-body") }) {
            if (model.cards.isEmpty()) {
                EmptyState(
                    icon = PLAYLIST_ICON,
                    title = "This playlist is empty",
                    body = "Open a movie, show or episode and choose \"Add to playlist\".".takeIf { model.sharing.canEdit },
                )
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
    if (isLeaving) LeavePlaylistDialog(model.name, model.sharing.onLeave, onClose = { isLeaving = false })
    model.sharing.people?.let { PlaylistPeopleDialog(it) }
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
    Article({ classes("as-list-row") }) {
        CardLink(url, {
            classes("as-list-picture")
            attr("aria-label", "Details for ${card.title}")
        }) {
            PosterImage(card.wideImages, "", 480)
            WatchedOverlay(card.state)
        }
        Div({ classes("as-list-text") }) {
            H2 { CardLink(url, {}) { Text(card.title) } }
            val facts = card.facts + listOfNotNull("Not available".takeIf { card.mediaLinkId == null })
            P { Text(facts.joinToString(" · ")) }
            if (card.state?.isWatched == true) Span({ classes("visually-hidden") }) { Text("Watched") }
        }
        Div({ classes("as-list-row-actions") }) {
            card.mediaLinkId?.let { mediaLinkId ->
                IconButton("bi-play-fill", "${if (card.state?.progress == null) "Play" else "Resume"} ${card.title}") {
                    playFromPlaylist(mediaLinkId, model.id)
                }
            }
            Button({
                classes("as-iconbtn")
                type(ButtonType.Button)
                attr("aria-label", "More options for ${card.title}")
                attr("aria-haspopup", "menu")
                attr("aria-expanded", menu.isOpenFrom(menuButton).toString())
                ref {
                    menuButton = it
                    onDispose { menuButton = null }
                }
                onClick { event ->
                    // Otherwise it counts as a click outside of the menu that is already open.
                    event.stopPropagation()
                    val element = menuButton ?: return@onClick
                    if (menu.isOpenFrom(element)) return@onClick menu.close()
                    val items = card.actions.toMenu { action ->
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
                    menu.openFrom(element, items)
                }
            }) { BiIcon("bi-three-dots") }
        }
    }
}

/** What changes the order and what removes the title are apart from the rest. */
internal fun List<MediaCardAction>.toMenu(onAction: (MediaCardAction) -> Unit): List<ContextMenuItem> {
    val (edits, others) = partition { it is MediaCardAction.EditPlaylist }
    val (removals, moves) = edits.partition { (it as MediaCardAction.EditPlaylist).edit == PlaylistEdit.REMOVE }
    return listOf(others, moves, removals)
        .map { group -> group.map { ContextMenuItem.action(it.label, icon = "bi-${it.icon}") { onAction(it) } } }
        .joinGroups()
}

private val MediaCardAction.icon: String
    get() = when (this) {
        is MediaCardAction.Play -> "play-fill"

        is MediaCardAction.Open -> "arrow-right"

        is MediaCardAction.SetWatched -> if (isWatched) "check-circle" else "circle"

        is MediaCardAction.EditPlaylist -> when (edit) {
            PlaylistEdit.MOVE_UP -> "arrow-up"
            PlaylistEdit.MOVE_DOWN -> "arrow-down"
            PlaylistEdit.MOVE_TO_TOP -> "chevron-bar-up"
            PlaylistEdit.MOVE_TO_END -> "chevron-bar-down"
            PlaylistEdit.REMOVE -> "x-lg"
        }

        is MediaCardAction.SetRating -> "star"

        is MediaCardAction.SetInWatchlist -> if (isInWatchlist) "bookmark" else "bookmark-x"

        is MediaCardAction.RemoveFromWatching -> "x-circle"

        is MediaCardAction.StartOver -> "arrow-counterclockwise"
    }
