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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.VerticalAlignBottom
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlaylistEdit
import anystream.ui.forms.SidePanel
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.menuKeys
import anystream.ui.util.scrollsVertically
import anystream.ui.util.takesFocus

/** @param header stays above the [content], which can be scrolled, and [footer] below it. */
@Suppress("ktlint:compose:content-slot-reused")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BottomSheet(
    onDismiss: () -> Unit,
    header: @Composable ColumnScope.() -> Unit = {},
    footer: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalKeyFocus.current.isTelevision) {
        val scroll = rememberScrollState()
        SidePanel(onDismiss, Modifier.menuKeys()) {
            header()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .fadesAtEnds(scroll, colors.surfaceContainer)
                    .scrollsVertically(scroll)
                    .padding(bottom = TV_MARGIN),
            ) {
                content()
            }
            footer()
        }
        return
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.menuKeys(),
        // Half of it would hide some of the choices.
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = colors.surfaceContainer,
        // What is typed has to stay visible.
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.union(WindowInsets.ime) },
    ) {
        header()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .scrollsVertically()
                .padding(bottom = 16.dp),
        ) {
            content()
        }
        footer()
    }
}

/** The start of a [BottomSheet]. */
@Composable
internal fun SheetTitle(
    title: String,
    description: String? = null,
) {
    Column(
        modifier = Modifier.padding(horizontal = Space.l).padding(bottom = Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.xxs),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (!description.isNullOrBlank()) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryLabelColor,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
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
        SheetTitle(card.title, card.subtitle)
        card.actions.forEachIndexed { index, action ->
            MenuRow(
                label = action.label,
                icon = action.icon,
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

internal val PlaylistEdit.icon: ImageVector
    get() = when (this) {
        PlaylistEdit.MOVE_UP -> Icons.Rounded.KeyboardArrowUp
        PlaylistEdit.MOVE_DOWN -> Icons.Rounded.KeyboardArrowDown
        PlaylistEdit.MOVE_TO_TOP -> Icons.Rounded.VerticalAlignTop
        PlaylistEdit.MOVE_TO_END -> Icons.Rounded.VerticalAlignBottom
        PlaylistEdit.REMOVE -> Icons.Rounded.Close
    }

private val MediaCardAction.icon: ImageVector
    get() = when (this) {
        is MediaCardAction.Play -> Icons.Rounded.PlayArrow
        is MediaCardAction.Open -> Icons.AutoMirrored.Rounded.ArrowForward
        is MediaCardAction.SetWatched -> if (isWatched) Icons.Outlined.CheckCircle else Icons.Rounded.VisibilityOff
        is MediaCardAction.SetInWatchlist -> if (isInWatchlist) Icons.Rounded.BookmarkBorder else Icons.Rounded.BookmarkRemove
        is MediaCardAction.SetRating -> Icons.Rounded.Star
        is MediaCardAction.RemoveFromWatching -> Icons.Rounded.Close
        is MediaCardAction.StartOver -> Icons.Rounded.Replay
        is MediaCardAction.EditPlaylist -> edit.icon
    }
