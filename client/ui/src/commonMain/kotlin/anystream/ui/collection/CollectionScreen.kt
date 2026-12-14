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
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import anystream.ui.components.MediaMenu
import anystream.ui.components.MessageBar
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_play
import anystream.ui.home.HomePinMenuItem
import anystream.ui.media.CardColor
import anystream.ui.media.ExpandableText
import anystream.ui.media.MediaItemGrid
import anystream.ui.media.SecondaryTextColor
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusHighlight
import anystream.ui.util.keepsFocus
import anystream.ui.util.takesFocus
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
            ScreenHeader(loaded?.collection?.name.orEmpty(), onBackClick) {
                if (loaded != null && (loaded.canEdit || loaded.homePin != null)) CollectionOptions(loaded)
            }
            when (model) {
                CollectionScreenModel.Loading -> StatusScreen()
                CollectionScreenModel.NotFound -> StatusScreen(message = "This collection doesn't exist anymore.")
                is CollectionScreenModel.LoadingFailed -> StatusScreen(message = model.message, onRetry = model.onRetry)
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
        StatusScreen(
            message = when (model.collection.type) {
                CollectionType.SMART -> "Nothing matches this collection right now."
                else -> "Nothing here yet. Open a movie or show and choose \"Add to collection\"."
            },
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
            modifier = Modifier.padding(start = 16.dp, top = 96.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (model.total == 1) "1 title" else "${model.total} titles",
                style = MaterialTheme.typography.bodyLarge,
                color = SecondaryTextColor,
            )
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
                Text("Play all", Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun CollectionOptions(model: CollectionScreenModel.Loaded) {
    var isOpen by remember { mutableStateOf(false) }
    var isEditing by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    val collection = model.collection
    Box {
        IconButton(onClick = { isOpen = true }, modifier = Modifier.keepsFocus(isFirst = model.cards.isEmpty())) {
            Icon(Icons.Default.MoreVert, contentDescription = "Collection options")
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }, containerColor = CardColor) {
            if (model.canEdit) {
                DropdownMenuItem(
                    text = { Text("Edit name and description") },
                    onClick = {
                        isOpen = false
                        isEditing = true
                    },
                    modifier = Modifier.takesFocus(),
                )
            }
            model.homePin?.let { HomePinMenuItem(it, onDismiss = { isOpen = false }, modifier = Modifier.takesFocus(!model.canEdit)) }
            if (model.canEdit) {
                DropdownMenuItem(
                    text = { Text("Delete") },
                    onClick = {
                        isOpen = false
                        isDeleting = true
                    },
                )
            }
        }
    }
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
        AlertDialog(
            onDismissRequest = { isDeleting = false },
            modifier = Modifier.arrowKeys(),
            title = { Text("Delete ${collection.name}?") },
            text = { Text("It is gone for everybody. The titles stay in the library.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        isDeleting = false
                        model.onDelete()
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { isDeleting = false }, modifier = Modifier.takesFocus()) { Text("Cancel") }
            },
        )
    }
}
