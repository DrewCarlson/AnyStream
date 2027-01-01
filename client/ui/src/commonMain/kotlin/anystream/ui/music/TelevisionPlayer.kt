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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.window.Dialog
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import anystream.presentation.music.AddToMusicPlaylistModel
import anystream.ui.components.BottomSheet
import anystream.ui.components.SheetTitle
import anystream.ui.forms.SidePanel
import anystream.ui.music.visualizer.VisualSettings
import anystream.ui.music.visualizer.Visualizer
import anystream.ui.platform.formDialogProperties
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.arrowKeys
import anystream.ui.util.isOk
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.takesFocus
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

private enum class PlayerView { ART, VISUAL, FULL }

@Composable
internal fun TelevisionPlayer(
    player: MusicPlayer,
    state: MusicPlayerState,
    adding: AddToMusicPlaylistModel,
    onAlbumClick: (MetadataId) -> Unit,
    onBookClick: (MetadataId) -> Unit,
    onClose: () -> Unit,
) {
    var view by rememberSaveable { mutableStateOf(PlayerView.ART) }
    var settings by remember { mutableStateOf(false) }
    var panel by remember(state.book != null) { mutableStateOf<PlayerTab?>(null) }

    fun back() {
        if (view == PlayerView.FULL) view = PlayerView.VISUAL else onClose()
    }

    Dialog(onDismissRequest = ::back, properties = formDialogProperties()) {
        TelevisionStage(
            player,
            state,
            view,
            onView = { view = it },
            onSettings = { settings = true },
            onPanel = { panel = it },
            onAdd = adding.onAdd,
            onAlbumClick = onAlbumClick,
            onBookClick = onBookClick,
            onClose = onClose,
        )
        AddToMusicPlaylist(adding)
        if (settings) VisualSettings(player.visuals) { settings = false }
        panel?.let { PlayerPanel(player, state, it) { panel = null } }
    }
}

@Composable
private fun TelevisionStage(
    player: MusicPlayer,
    state: MusicPlayerState,
    view: PlayerView,
    onView: (PlayerView) -> Unit,
    onSettings: () -> Unit,
    onPanel: (PlayerTab) -> Unit,
    onAdd: (MetadataId) -> Unit,
    onAlbumClick: (MetadataId) -> Unit,
    onBookClick: (MetadataId) -> Unit,
    onClose: () -> Unit,
) {
    val track = state.queue.current
    val full = view == PlayerView.FULL
    var controlsVisible by remember(full) { mutableStateOf(true) }
    val visual = view != PlayerView.ART
    val reduced = prefersReducedMotion()
    val duration = if (reduced) 0 else 350
    val progress by animateFloatAsState(if (full) 1f else 0f, tween(duration), label = "Stage size")
    val cover = rememberCoverColors(track.coverId)
    val background by animateColorAsState(cover.background, tween(duration * 2), label = "Album color")
    val awake = state.isPlaying && player.visuals.keepsScreenOn
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .arrowKeys()
            .background(Brush.linearGradient(listOf(background, colors.background)))
            .then(if (awake) Modifier.keepScreenOn() else Modifier),
    ) {
        val margin = maxWidth * .055f
        val bottom = maxHeight * .06f
        val controlsWidth = maxWidth / 2 - margin
        val sizes = if (maxWidth < 850.dp || maxHeight < 500.dp) ControlSizes.SMALL else ControlSizes.LARGE
        val side = minOf(maxWidth * .38f, maxHeight * .68f)
        val top = (maxHeight - side) / 2 + 12.dp
        val left = (maxWidth / 2 - side) / 2
        AnimatedVisibility(
            visible = !full,
            enter = fadeIn(tween(duration)),
            exit = fadeOut(tween(duration / 2)),
        ) {
            Box(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = margin, vertical = Space.m),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CloseButton("Close player", onClose)
                    Text("Now playing", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { onView(if (visual) PlayerView.ART else PlayerView.VISUAL) }) {
                        Icon(if (visual) Icons.Rounded.Album else Icons.Rounded.Equalizer, null)
                        Spacer(Modifier.width(Space.s))
                        Text(if (visual) "Album art" else "Visualizer")
                    }
                    ControlButton(Icons.Rounded.Tune, "Visualizer settings", onSettings)
                    if (visual) ControlButton(Icons.Rounded.Fullscreen, "Full screen", onClick = { onView(PlayerView.FULL) })
                    ControlButton(Icons.Rounded.Stop, if (state.book == null) "Stop music" else "Stop playing", player::stop)
                }
                Column(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = margin, top = 72.dp, bottom = Space.l)
                        .width(controlsWidth)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val book = state.book
                    if (book == null) {
                        MusicControls(player, state, sizes, onAdd, onAlbumClick)
                    } else {
                        BookControls(player, state, book, sizes, onBookClick)
                    }
                    Row(Modifier.fillMaxWidth().padding(top = Space.l), horizontalArrangement = Arrangement.SpaceEvenly) {
                        state.tabs.forEach { tab -> TextButton(onClick = { onPanel(tab) }) { Text(tab.label) } }
                    }
                }
            }
        }
        if (!visual || progress == 0f) {
            Crossfade(
                track.coverId,
                modifier = Modifier.offset(left, top).size(side).clip(RoundedCornerShape(16.dp)),
                animationSpec = tween(duration),
                label = "Cover",
            ) {
                Cover(it, Modifier.fillMaxSize(), PLAYER_COVER_WIDTH)
            }
        }
        // Resize one canvas, preserving the history, color drift and motion across the transition.
        Box(
            Modifier
                .offset(lerp(left, 0.dp, progress), lerp(top, 0.dp, progress))
                .size(lerp(side, maxWidth, progress), lerp(side, maxHeight, progress))
                .clip(RoundedCornerShape(16.dp * (1 - progress))),
        ) {
            AnimatedVisibility(visible = visual, enter = fadeIn(tween(duration)), exit = fadeOut(tween(duration))) {
                Visualizer(
                    player,
                    state.isPlaying && !state.isLoading,
                    fullScreen = full && progress == 1f,
                    controlsVisible = controlsVisible,
                )
            }
        }
        AnimatedVisibility(
            visible = full,
            enter = fadeIn(tween(duration)) + slideInVertically(tween(duration)) { it / 24 },
            exit = fadeOut(tween(duration / 2)) + slideOutVertically(tween(duration / 2)) { it / 24 },
        ) {
            TrackOverlay(
                player,
                state,
                duration,
                modifier = Modifier.padding(start = margin, bottom = bottom),
                onControlsVisible = { controlsVisible = it },
                onClose = { onView(PlayerView.ART) },
            )
        }
    }
}

