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
package anystream.ui.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.AudiobookResponse
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.chapterTitle
import anystream.ui.audiobook.SkipButton
import anystream.ui.audiobook.SpeedButtons
import anystream.ui.audiobook.playingChapter
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.ComposePlatform
import anystream.ui.util.composePlatform
import anystream.ui.util.takesFocus
import anystream.ui.video.AirPlayButton
import anystream.ui.video.PLAYER_BUTTON_SIZE

private val MAX_CONTROLS_WIDTH = 480.dp

/**
 * The open player. Its cover is drawn by the [MusicSheet], here is only the room for it.
 *
 * @param isStill false while it moves or something covers it.
 */
@Composable
internal fun PlayerLayer(
    player: MusicPlayer,
    state: MusicPlayerState,
    cover: CoverPlace,
    insets: PlayerInsets,
    onClose: () -> Unit,
    onAdd: (MetadataId) -> Unit,
    onAlbumClick: (MetadataId) -> Unit,
    onBookClick: (MetadataId) -> Unit,
    modifier: Modifier = Modifier,
    coverModifier: Modifier = Modifier,
    isStill: Boolean = true,
) {
    val menu = @Composable {
        AirPlaySlot(isStill)
        PlayerMenu(state, onAlbumClick, onBookClick)
    }
    val controls: @Composable ColumnScope.(ControlSizes) -> Unit = { sizes ->
        val book = state.book
        if (book == null) {
            MusicControls(player, state, sizes, onAdd, onAlbumClick)
        } else {
            BookControls(player, state, book, sizes, onBookClick)
        }
    }
    // The tabs below it belong to the panel.
    val inside = modifier.padding(insets.left, insets.top, insets.right, insets.bottom + PLAYER_TABS_HEIGHT)
    if (cover.isAside) {
        Row(inside.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight().then(coverModifier)) { CloseButton("Close player", onClose) }
            Box(Modifier.weight(1f)) {
                // Low windows need all of the height, so the menu is next to it.
                Controls(Arrangement.Center, Modifier.fillMaxHeight().padding(end = PLAYER_TOOLBAR_HEIGHT - PLAYER_MARGIN), controls)
                Column(Modifier.align(Alignment.TopEnd).padding(top = Space.xxs, end = Space.xxs)) {
                    StopButton(player, state)
                    menu()
                }
            }
        }
    } else {
        Column(inside.fillMaxSize()) {
            PlayerToolbar(Modifier.fillMaxWidth()) {
                CloseButton("Close player", onClose)
                Spacer(Modifier.weight(1f))
                menu()
                StopButton(player, state)
            }
            val coverEnd = cover.top + cover.size - insets.top - PLAYER_TOOLBAR_HEIGHT
            Spacer(Modifier.fillMaxWidth().height(coverEnd).then(coverModifier))
            Controls(Arrangement.Top, Modifier.weight(1f).padding(top = Space.xl), controls)
        }
    }
}

/** The button of the system is always in front of everything and doesn't fade, so it is only there while nothing moves. */
@Composable
private fun AirPlaySlot(isStill: Boolean) {
    if (composePlatform != ComposePlatform.IOS) return
    Box(Modifier.size(PLAYER_BUTTON_SIZE)) { if (isStill) AirPlayButton(isVideo = false) }
}

@Composable
private fun PlayerToolbar(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) = Row(
    modifier = modifier.height(PLAYER_TOOLBAR_HEIGHT).padding(horizontal = Space.xxs),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
)

@Composable
internal fun CloseButton(
    label: String,
    onClick: () -> Unit,
) = Box(Modifier.height(PLAYER_TOOLBAR_HEIGHT).padding(start = Space.xxs), contentAlignment = Alignment.Center) {
    ControlButton(Icons.Rounded.KeyboardArrowDown, label, onClick)
}

/** Of the buttons below the seek bar. */
internal enum class ControlSizes(
    val play: Dp,
    val playIcon: Dp,
    val skip: Dp,
    val skipIcon: Dp,
) {
    SMALL(64.dp, 40.dp, 48.dp, 36.dp),
    LARGE(80.dp, 48.dp, 64.dp, 44.dp),
}

