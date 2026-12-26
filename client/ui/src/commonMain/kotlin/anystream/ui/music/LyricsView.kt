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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.theme.Corners
import anystream.ui.util.focusShape
import anystream.ui.util.scrollsWithKeys
import kotlin.time.Duration

/** The words of a track. Those with a time follow the [progress], and [onSeek] is called for the one that is touched. */
@Composable
internal fun LyricsView(
    state: LyricsState,
    progress: () -> Duration,
    onSeek: (Duration) -> Unit,
    modifier: Modifier = Modifier,
) {
    val message = state.message
    if (message != null) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(message, color = SecondaryLabelColor, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    } else if (state is LyricsState.Loaded) {
        val lyrics = state.lyrics
        val list = rememberLazyListState()
        val current by remember(lyrics) { derivedStateOf { lyrics.findLine(progress()) } }
        LaunchedEffect(lyrics, current) { current?.let { list.showLine(it) } }
        LazyColumn(modifier.fillMaxWidth(), state = list) {
            itemsIndexed(lyrics.lines) { index, line -> LineText(line, isCurrent = index == current, onSeek = onSeek) }
        }
    }
}

/** In the middle, unless the user looks for another one at the moment. */
private suspend fun LazyListState.showLine(index: Int) {
    if (!isScrollInProgress) animateScrollToItem(index, scrollOffset = -layoutInfo.viewportSize.height / 3)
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