/** The track stays visible. Only the remote controls and their part of the card time out. */
@Composable
private fun TrackOverlay(
    player: MusicPlayer,
    state: MusicPlayerState,
    duration: Int,
    onControlsVisible: (Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf(true) }
    var activity by remember { mutableIntStateOf(0) }
    var wakeKey by remember { mutableStateOf<Key?>(null) }
    val play = remember { FocusRequester() }
    LaunchedEffect(shown, onControlsVisible) {
        // Leave time for the controls throughout the fade without reducing scene detail.
        if (shown) play.requestFocus() else delay(duration.toLong())
        onControlsVisible(shown)
    }
    LaunchedEffect(activity) {
        delay(4.seconds)
        shown = false
    }
    Box(
        modifier.fillMaxSize().onPreviewKeyEvent { event ->
            val key = event.key
            if (event.type == KeyEventType.KeyDown) {
                activity++
                if (!shown) {
                    shown = true
                    if (key.isOk || key == Key.DirectionLeft || key == Key.DirectionRight ||
                        key == Key.DirectionUp || key == Key.DirectionDown
                    ) {
                        wakeKey = key
                    }
                }
            }
            val consumed = key == wakeKey
            if (consumed && event.type == KeyEventType.KeyUp) wakeKey = null
            consumed
        },
        contentAlignment = Alignment.BottomStart,
    ) {
        if (!shown) Box(Modifier.fillMaxSize().takesFocus().focusable())
        val background = Color.Black.copy(alpha = .62f)
        val end = if (shown) 0.dp else 12.dp
        Row(verticalAlignment = Alignment.CenterVertically) {
            Crossfade(
                state.queue.current,
                modifier = Modifier.width(268.dp).height(64.dp).background(background, RoundedCornerShape(12.dp, end, end, 12.dp)),
                animationSpec = tween(duration),
                label = "Now playing",
            ) { TrackBadge(it) }
            AnimatedVisibility(shown, enter = fadeIn(tween(duration / 2)), exit = fadeOut(tween(duration))) {
                Row(
                    Modifier.height(64.dp).background(background, RoundedCornerShape(0.dp, 12.dp, 12.dp, 0.dp)).padding(end = Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BarButtons(player, state, Modifier.focusRequester(play), onClose)
                }
            }
        }
    }
}

@Composable
private fun TrackBadge(track: MusicTrack) {
    Row(
        Modifier.fillMaxSize().padding(horizontal = Space.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Cover(track.coverId, Modifier.size(44.dp))
        Column {
            Text(
                track.title,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                track.artist,
                color = Color.White.copy(alpha = .78f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PlayerPanel(
    player: MusicPlayer,
    state: MusicPlayerState,
    tab: PlayerTab,
    onClose: () -> Unit,
) {
    if (tab == PlayerTab.UP_NEXT) {
        BottomSheet(onClose) {
            UpcomingTracks(state.queue, player::jumpTo, player::removeAt, player::moveTo)
        }
        return
    }
    val content = remember { PanelContent() }
    val track = state.queue.current
    LaunchedEffect(tab, track) {
        when (tab) {
            PlayerTab.LYRICS -> content.updateLyrics(track.mediaLinkId, player::findLyrics)
            PlayerTab.RELATED -> content.updateRelated(track.id, player::findRelated)
            else -> Unit
        }
    }
    SidePanel(onClose, Modifier.arrowKeys()) {
        SheetTitle(tab.label)
        TabContent(tab, player, state, content, { colors.surfaceContainer }, isShown = true)
    }
}
