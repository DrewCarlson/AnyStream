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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.presentation.music.RepeatMode
import anystream.presentation.music.rememberLyrics
import anystream.ui.LocalAppGraph
import anystream.ui.audiobook.BookPlayer
import anystream.ui.audiobook.SkipButton
import anystream.ui.components.BottomSheet
import anystream.ui.components.MediaImage
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.isShortWindow
import anystream.ui.util.leavesUpAndDown
import anystream.ui.util.listWidth
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize
import anystream.util.formatted
import kotlin.time.Duration

private val BarColor = Color(0xFF1F222A)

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
    val isWide = windowSize >= WindowSize.MEDIUM
    var isSheetOpen by rememberSaveable { mutableStateOf(false) }
    var isQueueOpen by rememberSaveable { mutableStateOf(false) }
    Surface(color = BarColor, contentColor = Color.White, modifier = modifier.fillMaxWidth()) {
        Column {
            BarProgress(player)
            Row(
                modifier = Modifier.height(60.dp).padding(start = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClickLabel = "Show the player", role = Role.Button) { isSheetOpen = true }
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(track.coverId, 44.dp)
                    Column {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = state.errorMessage ?: track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.errorMessage == null) SecondaryLabelColor else MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (state.errorMessage == null) {
                                Modifier
                            } else {
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            },
                        )
                    }
                }
                if (book == null) {
                    if (isWide) ShuffleButton(player, state)
                    ControlButton(Icons.Default.SkipPrevious, "Previous track", onClick = player::previous)
                    PlayPauseButton(player, state)
                    ControlButton(Icons.Default.SkipNext, "Next track", isEnabled = state.queue.next != null, onClick = player::next)
                    if (isWide) RepeatButton(player, state)
                } else {
                    SkipButton(player, isForward = false)
                    PlayPauseButton(player, state)
                    SkipButton(player, isForward = true)
                }
                if (isWide) {
                    ControlButton(Icons.Default.Close, if (book == null) "Stop the music" else "Close the player", onClick = player::stop)
                }
            }
        }
    }
    if (isQueueOpen && book == null) QueueSheet(player, state.queue, onDismiss = { isQueueOpen = false })
    if (isSheetOpen) {
        BottomSheet(onDismiss = { isSheetOpen = false }) {
            if (book == null) {
                NowPlaying(
                    player = player,
                    state = state,
                    onAlbumClick = {
                        isSheetOpen = false
                        onAlbumClick(it)
                    },
                    onQueueClick = {
                        isSheetOpen = false
                        isQueueOpen = true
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

/** On its own, as only this changes all the time. */
@Composable
private fun BarProgress(player: MusicPlayer) {
    val progress by player.progress.collectAsState()
    LinearProgressIndicator(
        progress = { progress.fraction },
        drawStopIndicator = {},
        gapSize = 0.dp,
        // The player has a slider that tells it.
        modifier = Modifier.fillMaxWidth().height(2.dp).clearAndSetSemantics {},
    )
}

private val MusicProgress.fraction: Float
    get() = if (duration > Duration.ZERO) (position / duration).toFloat().coerceIn(0f, 1f) else 0f

@Composable
private fun NowPlaying(
    player: MusicPlayer,
    state: MusicPlayerState,
    onAlbumClick: (MetadataId) -> Unit,
    onQueueClick: () -> Unit,
) {
    val track = state.queue.current
    var showsLyrics by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (showsLyrics) {
            val progress by player.progress.collectAsState()
            LyricsView(
                state = rememberLyrics(LocalAppGraph.current.client.music, track.mediaLinkId),
                progress = { progress.position },
                onSeek = player::seekTo,
                modifier = Modifier.listWidth().height(if (isShortWindow) 180.dp else 360.dp),
            )
        } else {
            Cover(track.coverId, if (isShortWindow) 140.dp else 220.dp)
        }
        Text(
            text = track.title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp).semantics { heading() },
        )
        TextButton(onClick = { onAlbumClick(track.albumId) }) {
            Text("${track.artist} · ${track.album}", textAlign = TextAlign.Center)
        }
        state.errorMessage?.let {
            Text(
                text = it,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        SeekBar(player, Modifier.widthIn(max = 480.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShuffleButton(player, state)
            ControlButton(Icons.Default.SkipPrevious, "Previous track", onClick = player::previous)
            PlayPauseButton(player, state, Modifier.takesFocus())
            ControlButton(Icons.Default.SkipNext, "Next track", isEnabled = state.queue.next != null, onClick = player::next)
            RepeatButton(player, state)
        }
        TextButton(onClick = onQueueClick) { Text("Up next") }
        TextButton(onClick = { showsLyrics = !showsLyrics }) { Text(if (showsLyrics) "Hide lyrics" else "Show lyrics") }
        TextButton(onClick = player::stop) { Text("Stop the music") }
    }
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
        Slider(
            value = fraction,
            onValueChange = { dragged = it },
            onValueChangeFinished = {
                dragged?.let { player.seekTo(progress.duration * it.toDouble()) }
                dragged = null
            },
            enabled = progress.duration > Duration.ZERO,
            modifier = Modifier.leavesUpAndDown().semantics {
                contentDescription = "Position"
                stateDescription = "${position.formatted()} of ${progress.duration.formatted()}"
            },
        )
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(position.formatted(), style = MaterialTheme.typography.bodySmall)
            Text(progress.duration.formatted(), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun PlayPauseButton(
    player: MusicPlayer,
    state: MusicPlayerState,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = player::togglePlaying, modifier = modifier) {
        if (state.isLoading) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.dp,
                modifier = Modifier.size(24.dp).semantics { contentDescription = "Pause" },
            )
        } else {
            Icon(
                imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (state.isPlaying) "Pause" else "Play",
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

@Composable
private fun ShuffleButton(
    player: MusicPlayer,
    state: MusicPlayerState,
) {
    val isShuffled = state.queue.isShuffled
    ControlButton(
        icon = Icons.Default.Shuffle,
        label = "Shuffle",
        status = if (isShuffled) "On" else "Off",
        isActive = isShuffled,
        onClick = { player.setShuffled(!isShuffled) },
    )
}

@Composable
private fun RepeatButton(
    player: MusicPlayer,
    state: MusicPlayerState,
) {
    val repeat = state.queue.repeat
    ControlButton(
        icon = if (repeat == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
        label = "Repeat",
        status = when (repeat) {
            RepeatMode.OFF -> "Off"
            RepeatMode.ALL -> "All"
            RepeatMode.ONE -> "This track"
        },
        isActive = repeat != RepeatMode.OFF,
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
) {
    IconButton(
        onClick = { if (isEnabled) onClick() },
        // A remote control would lose its place at the last track.
        enabled = isEnabled || LocalKeyFocus.current.isShown,
        modifier = Modifier.semantics {
            if (status != null) stateDescription = status
            if (!isEnabled) disabled()
        },
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = when {
                !isEnabled -> SecondaryLabelColor.copy(alpha = 0.4f)
                isActive -> MaterialTheme.colorScheme.primary
                else -> Color.White
            },
        )
    }
}

@Composable
internal fun Cover(
    coverId: MetadataId?,
    size: Dp,
) {
    val images = LocalImageProvider.current
    MediaImage(
        urls = remember(coverId) { listOfNotNull(coverId?.let { images.url("poster", it, if (size > 100.dp) 600 else 300) }) },
        title = "",
        modifier = Modifier.size(size).clip(RoundedCornerShape(6.dp)),
    )
}
