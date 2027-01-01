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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.LyricsLine
import anystream.presentation.music.INSTRUMENTAL_LINE
import anystream.presentation.music.LyricsState
import anystream.presentation.music.message
import anystream.presentation.music.rememberLyricsLine
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.theme.Corners
import anystream.ui.util.focusShape
import anystream.ui.util.scrollsWithKeys
import kotlinx.coroutines.flow.first
import kotlin.time.Duration

/** The words of a track. Those with a time follow the [progress], and [onSeek] is called for the one that is touched. */
@Composable
internal fun LyricsView(
    state: LyricsState,
    progress: () -> Duration,
    onSeek: (Duration) -> Unit,
    modifier: Modifier = Modifier,
    playing: Boolean = false,
) {
    val message = state.message
    if (message != null) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(message, color = SecondaryLabelColor, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    } else if (state is LyricsState.Loaded) {
        val lyrics = state.lyrics
        key(lyrics) {
            val list = rememberLazyListState()
            val current = rememberLyricsLine(lyrics, playing, progress)
            if (lyrics.isSynchronized) {
                LaunchedEffect(current) { list.showLine(current ?: 0) }
            }
            LazyColumn(modifier.fillMaxWidth(), state = list) {
                itemsIndexed(lyrics.lines) { index, line -> LineText(line, isCurrent = index == current, onSeek = onSeek) }
            }
        }
    }
}

/** Avoid animating through a whole verse after a seek or when opening mid-song. */
private suspend fun LazyListState.showLine(index: Int) {
    snapshotFlow { layoutInfo.viewportSize.height > 0 && !isScrollInProgress }.first { it }
    val offset = -layoutInfo.viewportSize.height / 3
    if (layoutInfo.visibleItemsInfo.any { it.index == index }) {
        animateScrollToItem(index, scrollOffset = offset)
    } else {
        scrollToItem(index, scrollOffset = offset)
    }
}

@Composable
private fun LineText(
    line: LyricsLine,
    isCurrent: Boolean,
    onSeek: (Duration) -> Unit,
) {
    val start = line.start
    val seek = if (start == null) {
        Modifier.scrollsWithKeys().padding(vertical = 2.dp)
    } else {
        Modifier
            .focusShape(Corners.small)
            .clickable(onClickLabel = "Play from here") { onSeek(start) }
            .semantics { selected = isCurrent }
            .heightIn(min = 48.dp)
            .padding(vertical = 10.dp)
    }
    Text(
        text = if (start == null) line.text else line.text.ifEmpty { INSTRUMENTAL_LINE },
        style = if (start == null) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.headlineSmall,
        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
        color = if (isCurrent || start == null) MaterialTheme.colorScheme.onSurface else SecondaryLabelColor,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().then(seek),
    )
}
