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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.AudiobookResponse
import anystream.presentation.audiobook.chapterTitle
import anystream.presentation.music.RelatedTracks
import anystream.presentation.music.message
import anystream.presentation.music.rememberLyrics
import anystream.presentation.music.rememberRelatedTracks
import anystream.ui.LocalAppGraph
import anystream.ui.audiobook.ChapterRow
import anystream.ui.audiobook.SleepChoice
import anystream.ui.audiobook.playingChapter
import anystream.ui.components.MenuAction
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.listWidth

/** The tabs that there are for what is playing. */
private val MusicPlayerState.tabs: List<PlayerTab>
    get() = when {
        book == null -> listOf(PlayerTab.UP_NEXT, PlayerTab.LYRICS, PlayerTab.RELATED)
        book.chapters.isEmpty() -> listOf(PlayerTab.SLEEP_TIMER)
        else -> listOf(PlayerTab.CHAPTERS, PlayerTab.SLEEP_TIMER)
    }

/**
 * The tabs at the end of the player, and what they show once they are pulled up. Then the cover and title are above them.
 *
 * @param background of the cover, only read while drawing.
 * @param slideModifier pulls the panel up and down.
 */
@Composable
internal fun PanelLayer(
    sheet: MusicSheetState,
    player: MusicPlayer,
    state: MusicPlayerState,
    insets: PlayerInsets,
    background: () -> Color,
    modifier: Modifier = Modifier,
    slideModifier: Modifier = Modifier,
) {
    val panel = sheet.panel
    val isVisible by remember(panel) { derivedStateOf { panel.progress > 0.001f } }
    val tab = sheet.tab.takeIf { it in state.tabs } ?: state.tabs.first()
    Column(modifier.padding(start = insets.left, top = insets.top, end = insets.right)) {
        // Hidden buttons would still take the touches for those of the player.
        if (isVisible) {
            PanelToolbar(
                player = player,
                state = state,
                onClose = { panel.isOpen = false },
                modifier = slideModifier.graphicsLayer { alpha = panel.progress },
            )
        } else {
            Spacer(Modifier.height(PLAYER_TOOLBAR_HEIGHT))
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .graphicsLayer {
                    // Closed, only the tabs are above the lower edge of the window.
                    val hidden = size.height - (PLAYER_TABS_HEIGHT + insets.bottom).toPx()
                    translationY = (1 - panel.progress) * hidden.coerceAtLeast(0f)
                    shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
                    clip = true
                }.drawBehind { drawRect(background(), alpha = (panel.progress * 2).coerceAtMost(1f)) }
                .padding(bottom = insets.bottom),
        ) {
            PlayerTabs(state.tabs, selected = tab.takeIf { panel.isOpen }, onSelect = sheet::openTab, modifier = slideModifier)
            Box(
                contentAlignment = Alignment.TopCenter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = panel.progress }
                    .then(if (panel.isOpen) Modifier else Modifier.clearAndSetSemantics {}),
            ) {
                TabContent(tab, player, state, background, isShown = isVisible)
            }
        }
    }
}

@Composable
private fun PanelToolbar(
    player: MusicPlayer,
    state: MusicPlayerState,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = state.queue.current
    Row(modifier.fillMaxWidth().height(PLAYER_TOOLBAR_HEIGHT).padding(end = Space.xxs), verticalAlignment = Alignment.CenterVertically) {
        CloseButton("Back to player", onClose)
        // The small cover is in front of it.
        Column(Modifier.weight(1f).padding(start = 56.dp)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryLabelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PlayPauseButton(player, state)
    }
}

@Composable
private fun PlayerTabs(
    tabs: List<PlayerTab>,
    selected: PlayerTab?,
    onSelect: (PlayerTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().height(PLAYER_TABS_HEIGHT).selectableGroup(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(Corners.small)
                    .selectable(selected = tab == selected, role = Role.Tab, onClick = { onSelect(tab) })
                    .fillMaxHeight()
                    .widthIn(min = 88.dp)
                    .padding(horizontal = Space.s),
            ) {
                Text(
                    text = tab.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (tab == selected) colors.onSurface else SecondaryLabelColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TabContent(
    tab: PlayerTab,
    player: MusicPlayer,
    state: MusicPlayerState,
    background: () -> Color,
    isShown: Boolean,
) {
    when (tab) {
        PlayerTab.UP_NEXT -> {
            QueueList(
                queue = state.queue,
                background = background,
                onPlay = player::jumpTo,
                onRemove = player::removeAt,
                onMove = player::moveTo,
                modifier = Modifier.listWidth(),
                isShown = isShown,
            )
        }

        // Only loaded when somebody looks at them.
        PlayerTab.LYRICS -> {
            if (isShown) PlayerLyrics(player, state)
        }

        PlayerTab.RELATED -> {
            if (isShown) RelatedList(player, state)
        }

        PlayerTab.CHAPTERS -> {
            state.book?.let { if (isShown) ChapterList(player, it) }
        }

        PlayerTab.SLEEP_TIMER -> {
            Box(Modifier.listWidth().verticalScroll(rememberScrollState())) { SleepChoice(player) }
        }
    }
}

@Composable
private fun PlayerLyrics(
    player: MusicPlayer,
    state: MusicPlayerState,
) {
    val progress = player.progress.collectAsState()
    LyricsView(
        state = rememberLyrics(LocalAppGraph.current.client.music, state.queue.current.mediaLinkId, player::findStoredLyrics),
        progress = { progress.value.position },
        onSeek = player::seekTo,
        modifier = Modifier.listWidth().fillMaxHeight().padding(horizontal = PLAYER_MARGIN),
    )
}

@Composable
private fun ChapterList(
    player: MusicPlayer,
    book: AudiobookResponse,
) {
    val current = player.playingChapter(book)
    LazyColumn(Modifier.listWidth(), rememberLazyListState(initialFirstVisibleItemIndex = current.coerceAtLeast(0))) {
        itemsIndexed(book.chapters) { index, chapter ->
            ChapterRow(book.chapterTitle(index), chapter.duration, isPlaying = index == current, onClick = { player.seekTo(chapter.start) })
        }
    }
}

@Composable
private fun RelatedList(
    player: MusicPlayer,
    state: MusicPlayerState,
) {
    val related = rememberRelatedTracks(LocalAppGraph.current.client.musicListens, state.queue.current.id)
    var added by remember { mutableStateOf<String?>(null) }
    val message = related.message
    if (message != null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(message, color = SecondaryLabelColor, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    } else if (related is RelatedTracks.Loaded) {
        LazyColumn(Modifier.listWidth()) {
            items(related.tracks, key = { it.id.value }) { track ->
                TrackLine(
                    track = track,
                    modifier = Modifier.clickable(onClickLabel = "Play", role = Role.Button) {
                        player.play(related.tracks, related.tracks.indexOf(track))
                    },
                ) {
                    MusicOptions(
                        name = track.title,
                        actions = listOf(
                            MenuAction("Play next", Icons.AutoMirrored.Rounded.PlaylistPlay) {
                                player.playNext(listOf(track))
                                added = "Playing next"
                            },
                            MenuAction("Add to queue", Icons.AutoMirrored.Rounded.QueueMusic) {
                                player.addToQueue(listOf(track))
                                added = "Added to queue"
                            },
                        ),
                    )
                }
            }
        }
    }
    MusicMessage(added, onDismiss = { added = null })
}
