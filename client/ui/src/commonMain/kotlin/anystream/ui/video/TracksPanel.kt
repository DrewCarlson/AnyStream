/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.client.PlayerTracks
import anystream.client.PlayerTracks.SubtitleStatus
import anystream.models.VideoQuality

private val TWO_COLUMNS_WIDTH = 560.dp
private val THREE_COLUMNS_WIDTH = 800.dp

/**
 * Lets the user choose the audio, the subtitles and the quality.
 *
 * @param takesFocus for a keyboard or remote control, which continue in the panel then.
 */
@Composable
internal fun TracksPanel(
    tracks: PlayerTracks.State,
    qualities: PlayerHandle.Qualities,
    takesFocus: Boolean,
    onSelectAudio: (index: Int) -> Unit,
    onSelectSubtitles: (id: String?) -> Unit,
    onSelectQuality: (VideoQuality?) -> Unit,
    onClose: () -> Unit,
) {
    @Suppress("DEPRECATION")
    BackHandler(onBack = onClose)
    val currentOnClose by rememberUpdatedState(onClose)
    val firstFocus = remember { FocusRequester() }
    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .initialFocus(firstFocus, isWanted = takesFocus)
            .background(Color.Black.copy(alpha = 0.6f)),
    ) {
        // Behind the panel, because screen readers would see a button around it as one element.
        Box(
            Modifier
                .matchParentSize()
                .pointerInput(Unit) { detectTapGestures { currentOnClose() } }
                .semantics {
                    contentDescription = "Close"
                    role = Role.Button
                    onClick {
                        onClose()
                        true
                    }
                },
        )
        val hasQualities = qualities.options.isNotEmpty()
        val panel = Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp)
            .widthIn(max = if (hasQualities) 960.dp else 760.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF181A20))
            // Taps between the tracks don't close it.
            .pointerInput(Unit) { detectTapGestures {} }
            .padding(12.dp)
        if (maxWidth >= if (hasQualities) THREE_COLUMNS_WIDTH else TWO_COLUMNS_WIDTH) {
            Row(panel, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AudioTracks(tracks, firstFocus, onSelectAudio, Modifier.weight(1f).verticalScroll(rememberScrollState()))
                SubtitleTracks(tracks, onSelectSubtitles, Modifier.weight(1f).verticalScroll(rememberScrollState()))
                if (hasQualities) {
                    Qualities(qualities, onSelectQuality, Modifier.weight(1f).verticalScroll(rememberScrollState()))
                }
            }
        } else {
            Column(panel.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AudioTracks(tracks, firstFocus, onSelectAudio)
                SubtitleTracks(tracks, onSelectSubtitles)
                if (hasQualities) Qualities(qualities, onSelectQuality)
            }
        }
    }
}

@Composable
private fun AudioTracks(
    tracks: PlayerTracks.State,
    focusRequester: FocusRequester,
    onSelect: (index: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().selectableGroup()) {
        TracksTitle("Audio")
        if (tracks.audio.isEmpty()) {
            TrackRow(
                "No audio",
                isSelected = true,
                onClick = {},
                modifier = Modifier.focusRequester(focusRequester),
            )
        }
        val focused = tracks.audio.find { it.index == tracks.audioTrack } ?: tracks.audio.firstOrNull()
        tracks.audio.forEach { track ->
            TrackRow(
                label = track.label,
                isSelected = track.index == tracks.audioTrack,
                onClick = { onSelect(track.index) },
                modifier = if (track == focused) Modifier.focusRequester(focusRequester) else Modifier,
            )
        }
    }
}

@Composable
private fun SubtitleTracks(
    tracks: PlayerTracks.State,
    onSelect: (id: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().selectableGroup()) {
        TracksTitle("Subtitles")
        TrackRow("Off", isSelected = tracks.subtitleTrack == null, onClick = { onSelect(null) })
        tracks.subtitles.forEach { track ->
            val isSelected = track.id == tracks.subtitleTrack
            TrackRow(
                label = track.label,
                detail = when {
                    !tracks.canShow(track) -> "Image subtitles are not supported yet"
                    !isSelected -> null
                    tracks.subtitleStatus == SubtitleStatus.LOADING -> "Loading…"
                    tracks.subtitleStatus == SubtitleStatus.FAILED -> "Could not be loaded, select it to try again"
                    else -> null
                },
                isSelected = isSelected,
                isEnabled = tracks.canShow(track),
                onClick = { onSelect(track.id) },
            )
        }
    }
}

@Composable
private fun Qualities(
    qualities: PlayerHandle.Qualities,
    onSelect: (VideoQuality?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().selectableGroup()) {
        TracksTitle("Quality")
        TrackRow("Original", isSelected = qualities.selected == null, detail = qualities.original?.label, onClick = { onSelect(null) })
        qualities.options.forEach { quality ->
            TrackRow(quality.label, isSelected = quality == qualities.selected, onClick = { onSelect(quality) })
        }
    }
}

@Composable
private fun TracksTitle(text: String) {
    Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(12.dp),
    )
}

@Composable
private fun TrackRow(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    isEnabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .focusBorder(RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .selectable(selected = isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = onClick)
            .alpha(if (isEnabled) 1f else 0.5f)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp)) {
            if (isSelected) Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        Column {
            Text(label, color = Color.White, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall) }
        }
    }
}
