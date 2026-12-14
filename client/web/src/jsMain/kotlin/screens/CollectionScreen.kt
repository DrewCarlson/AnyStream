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
import anystream.components.CardImage
import anystream.components.ContextMenuItem
import anystream.components.ContextMenuState
import anystream.components.Dialog
import anystream.components.HomePinMenu
import anystream.components.LocalToaster
import anystream.components.PosterCard
import anystream.components.ToastLevel
import anystream.components.media.MediaArtwork
import anystream.components.media.MediaBackButton
import anystream.components.media.MediaEmpty
import anystream.components.media.MediaIcon
import anystream.components.media.MediaPageError
import anystream.components.media.MediaPageLoading
import anystream.components.media.count
import anystream.components.rememberContextMenuState
import anystream.models.CollectionType
import anystream.models.MetadataId
import anystream.playerMediaLinkId
import anystream.presentation.collection.CollectionScreenModel
import anystream.presentation.library.Paging
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.state.PlaybackEndEffect
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement

@Composable
fun CollectionScreen(model: CollectionScreenModel) {
    when (model) {
        CollectionScreenModel.Loading -> MediaPageLoading("Loading collection")
        CollectionScreenModel.NotFound -> MediaPageError("Collection not found", "It doesn't exist anymore.", onRetry = null)
        is CollectionScreenModel.LoadingFailed -> MediaPageError("Collection", model.message, model.onRetry)
        is CollectionScreenModel.Loaded -> key(model.collection.id) { CollectionPage(model) }
    }
}

@Composable
private fun CollectionPage(model: CollectionScreenModel.Loaded) {
    val collection = model.collection
    var isEditing by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    val menu = rememberContextMenuState()
    val toaster = LocalToaster.current
    LaunchedEffect(model.message) {
        toaster.show(model.message ?: return@LaunchedEffect, ToastLevel.Error)
        model.onMessageShown()
    }
    PlaybackEndEffect(model.onRefresh)
    Div({ classes("as-media-page", "as-media-page-plain") }) {
        model.cards.firstOrNull()?.let { first ->
            Div({
                classes("as-media-backdrop")
                attr("aria-hidden", "true")
            }) { MediaArtwork(first.metadataId, "backdrop", "", 1920) }
        }
        Section({ classes("as-media-hero") }) {
            MediaBackButton()
            Div({ classes("as-person-header") }) {
                Div {
                    H1 { Text(collection.name) }
                    P({ classes("as-media-muted") }) { Text(count(model.total, "title")) }
                    collection.description?.let { P({ classes("as-collection-description") }) { Text(it) } }
                    Div({ classes("as-media-actions") }) {
                        if (model.cards.isNotEmpty()) {
                            Button({
                                classes("as-media-play")
                                if (model.isStartingPlayback) disabled()
                                onClick { model.onPlay() }
                            }) {
                                MediaIcon("play-fill")
                                Text("Play all")
                            }
                        }
                        if (model.canEdit) {
                            PlaylistButton("Edit", "pencil") { isEditing = true }
                            PlaylistButton("Delete", "trash") { isDeleting = true }
                        }
                        model.homePin?.let { HomePinMenu(it) }
                    }
                }
            }
        }
        Div({ classes("as-person-titles") }) {
            if (model.cards.isEmpty()) {
                MediaEmpty(
                    when (collection.type) {
                        CollectionType.SMART -> "Nothing matches this collection right now."
                        else -> "Nothing here yet. Open a movie or show and choose \"Add to collection\"."
                    },
                )
            }
            var movedId by remember { mutableStateOf<MetadataId?>(null) }
            Div({ classes("as-poster-grid") }) {
                model.cards.forEachIndexed { index, card ->
                    key(card.metadataId) {
                        CollectionTitle(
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
            if (model.paging != Paging.COMPLETE) {
                Button({
                    classes("as-btn-secondary", "as-media-show-all")
                    if (model.paging == Paging.LOADING) disabled()
                    onClick { model.onLoadMore() }
                }) { Text(if (model.paging == Paging.FAILED) "Couldn't load more. Try again" else "Show more") }
            }
        }
    }
    menu.Render()
    if (isEditing) {
        CollectionDialog(
            title = "Edit collection",
            confirmLabel = "Save",
            onConfirm = model.onRename,
            onClose = { isEditing = false },
            name = collection.name,
            description = collection.description.orEmpty(),
        )
    }
    if (isDeleting) {
        Dialog("Delete ${collection.name}?", onClose = { isDeleting = false }) {
            P { Text("It is gone for everybody. The titles stay in the library.") }
            Div({ classes("as-dialog-actions") }) {
                CancelButton { isDeleting = false }
                Button({
                    classes("as-btn-primary")
                    onClick {
                        isDeleting = false
                        model.onDelete()
                    }
                }) { Text("Delete") }
            }
        }
    }
}

@Composable
private fun CollectionTitle(
    card: MediaCardModel,
    index: Int,
    model: CollectionScreenModel.Loaded,
    menu: ContextMenuState,
    isMoved: Boolean,
    onMove: () -> Unit,
) {
    val router = Router.current
    var place by remember { mutableStateOf<HTMLElement?>(null) }
    LaunchedEffect(index) {
        // The browser takes the focus away from elements that change their place.
        if (isMoved) (place?.querySelector(".as-poster-menu") as? HTMLElement)?.focus()
    }
    Div({
        ref {
            place = it
            onDispose { place = null }
        }
    }) {
        PosterCard(
            title = card.title,
            url = "/media/${card.metadataId}",
            images = listOf(CardImage(card.metadataId)),
            menu = menu,
            subtitle = card.subtitle ?: "\u00A0",
            state = card.state,
            onPlay = card.mediaLinkId?.let { { playerMediaLinkId.value = it } },
            menuItems = card.actions.map { action ->
                ContextMenuItem.action(action.label, icon = "bi-${action.icon}") {
                    when (action) {
                        is MediaCardAction.Play -> {
                            playerMediaLinkId.value = action.mediaLinkId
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
            },
        )
    }
}
