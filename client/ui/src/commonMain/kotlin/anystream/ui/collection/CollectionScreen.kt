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
package anystream.ui.collection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.CollectionType
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.collection.CollectionScreenModel
import anystream.ui.components.DeleteDialog
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MediaMenu
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MessageBar
import anystream.ui.components.OverflowMenu
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.ScreenHeader
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_play
import anystream.ui.home.menuAction
import anystream.ui.media.ExpandableText
import anystream.ui.media.MediaItemGrid
import anystream.ui.music.LoadingCovers
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusHighlight
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.windowSize
import coil3.compose.AsyncImage
import org.jetbrains.compose.resources.painterResource

@Composable
fun CollectionScreen(
    model: CollectionScreenModel,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loaded = model as? CollectionScreenModel.Loaded
    Box(modifier.fillMaxSize()) {
        Column {
            ScreenHeader(
                title = loaded?.collection?.name.orEmpty(),
                onBackClick = onBackClick,
                subtitle = loaded?.run { if (total == 1) "1 title" else "$total titles" },
            ) {
                if (loaded != null) CollectionOptions(loaded)
            }
            when (model) {
                CollectionScreenModel.Loading -> LoadingCovers(POSTER_ASPECT_RATIO, windowSize.minGridPosterWidth)

                CollectionScreenModel.NotFound -> EmptyState(
                    message = "This collection doesn't exist anymore.",
                    icon = Icons.Rounded.VideoLibrary,
                    actionLabel = "Go back",
                    onAction = onBackClick,
                )

                is CollectionScreenModel.LoadingFailed -> ErrorState(model.message, model.onRetry)

                is CollectionScreenModel.Loaded -> CollectionTitles(model, onPlayMediaClick, onMediaClick)
            }
        }
        MessageBar(
            message = loaded?.message,
            onDismiss = { loaded?.onMessageShown?.invoke() },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
        )
    }
}

@Composable
private fun CollectionTitles(
    model: CollectionScreenModel.Loaded,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    if (model.cards.isEmpty()) {
        EmptyState(
            message = when (model.collection.type) {
                CollectionType.SMART -> "Nothing matches this collection right now."
                else -> "Add movies and shows from their pages."
            },
            icon = Icons.Rounded.VideoLibrary,
        )
        return
    }
    var menuId by remember { mutableStateOf<MetadataId?>(null) }
    MediaItemGrid(
        cards = model.cards,
        paging = model.paging,
        onLoadMore = model.onLoadMore,
        onMediaClick = onMediaClick,
        onPlayMediaClick = onPlayMediaClick,
        onMenuClick = { menuId = it.metadataId },
        header = { CollectionHeader(model) },
    )
    MediaMenu(
        card = model.cards.find { it.metadataId == menuId },
        onDismiss = { menuId = null },
        onPlayClick = onPlayMediaClick,
        onMetadataClick = onMediaClick,
        onChange = model.onChange,
        onEditPlaylist = model.onEdit,
    )
}

/** On the artwork of the first title. */
@Composable
private fun CollectionHeader(model: CollectionScreenModel.Loaded) {
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium), contentAlignment = Alignment.BottomStart) {
        AsyncImage(
            model = LocalImageProvider.current.url("backdrop", model.cards.first().metadataId, 1280),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
        Box(
            Modifier
                .matchParentSize()
                .background(Brush.verticalGradient(listOf(background.copy(alpha = 0.3f), background.copy(alpha = 0.9f)))),
        )
        Column(
            modifier = Modifier.padding(start = Space.m, top = 96.dp, end = Space.m, bottom = Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            model.collection.description?.let { ExpandableText(it) }
            Button(
                onClick = model.onPlay,
                colors = ButtonDefaults.buttonColors(contentColor = Color.White),
                modifier = Modifier.widthIn(min = 160.dp).focusHighlight(isFirst = true),
            ) {
                if (model.isStartingPlayback) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp).semantics { contentDescription = "Loading" },
                    )
                } else {
                    Icon(painterResource(Res.drawable.ic_play), contentDescription = null, modifier = Modifier.size(20.dp))
                }
                Text("Play all", Modifier.padding(start = Space.xs))
            }
        }
    }
}

@Composable
private fun CollectionOptions(model: CollectionScreenModel.Loaded) {
    var isEditing by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    val collection = model.collection
    OverflowMenu(
        groups = listOf(
            MenuGroup(
                MenuAction("Edit name and description", Icons.Rounded.Edit) { isEditing = true }.takeIf { model.canEdit },
                model.homePin?.menuAction(),
            ),
            MenuGroup(
                MenuAction("Delete", Icons.Rounded.Delete, isDestructive = true) { isDeleting = true }.takeIf { model.canEdit },
            ),
        ),
        label = "Collection options",
        isFilled = false,
        isFirst = model.cards.isEmpty(),
    )
    if (isEditing) {
        CollectionDialog(
            title = "Edit collection",
            confirmLabel = "Save",
            onConfirm = model.onRename,
            onDismiss = { isEditing = false },
            name = collection.name,
            description = collection.description.orEmpty(),
        )
    }
    if (isDeleting) {
        DeleteDialog(
            name = collection.name,
            text = "This deletes the collection for everyone. Its titles stay in your library.",
            onDelete = model.onDelete,
            onDismiss = { isDeleting = false },
        )
    }
}
