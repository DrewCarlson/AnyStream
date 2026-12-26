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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.MusicTrack
import anystream.presentation.music.MusicQueue
import anystream.ui.components.MenuAction
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.components.SectionHeader
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin

/** All of them at once would make the sheet slow. */
private const val SHOWN_TRACKS = 50

/** What plays after the current track. All functions get the index in the [queue]. */
@Composable
internal fun UpcomingTracks(
    queue: MusicQueue,
    onPlay: (index: Int) -> Unit,
    onRemove: (index: Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val upcoming = remember(queue) { queue.upcoming }
    var shownCount by rememberSaveable { mutableIntStateOf(SHOWN_TRACKS) }
    Column(modifier.fillMaxWidth()) {
        SectionHeader("Up next", Modifier.padding(top = Space.s))
        upcoming.take(shownCount).forEach { (index, track) ->
            val next = queue.position + 1
            UpcomingTrack(
                track = track,
                onPlay = { onPlay(index) },
                actions = listOfNotNull(
                    MenuAction("Play next", Icons.AutoMirrored.Rounded.PlaylistPlay) { onMove(index, next) }.takeIf { index > next + 1 },
                    MenuAction("Move up", Icons.Rounded.KeyboardArrowUp) { onMove(index, index - 1) }.takeIf { index > next },
                    MenuAction("Move down", Icons.Rounded.KeyboardArrowDown) { onMove(index, index + 1) }
                        .takeIf { index < upcoming.last().index },
                    MenuAction("Remove from queue", Icons.Rounded.Close) { onRemove(index) },
                ),
            )
        }
        if (upcoming.size > shownCount) {
            TextButton(onClick = { shownCount += SHOWN_TRACKS }, modifier = Modifier.padding(horizontal = screenMargin - Space.s)) {
                Text("Show more")
            }
        }
        queue.endNote?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryLabelColor,
                modifier = Modifier.padding(horizontal = screenMargin, vertical = Space.xs),
            )
        }
    }
}

@Composable
private fun UpcomingTrack(
    track: MusicTrack,
    onPlay: () -> Unit,
    actions: List<MenuAction>,
) {
    // The button at the end has room around its icon.
    Row(Modifier.fillMaxWidth().padding(end = screenEndMargin - Space.s), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .weight(1f)
                .focusShape(Corners.small)
                .clickable(onClickLabel = "Play", role = Role.Button, onClick = onPlay)
                .padding(start = screenMargin, top = Space.xs, end = Space.xs, bottom = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(track.coverId, Modifier.size(48.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryLabelColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        MusicOptions(track.title, actions)
    }
}
