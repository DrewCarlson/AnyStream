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
package anystream.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlaylistEdit
import anystream.ui.util.menuKeys
import anystream.ui.util.takesFocus

@Composable
internal fun BottomSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.menuKeys(),
        // Half of it would hide some of the choices.
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF1F222A),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            content()
        }
    }
}

/** What can be done with [card], nothing is shown for null. */
@Composable
internal fun MediaMenu(
    card: MediaCardModel?,
    onDismiss: () -> Unit,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onChange: (MediaCardAction.Change) -> Unit,
    onEditPlaylist: (MediaCardAction.EditPlaylist) -> Unit = {},
) {
    if (card == null) return
    BottomSheet(onDismiss) {
        Column(
            modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = card.title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            card.subtitle?.takeIf(String::isNotBlank)?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = SecondaryLabelColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        card.actions.forEachIndexed { index, action ->
            MenuRow(
                action = action,
                onClick = {
                    onDismiss()
                    when (action) {
                        is MediaCardAction.Play -> onPlayClick(action.mediaLinkId)
                        is MediaCardAction.Open -> onMetadataClick(action.metadataId)
                        is MediaCardAction.Change -> onChange(action)
                        is MediaCardAction.EditPlaylist -> onEditPlaylist(action)
                    }
                },
                modifier = Modifier.takesFocus(index == 0),
            )
        }
    }
}

private val PlaylistEdit.icon: ImageVector
    get() = when (this) {
        PlaylistEdit.MOVE_UP -> Icons.Default.KeyboardArrowUp
        PlaylistEdit.MOVE_DOWN -> Icons.Default.KeyboardArrowDown
        PlaylistEdit.MOVE_TO_TOP -> Icons.Default.VerticalAlignTop
        PlaylistEdit.MOVE_TO_END -> Icons.Default.VerticalAlignBottom
        PlaylistEdit.REMOVE -> Icons.Default.Close
    }

@Composable
private fun MenuRow(
    action: MediaCardAction,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = when (action) {
                is MediaCardAction.Play -> Icons.Default.PlayArrow
                is MediaCardAction.Open -> Icons.AutoMirrored.Filled.ArrowForward
                is MediaCardAction.SetWatched -> if (action.isWatched) Icons.Default.Check else Icons.Default.VisibilityOff
                is MediaCardAction.SetInWatchlist -> if (action.isInWatchlist) Icons.Default.Add else Icons.Default.Close
                is MediaCardAction.SetRating -> Icons.Default.Star
                is MediaCardAction.RemoveFromWatching -> Icons.Default.Close
                is MediaCardAction.EditPlaylist -> action.edit.icon
            },
            contentDescription = null,
            tint = SecondaryLabelColor,
        )
        Text(action.label, style = MaterialTheme.typography.bodyLarge)
    }
}