/** Only scrolls when the window is too small, otherwise dragging closes the player. */
@Composable
private fun Controls(
    arrangement: Arrangement.Vertical,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.(ControlSizes) -> Unit,
) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val sizes = if (maxWidth < 352.dp || maxHeight < 288.dp) ControlSizes.SMALL else ControlSizes.LARGE
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll, enabled = scroll.canScrollForward || scroll.canScrollBackward)
            .padding(horizontal = PLAYER_MARGIN),
        verticalArrangement = arrangement,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = MAX_CONTROLS_WIDTH), horizontalAlignment = Alignment.CenterHorizontally) { content(sizes) }
    }
}

@Composable
private fun PlayerMenu(
    state: MusicPlayerState,
    onAlbumClick: (MetadataId) -> Unit,
    onBookClick: (MetadataId) -> Unit,
) {
    val track = state.queue.current
    val isMusic = state.book == null
    OverflowMenu(
        groups = listOf(
            MenuGroup(
                if (isMusic) {
                    MenuAction("Go to album", Icons.Rounded.Album) { onAlbumClick(track.albumId) }
                } else {
                    MenuAction("Open details", Icons.Rounded.Info) { onBookClick(track.id) }
                },
            ),
        ),
        title = track.title,
        isFilled = false,
    )
}

@Composable
internal fun ColumnScope.MusicControls(
    player: MusicPlayer,
    state: MusicPlayerState,
    sizes: ControlSizes,
    onAdd: (MetadataId) -> Unit,
    onAlbumClick: (MetadataId) -> Unit,
) {
    val track = state.queue.current
    TrackInfo(track.title, "${track.artist} · ${track.album}", state.message, onLinkClick = { onAlbumClick(track.albumId) }) {
        ControlButton(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to playlist", onClick = { onAdd(track.id) })
    }
    SeekBar(player, Modifier.padding(top = Space.m, bottom = Space.xs))
    ControlRow {
        ShuffleButton(player, state, iconSize = 28.dp)
        ControlButton(
            icon = Icons.Rounded.SkipPrevious,
            label = "Previous track",
            onClick = player::previous,
            size = sizes.skip,
            iconSize = sizes.skipIcon,
        )
        PlayPauseButton(player, state, Modifier.takesFocus(), isLarge = true, size = sizes.play, iconSize = sizes.playIcon)
        ControlButton(
            icon = Icons.Rounded.SkipNext,
            label = "Next track",
            onClick = player::next,
            isEnabled = state.queue.next != null,
            size = sizes.skip,
            iconSize = sizes.skipIcon,
        )
        RepeatButton(player, state, iconSize = 28.dp)
    }
}

@Composable
internal fun ColumnScope.BookControls(
    player: MusicPlayer,
    state: MusicPlayerState,
    content: AudiobookResponse,
    sizes: ControlSizes,
    onBookClick: (MetadataId) -> Unit,
) {
    val book = content.book
    val chapter = player.playingChapter(content)
    TrackInfo(book.title, book.authorNames.ifEmpty { "Open audiobook" }, state.message, onLinkClick = { onBookClick(book.id) })
    if (chapter >= 0) {
        Text(
            text = content.chapterTitle(chapter),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(top = Space.xxs),
        )
    }
    SeekBar(player, Modifier.padding(top = Space.m, bottom = Space.xs))
    ControlRow {
        if (chapter >= 0) ControlButton(Icons.Rounded.SkipPrevious, "Previous chapter", onClick = player::previousChapter, iconSize = 32.dp)
        SkipButton(player, isForward = false, size = sizes.skip, iconSize = sizes.skipIcon)
        PlayPauseButton(player, state, Modifier.takesFocus(), isLarge = true, size = sizes.play, iconSize = sizes.playIcon)
        SkipButton(player, isForward = true, size = sizes.skip, iconSize = sizes.skipIcon)
        if (chapter >= 0) {
            ControlButton(
                icon = Icons.Rounded.SkipNext,
                label = "Next chapter",
                onClick = player::nextChapter,
                isEnabled = chapter < content.chapters.lastIndex,
                iconSize = 32.dp,
            )
        }
    }
    Box(Modifier.padding(top = Space.xs)) { SpeedButtons(content.speed, player::setSpeed) }
}

/** @param link leads to the page of what is playing. */
@Composable
private fun TrackInfo(
    title: String,
    link: String,
    errorMessage: String?,
    onLinkClick: () -> Unit,
    action: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = link,
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryLabelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(Corners.small)
                    .clickable(role = Role.Button, onClick = onLinkClick)
                    .heightIn(min = 48.dp)
                    .wrapContentHeight(),
            )
            if (errorMessage != null) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        action()
    }
}

@Composable
private fun ControlRow(content: @Composable RowScope.() -> Unit) =
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
