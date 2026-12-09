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
package anystream.ui.audiobook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.AudiobookResponse
import anystream.presentation.audiobook.AUDIOBOOK_SKIP
import anystream.presentation.audiobook.audiobookLabel
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.chapterTitle
import anystream.presentation.audiobook.nextAudiobookSpeed
import anystream.presentation.audiobook.speedLabel
import anystream.presentation.player.SleepTime
import anystream.presentation.player.detail
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.media.ChoiceGroup
import anystream.ui.music.ControlButton
import anystream.ui.music.Cover
import anystream.ui.music.MusicPlayer
import anystream.ui.music.MusicPlayerState
import anystream.ui.music.PlayPauseButton
import anystream.ui.music.SeekBar
import anystream.ui.util.isShortWindow
import anystream.ui.util.takesFocus
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Only changes with the chapter, unlike the position. -1 when it isn't known. */
@Composable
internal fun MusicPlayer.playingChapter(book: AudiobookResponse): Int {
    val index by remember(this, book) {
        progress.map { book.chapterAt(it.position) }.distinctUntilChanged()
    }.collectAsState(book.chapterAt(progress.value.position))
    return index
}

@Composable
internal fun SkipButton(
    player: MusicPlayer,
    isForward: Boolean,
) {
    if (isForward) {
        ControlButton(Icons.Default.Forward30, "Forward 30 seconds", onClick = { player.skip(AUDIOBOOK_SKIP) })
    } else {
        ControlButton(Icons.Default.Replay30, "Back 30 seconds", onClick = { player.skip(-AUDIOBOOK_SKIP) })
    }
}

/** The player for a book, in a sheet that scrolls. */
@Composable
internal fun ColumnScope.BookPlayer(
    player: MusicPlayer,
    state: MusicPlayerState,
    content: AudiobookResponse,
    onBookClick: (MetadataId) -> Unit,
) {
    val book = content.book
    val chapter = player.playingChapter(content)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Cover(book.coverId, if (isShortWindow) 140.dp else 220.dp)
        Text(
            text = book.title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp).semantics { heading() },
        )
        TextButton(onClick = { onBookClick(book.id) }) {
            Text(book.authorNames.ifEmpty { "Open audiobook" }, textAlign = TextAlign.Center)
        }
        if (chapter >= 0) Text(content.chapterTitle(chapter), textAlign = TextAlign.Center)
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
            if (chapter >= 0) ControlButton(Icons.Default.SkipPrevious, "Previous chapter", onClick = player::previousChapter)
            SkipButton(player, isForward = false)
            PlayPauseButton(player, state, Modifier.takesFocus())
            SkipButton(player, isForward = true)
            if (chapter >= 0) {
                ControlButton(
                    icon = Icons.Default.SkipNext,
                    label = "Next chapter",
                    isEnabled = chapter < content.chapters.lastIndex,
                    onClick = player::nextChapter,
                )
            }
        }
        SpeedButtons(content.speed, player::setSpeed)
        SleepChoice(player)
        TextButton(onClick = player::stop) { Text("Close the player") }
    }
    if (content.chapters.isNotEmpty()) {
        Text(
            text = "Chapters",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() },
        )
    }
    content.chapters.forEachIndexed { index, item ->
        ChapterRow(content.chapterTitle(index), item.duration, isPlaying = index == chapter, onClick = { player.seekTo(item.start) })
    }
}

@Composable
private fun SpeedButtons(
    speed: Float,
    onSpeedChange: (Float) -> Unit,
) {
    val slower = speed.nextAudiobookSpeed(isFaster = false)
    val faster = speed.nextAudiobookSpeed(isFaster = true)
    Row(verticalAlignment = Alignment.CenterVertically) {
        ControlButton(Icons.Default.Remove, "Slower", isEnabled = slower != null, onClick = { slower?.let(onSpeedChange) })
        TextButton(
            onClick = { onSpeedChange(1f) },
            modifier = Modifier.semantics {
                contentDescription = "Speed ${speed.speedLabel}, back to normal"
                liveRegion = LiveRegionMode.Polite
            },
        ) { Text(speed.speedLabel, style = MaterialTheme.typography.titleMedium) }
        ControlButton(Icons.Default.Add, "Faster", isEnabled = faster != null, onClick = { faster?.let(onSpeedChange) })
    }
}

@Composable
private fun SleepChoice(player: MusicPlayer) {
    val sleep by player.sleepTimer.state.collectAsState()
    Column(Modifier.fillMaxWidth()) {
        ChoiceGroup(
            title = "Sleep timer",
            options = listOf<Pair<SleepTime?, String>>(null to "Off") + SleepTime.entries.map { it to it.audiobookLabel },
            selected = sleep?.time,
            onSelect = player.sleepTimer::choose,
        )
        sleep?.detail?.let { Text(it, color = SecondaryLabelColor, style = MaterialTheme.typography.bodyMedium) }
    }
}
