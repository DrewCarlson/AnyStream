/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.presentation.music.RepeatMode
import anystream.presentation.music.produceAddToMusicPlaylist
import anystream.presentation.music.rememberLyrics
import anystream.ui.LocalAppGraph
import anystream.ui.audiobook.BookPlayer
import anystream.ui.audiobook.SkipButton
import anystream.ui.components.BottomSheet
import anystream.ui.components.MediaImage
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.components.ThinSlider
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.focusShape
import anystream.ui.util.isShortWindow
import anystream.ui.util.leavesUpAndDown
import anystream.ui.util.listWidth
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize
import anystream.util.formatted
import kotlin.time.Duration

private val BarColor = colors.surfaceContainer

/** What is playing, shown below every screen while there is music or a book. */
@Composable
internal fun MusicBar(
    player: MusicPlayer,
    state: MusicPlayerState,
    onAlbumClick: (MetadataId) -> Unit,
    onBookClick: (MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = state.queue.current
    val book = state.book
    var isSheetOpen by rememberSaveable { mutableStateOf(false) }
    val awake = LocalKeyFocus.current.isTelevision && state.isPlaying && player.visuals.keepsScreenOn
    Surface(color = BarColor, contentColor = Color.White, modifier = (if (awake) modifier.keepScreenOn() else modifier).fillMaxWidth()) {
        Column {
            // The opaque TV player covers this window. Keep the bar's footprint without ticking behind it.
            if (isSheetOpen && LocalKeyFocus.current.isTelevision) Spacer(Modifier.height(2.dp)) else BarProgress(player)
            Row(
                modifier = Modifier.height(64.dp).padding(start = Space.xs, end = Space.xxs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .focusShape(Corners.small)
                        .clickable(onClickLabel = "Show player", role = Role.Button) { isSheetOpen = true }
                        .padding(Space.xxs),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(track.coverId, Modifier.size(48.dp))
                    Column {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = state.message ?: track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.message == null) SecondaryLabelColor else MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (state.message == null) {
                                Modifier
                            } else {
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            },
                        )
                    }
                }
                BarButtons(player, state)
            }
        }
    }
    if (isSheetOpen && LocalKeyFocus.current.isTelevision) {
        TelevisionPlayer(
            adding = produceAddToMusicPlaylist(LocalAppGraph.current.client),
            player = player,
            state = state,
            onAlbumClick = {
                isSheetOpen = false
                onAlbumClick(it)
            },
            onBookClick = {
                isSheetOpen = false
                onBookClick(it)
            },
            onClose = { isSheetOpen = false },
        )
    } else if (isSheetOpen) {
        BottomSheet(onDismiss = { isSheetOpen = false }) {
            if (book == null) {
                NowPlaying(
                    player = player,
                    state = state,
                    onAlbumClick = {
                        isSheetOpen = false
                        onAlbumClick(it)
                    },
                )
            } else {
                BookPlayer(
                    player = player,
                    state = state,
                    content = book,
                    onBookClick = {
                        isSheetOpen = false
                        onBookClick(it)
                    },
                )
            }
        }
    }
}

@Composable
internal fun RowScope.BarButtons(
    player: MusicPlayer,
    state: MusicPlayerState,
    modifier: Modifier = Modifier,
    onCloseVisualizer: (() -> Unit)? = null,
) {
    val isMusic = state.book == null
    val isWide = onCloseVisualizer != null || windowSize >= WindowSize.MEDIUM
    if (isMusic) {
        // Phones have room for the title instead, the player has every button.
        if (isWide) {
            ShuffleButton(player, state)
            ControlButton(Icons.Rounded.SkipPrevious, "Previous track", onClick = player::previous)
        }
        PlayPauseButton(player, state, modifier)
        ControlButton(Icons.Rounded.SkipNext, "Next track", isEnabled = state.queue.next != null, onClick = player::next)
        if (isWide) RepeatButton(player, state)
    } else {
        SkipButton(player, isForward = false)
        PlayPauseButton(player, state, modifier)
        if (isWide) SkipButton(player, isForward = true)
    }
    if (onCloseVisualizer == null) {
        StopButton(player, state)
    } else {
        ControlButton(Icons.Rounded.Close, "Close visualizer", onClick = onCloseVisualizer)
    }
}

@Composable
internal fun StopButton(
    player: MusicPlayer,
    state: MusicPlayerState,
) = ControlButton(Icons.Rounded.Close, if (state.book == null) "Stop music" else "Stop playing", onClick = player::stop)

/** Only drawn again when the position changes. */
@Composable
internal fun BarProgress(
    player: MusicPlayer,
    modifier: Modifier = Modifier,
) {
    val progress = player.progress.collectAsState()
    LinearProgressIndicator(
        progress = { progress.value.fraction },
        drawStopIndicator = {},
        gapSize = 0.dp,
        // The player has a slider that tells it.
        modifier = modifier.fillMaxWidth().height(2.dp).clearAndSetSemantics {},
    )
}

private val MusicProgress.fraction: Float
    get() = if (duration > Duration.ZERO) (position / duration).toFloat().coerceIn(0f, 1f) else 0f

