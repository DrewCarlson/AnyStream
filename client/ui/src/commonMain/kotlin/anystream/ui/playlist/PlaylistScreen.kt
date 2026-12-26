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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.presentation.home.HomePin
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.description
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistSharingModel
import anystream.ui.components.DeleteDialog
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MENU_LABEL
import anystream.ui.components.MediaImage
import anystream.ui.components.MediaMenu
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MessageBar
import anystream.ui.components.OverflowMenu
import anystream.ui.components.PosterCover
import anystream.ui.components.ScreenHeader
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonList
import anystream.ui.components.WatchedOverlay
import anystream.ui.components.opensMenu
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_play
import anystream.ui.home.menuAction
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.contentWidth
import anystream.ui.music.rowMotion
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusHighlight
import anystream.ui.util.focusShape
import anystream.ui.util.hasWideDetails
import anystream.ui.util.keepsFocus
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize
import org.jetbrains.compose.resources.painterResource

@Composable
fun PlaylistScreen(
    model: PlaylistScreenModel,
    onPlayClick: (mediaLinkId: MediaLinkId, playlistId: UserListId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loaded = model as? PlaylistScreenModel.Loaded
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.contentWidth()) {
            ScreenHeader(
                title = loaded?.name.orEmpty(),
                onBackClick = onBackClick,
                subtitle = loaded?.run {
                    listOfNotNull(if (cards.size == 1) "1 title" else "${cards.size} titles", sharing.label).joinToString(" · ")
                },
            ) {
                if (loaded != null) {
                    PlaylistOptions(
                        name = loaded.name,
                        isFirst = loaded.cards.isEmpty(),
                        onRename = loaded.onRename,
                        onDelete = loaded.onDelete,
                        homePin = loaded.homePin,
                        sharing = loaded.sharing,
                    )
                }
            }
            when (model) {
                PlaylistScreenModel.Loading -> Skeleton {
                    SkeletonList(minColumnWidth = 600.dp, pictureWidth = 128.dp, aspectRatio = 16f / 9f)
                }

                PlaylistScreenModel.NotFound -> EmptyState(
                    message = "This playlist doesn't exist anymore.",
                    icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                    actionLabel = "Go back",
                    onAction = onBackClick,
                )

                is PlaylistScreenModel.LoadingFailed -> ErrorState(model.message, model.onRetry)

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
        EmptyState(
            message = if (model.sharing.canEdit) "Add movies, shows and episodes from their pages." else NOTHING_SHARED,
            icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
        )
        return
    }
    var menuId by remember { mutableStateOf<MetadataId?>(null) }
    val isWide = hasWideDetails
    val state = rememberLazyListState()
    LazyColumn(
        state = state,
        modifier = Modifier.scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
    ) {
        if (isWide || model.play != null) {
            item(key = "header") {
                Row(
                    modifier = Modifier.padding(start = screenMargin, top = Space.xxs, end = screenEndMargin, bottom = Space.s),
                    horizontalArrangement = Arrangement.spacedBy(Space.l),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isWide) PosterCover(model.cards.map(MediaCardModel::titleId).distinct(), Modifier.width(windowSize.stillWidth))
                    model.play?.let { PlayButton(it, onPlayClick) }
                }
            }
        }
        itemsIndexed(model.cards, key = { _, card -> card.metadataId.value }, contentType = { _, _ -> "title" }) { index, card ->
            PlaylistRow(
                card = card,
                onClick = { card.mediaLinkId?.let(onPlayClick) ?: onMetadataClick(card.metadataId) },
                onMenuClick = { menuId = card.metadataId },
                isFirst = index == 0 && model.play == null,
                modifier = Modifier.rowMotion(),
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
) {
    Button(
        onClick = { onPlayClick(play.mediaLinkId) },
        colors = ButtonDefaults.buttonColors(contentColor = Color.White),
        modifier = Modifier.focusHighlight(isFirst = true),
    ) {
        Icon(painterResource(Res.drawable.ic_play), contentDescription = null, modifier = Modifier.size(20.dp))
        Text(play.label, Modifier.padding(start = Space.xs))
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
            .playsWithKey(onClick.takeIf { hasFile })
            .opensMenu(onMenuClick)
            .focusShape(Corners.small)
            .combinedClickable(
                onClickLabel = if (hasFile) "Play" else "Open details",
                role = Role.Button,
                onLongClickLabel = MENU_LABEL,
                onLongClick = onMenuClick,
                onClick = onClick,
            ).semantics { card.state?.description?.let { stateDescription = it } }
            .padding(start = screenMargin, top = Space.xs, end = screenEndMargin, bottom = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(128.dp).aspectRatio(16f / 9f).clip(Corners.small)) {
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
    }
}

/** In a playlist of somebody else, which can have titles that the user doesn't see. */
internal const val NOTHING_SHARED = "There's nothing you can watch in this playlist yet."

/** @param isFirst whether the focus starts here. */
@Composable
internal fun PlaylistOptions(
    name: String,
    isFirst: Boolean,
    onRename: (name: String) -> Unit,
    onDelete: () -> Unit,
    homePin: HomePin? = null,
    download: MenuAction? = null,
    sharing: PlaylistSharingModel = PlaylistSharingModel(),
) {
    var isRenaming by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    var isLeaving by remember { mutableStateOf(false) }
    OverflowMenu(
        groups = listOf(
            MenuGroup(
                MenuAction("Rename", Icons.Rounded.Edit) { isRenaming = true }.takeIf { sharing.isOwn },
                MenuAction("Share", Icons.Rounded.PersonAdd, onClick = sharing.onShare).takeIf { sharing.isOwn },
                homePin?.menuAction(),
                download,
            ),
            if (sharing.isOwn) {
                MenuGroup(MenuAction("Delete", Icons.Rounded.Delete, isDestructive = true) { isDeleting = true })
            } else {
                MenuGroup(MenuAction("Leave playlist", Icons.AutoMirrored.Rounded.Logout, isDestructive = true) { isLeaving = true })
            },
        ),
        label = "Playlist options",
        isFilled = false,
        isFirst = isFirst,
    )
    if (isRenaming) {
        PlaylistNameDialog("Rename playlist", "Rename", onRename, onDismiss = { isRenaming = false }, name = name)
    }
    if (isDeleting) {
        DeleteDialog(
            name = name,
            text = "The titles stay in your library.",
            onDelete = onDelete,
            onDismiss = { isDeleting = false },
        )
    }
    if (isLeaving) {
        DeleteDialog(
            name = name,
            text = "You can only rejoin if the owner shares it with you again.",
            onDelete = sharing.onLeave,
            onDismiss = { isLeaving = false },
            verb = "Leave",
        )
    }
    sharing.people?.let { PlaylistPeople(it) }
}
