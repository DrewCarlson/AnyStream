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

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.description
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.ui.components.MediaImage
import anystream.ui.components.MediaMenu
import anystream.ui.components.MessageBar
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.components.WatchedOverlay
import anystream.ui.components.navigationBarHeight
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_play
import anystream.ui.home.HomePinMenuItem
import anystream.ui.media.CardColor
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.contentWidth
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusHighlight
import anystream.ui.util.focusInside
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.takesFocus
import org.jetbrains.compose.resources.painterResource

@Composable
fun PlaylistScreen(
    model: PlaylistScreenModel,
    onPlayClick: (mediaLinkId: MediaLinkId, playlistId: UserListId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.contentWidth()) {
            ScreenHeader((model as? PlaylistScreenModel.Loaded)?.name.orEmpty(), onBackClick) {
                if (model is PlaylistScreenModel.Loaded) {
                    PlaylistOptions(model.name, isFirst = model.cards.isEmpty(), onRename = model.onRename, onDelete = model.onDelete)
                }
            }
            when (model) {
                PlaylistScreenModel.Loading -> StatusScreen()
                PlaylistScreenModel.NotFound -> StatusScreen(message = "This playlist doesn't exist anymore.")
                is PlaylistScreenModel.LoadingFailed -> StatusScreen(message = model.message, onRetry = model.onRetry)
                is PlaylistScreenModel.Loaded -> PlaylistTitles(model, { onPlayClick(it, model.id) }, onMetadataClick)
            }
        }
        if (model is PlaylistScreenModel.Loaded) {
            MessageBar(
                message = model.message,
                onDismiss = model.onMessageShown,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
            )
        }
    }
}

@Composable
private fun PlaylistTitles(
    model: PlaylistScreenModel.Loaded,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
) {
    if (model.cards.isEmpty()) {
        StatusScreen(message = "Nothing here yet. Open a movie, show or episode and choose \"Add to playlist\".")
        return
    }
    var menuId by remember { mutableStateOf<MetadataId?>(null) }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp + navigationBarHeight())) {
        model.play?.let { play ->
            item(key = "play") { PlayButton(play, onPlayClick, Modifier.padding(start = 16.dp, top = 4.dp, bottom = 12.dp)) }
        }
        itemsIndexed(model.cards, key = { _, card -> card.metadataId.value }) { index, card ->
            PlaylistRow(
                card = card,
                onClick = { card.mediaLinkId?.let(onPlayClick) ?: onMetadataClick(card.metadataId) },
                onMenuClick = { menuId = card.metadataId },
                isFirst = index == 0 && model.play == null,
                modifier = Modifier.animateItem(),
            )
        }
    }
    MediaMenu(
        card = model.cards.find { it.metadataId == menuId },
        onDismiss = { menuId = null },
        onPlayClick = onPlayClick,
        onMetadataClick = onMetadataClick,
        onChange = model.onChange,
        onEditPlaylist = model.onEdit,
    )
}

@Composable
private fun PlayButton(
    play: PlayModel,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = { onPlayClick(play.mediaLinkId) },
        colors = ButtonDefaults.buttonColors(contentColor = Color.White),
        modifier = modifier.focusHighlight(isFirst = true),
    ) {
        Icon(painterResource(Res.drawable.ic_play), contentDescription = null, modifier = Modifier.size(20.dp))
        Text(play.label, Modifier.padding(start = 8.dp))
    }
}

/** Plays the title, or opens it without a file. */
@Composable
private fun PlaylistRow(
    card: MediaCardModel,
    onClick: () -> Unit,
    onMenuClick: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    val hasFile = card.mediaLinkId != null
    Row(
        modifier = modifier
            .keepsFocus(isFirst)
            .focusInside()
            .playsWithKey(onClick.takeIf { hasFile })
            .combinedClickable(
                onClickLabel = if (hasFile) "Play" else "Open details",
                role = Role.Button,
                onLongClickLabel = "More options",
                onLongClick = onMenuClick,
                onClick = onClick,
            ).semantics { card.state?.description?.let { stateDescription = it } }
            .padding(start = 16.dp, top = 6.dp, end = 8.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(128.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp))) {
            val images = LocalImageProvider.current
            MediaImage(
                urls = remember(card.metadataId) {
                    // The poster of an episode is a still image.
                    val types = if (card.showId == null) listOf("backdrop", "poster") else listOf("poster")
                    types.map { images.url(it, card.metadataId, 480) }
                },
                title = "",
                modifier = Modifier.fillMaxSize(),
            )
            WatchedOverlay(card.state)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(card.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            listOfNotNull(card.subtitle, "Not in your library".takeIf { !hasFile }).forEach { detail ->
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onMenuClick) {
            Icon(Icons.Default.MoreVert, contentDescription = "More options for ${card.title}")
        }
    }
}

/** @param isFirst whether the focus starts here. */
@Composable
internal fun PlaylistOptions(
    name: String,
    isFirst: Boolean,
    onRename: (name: String) -> Unit,
    onDelete: () -> Unit,
) {
    var isOpen by remember { mutableStateOf(false) }
    var isRenaming by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { isOpen = true }, modifier = Modifier.keepsFocus(isFirst)) {
            Icon(Icons.Default.MoreVert, contentDescription = "Playlist options")
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }, containerColor = CardColor) {
            DropdownMenuItem(
                text = { Text("Rename") },
                onClick = {
                    isOpen = false
                    isRenaming = true
                },
                modifier = Modifier.takesFocus(),
            )
            model.homePin?.let { HomePinMenuItem(it, onDismiss = { isOpen = false }) }
            DropdownMenuItem(
                text = { Text("Delete") },
                onClick = {
                    isOpen = false
                    isDeleting = true
                },
            )
        }
    }
    if (isRenaming) {
        PlaylistNameDialog("Rename playlist", "Rename", onRename, onDismiss = { isRenaming = false }, name = name)
    }
    if (isDeleting) {
        AlertDialog(
            onDismissRequest = { isDeleting = false },
            modifier = Modifier.arrowKeys(),
            title = { Text("Delete $name?") },
            text = { Text("The titles stay in your library.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        isDeleting = false
                        onDelete()
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { isDeleting = false }, modifier = Modifier.takesFocus()) { Text("Cancel") }
            },
        )
    }
}