@Composable
private fun NowPlaying(
    player: MusicPlayer,
    state: MusicPlayerState,
    onAlbumClick: (MetadataId) -> Unit,
) {
    val track = state.queue.current
    var showsLyrics by rememberSaveable { mutableStateOf(false) }
    PlayerLayout(
        isPictureAside = isShortWindow && !showsLyrics,
        picture = {
            if (showsLyrics) {
                val progress by player.progress.collectAsState()
                LyricsView(
                    state = rememberLyrics(LocalAppGraph.current.client.music, track.mediaLinkId, player::findStoredLyrics),
                    progress = { player.lyricsPosition(progress.position) },
                    playing = state.isPlaying && !state.isLoading,
                    onSeek = player::seekTo,
                    modifier = Modifier.listWidth().height(if (isShortWindow) 180.dp else 360.dp),
                )
            } else {
                LargeCover(track.coverId)
            }
        },
    ) {
        PlayerTitle(track.title, "${track.artist} · ${track.album}", state.message, onLinkClick = { onAlbumClick(track.albumId) })
        SeekBar(player, Modifier.widthIn(max = 480.dp))
        PlayerButtons {
            ShuffleButton(player, state)
            ControlButton(Icons.Rounded.SkipPrevious, "Previous track", onClick = player::previous)
            PlayPauseButton(player, state, Modifier.takesFocus(), isLarge = true)
            ControlButton(Icons.Rounded.SkipNext, "Next track", isEnabled = state.queue.next != null, onClick = player::next)
            RepeatButton(player, state)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            ControlButton(
                icon = Icons.Rounded.Lyrics,
                label = "Lyrics",
                status = if (showsLyrics) "On" else "Off",
                isActive = showsLyrics,
                onClick = { showsLyrics = !showsLyrics },
            )
            ControlButton(Icons.Rounded.Stop, "Stop music", onClick = player::stop)
        }
    }
    UpcomingTracks(state.queue, onPlay = player::jumpTo, onRemove = player::removeAt, onMove = player::moveTo)
}

@Composable
internal fun SeekBar(
    player: MusicPlayer,
    modifier: Modifier = Modifier,
) {
    val progress by player.progress.collectAsState()
    // The music only follows once the slider is released.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val fraction = dragged ?: progress.fraction
    val position = progress.duration * fraction.toDouble()
    Column(modifier) {
        ThinSlider(
            value = fraction,
            onValueChange = { dragged = it },
            onValueChangeFinished = {
                dragged?.let { player.seekTo(progress.duration * it.toDouble()) }
                dragged = null
            },
            isEnabled = progress.duration > Duration.ZERO,
            modifier = Modifier.leavesUpAndDown().semantics {
                contentDescription = "Position"
                stateDescription = "${position.formatted()} of ${progress.duration.formatted()}"
            },
        )
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.SpaceBetween) {
            TimeLabel(position)
            TimeLabel(progress.duration)
        }
    }
}

@Composable
private fun TimeLabel(time: Duration) {
    Text(time.formatted(), style = MaterialTheme.typography.bodySmall, color = SecondaryLabelColor)
}

/** @param isLarge as the main button of the player. */
@Composable
internal fun PlayPauseButton(
    player: MusicPlayer,
    state: MusicPlayerState,
    modifier: Modifier = Modifier,
    isLarge: Boolean = false,
    size: Dp = if (isLarge) 64.dp else 48.dp,
    iconSize: Dp = if (isLarge) 40.dp else 32.dp,
) {
    IconButton(
        onClick = player::togglePlaying,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (isLarge) Color.White else Color.Transparent,
            contentColor = if (isLarge) Color.Black else Color.White,
        ),
        modifier = modifier.size(size),
    ) {
        if (state.isLoading) {
            CircularProgressIndicator(
                color = LocalContentColor.current,
                strokeWidth = 2.dp,
                modifier = Modifier.size(24.dp).semantics { contentDescription = "Pause" },
            )
        } else {
            Icon(
                imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (state.isPlaying) "Pause" else "Play",
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

@Composable
internal fun ShuffleButton(
    player: MusicPlayer,
    state: MusicPlayerState,
    iconSize: Dp = 24.dp,
) {
    val isShuffled = state.queue.isShuffled
    ControlButton(
        icon = Icons.Rounded.Shuffle,
        label = "Shuffle",
        status = if (isShuffled) "On" else "Off",
        isActive = isShuffled,
        iconSize = iconSize,
        onClick = { player.setShuffled(!isShuffled) },
    )
}

@Composable
internal fun RepeatButton(
    player: MusicPlayer,
    state: MusicPlayerState,
    iconSize: Dp = 24.dp,
) {
    val repeat = state.queue.repeat
    ControlButton(
        icon = if (repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
        label = "Repeat",
        status = when (repeat) {
            RepeatMode.OFF -> "Off"
            RepeatMode.ALL -> "All"
            RepeatMode.ONE -> "This track"
        },
        isActive = repeat != RepeatMode.OFF,
        iconSize = iconSize,
        onClick = { player.setRepeat(repeat.next()) },
    )
}

@Composable
internal fun ControlButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    isEnabled: Boolean = true,
    isActive: Boolean = false,
    status: String? = null,
    size: Dp = Dp.Unspecified,
    iconSize: Dp = 24.dp,
) {
    IconButton(
        onClick = { if (isEnabled) onClick() },
        // A remote control would lose its place at the last track.
        enabled = isEnabled || LocalKeyFocus.current.isShown,
        modifier = Modifier.size(size).semantics {
            if (status != null) stateDescription = status
            if (!isEnabled) disabled()
        },
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            modifier = Modifier.size(iconSize),
            tint = when {
                !isEnabled -> SecondaryLabelColor.copy(alpha = 0.4f)
                isActive -> MaterialTheme.colorScheme.primary
                else -> Color.White
            },
        )
    }
}

/** @param imageWidth of the picture in pixels. */
@Composable
internal fun Cover(
    coverId: MetadataId?,
    modifier: Modifier = Modifier,
    imageWidth: Int = 300,
) {
    val images = LocalImageProvider.current
    MediaImage(
        urls = remember(coverId, imageWidth) { listOfNotNull(coverId?.let { images.url("poster", it, imageWidth) }) },
        title = "",
        modifier = modifier.clip(Corners.small),
    )
}
