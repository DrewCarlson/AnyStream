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
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.client.AUTOMATIC_QUALITY
import anystream.client.PlayerTracks
import anystream.client.PlayerTracks.SubtitleStatus
import anystream.models.VideoQuality
import anystream.presentation.player.BURNED_SUBTITLES
import anystream.presentation.player.PLAYBACK_SPEEDS
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.presentation.player.detail
import kotlin.time.Duration

private val COLUMNS_WIDTH = 800.dp

/**
 * Lets the user choose the audio, the subtitles, the sound, the quality, the speed and when to pause.
 *
 * @param isNightModeOn null when it can't be changed.
 * @param audioDelay null when the sound can't be moved.
 * @param takesFocus for a keyboard or remote control, which continue in the panel then.
 */
@Composable
internal fun TracksPanel(
    tracks: PlayerTracks.State,
    qualities: PlayerHandle.Qualities,
    isNightModeOn: Boolean?,
    audioDelay: Duration?,
    speed: Float,
    sleep: SleepTimer.State?,
    takesFocus: Boolean,
    onSelectAudio: (index: Int) -> Unit,
    onSelectSubtitles: (id: String?) -> Unit,
    onSelectQuality: (VideoQuality?) -> Unit,
    onSelectAutomaticQuality: () -> Unit,
    onNightModeChange: (Boolean) -> Unit,
    onSubtitleDelayChange: (Duration) -> Unit,
    onAudioDelayChange: (Duration) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectSleep: (SleepTime?) -> Unit,
    onClose: () -> Unit,
    onFindSubtitles: () -> Unit = {},
) {
    @Suppress("DEPRECATION")
    BackHandler(onBack = onClose)
    val currentOnClose by rememberUpdatedState(onClose)
    val firstFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    // Also after the tracks have arrived, which moves everything to another column.
    LaunchedEffect(takesFocus, hasFocus) { if (takesFocus && !hasFocus) firstFocus.requestFocus() }
    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { hasFocus = it.hasFocus }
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
        // Unknown while it loads and for older servers.
        val hasTracks = tracks.audio.isNotEmpty() || tracks.subtitles.isNotEmpty()
        val nightMode = @Composable { if (isNightModeOn != null) NightMode(isNightModeOn, onNightModeChange) }
        val audioTiming = @Composable { if (audioDelay != null) DelayControls("Sound timing", audioDelay, onAudioDelayChange) }
        val subtitleTiming = @Composable { SubtitleTiming(tracks, onSubtitleDelayChange) }
        val otherOptions = @Composable {
            if (!hasTracks) nightMode()
            if (qualities.options.isNotEmpty() || qualities.limits != null || qualities.automatic != null) {
                Qualities(qualities, onSelectQuality, onSelectAutomaticQuality)
            }
            Speeds(speed, if (hasTracks) null else firstFocus, onSelectSpeed)
            SleepTimes(sleep, onSelectSleep)
        }
        val panel = Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp)
            .widthIn(max = if (hasTracks) 960.dp else 480.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF181A20))
            // Taps between the tracks don't close it.
            .pointerInput(Unit) { detectTapGestures {} }
            .padding(12.dp)
        if (hasTracks && maxWidth >= COLUMNS_WIDTH) {
            Row(panel, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AudioTracks(tracks, firstFocus, onSelectAudio)
                    nightMode()
                    audioTiming()
                }
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SubtitleTracks(tracks, onSelectSubtitles, onFindSubtitles)
                    subtitleTiming()
                }
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { otherOptions() }
            }
        } else {
            Column(panel.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (hasTracks) {
                    AudioTracks(tracks, firstFocus, onSelectAudio)
                    nightMode()
                    audioTiming()
                    SubtitleTracks(tracks, onSelectSubtitles, onFindSubtitles)
                    subtitleTiming()
                }
                otherOptions()
            }
        }
    }
}

@Composable
private fun AudioTracks(
    tracks: PlayerTracks.State,
    focusRequester: FocusRequester,
    onSelect: (index: Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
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
private fun NightMode(
    isOn: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        TracksTitle("Sound")
        OptionRow(
            label = "Night mode",
            detail = "Louder speech, quieter effects",
            isSelected = isOn,
            modifier = Modifier.toggleable(value = isOn, role = Role.Checkbox, onValueChange = onChange),
        )
    }
}

@Composable
private fun SubtitleTracks(
    tracks: PlayerTracks.State,
    onSelect: (id: String?) -> Unit,
    onFind: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        TracksTitle("Subtitles")
        TrackRow("Off", isSelected = tracks.subtitleTrack == null, onClick = { onSelect(null) })
        tracks.subtitles.forEach { track ->
            val isSelected = track.id == tracks.subtitleTrack
            TrackRow(
                label = track.label,
                detail = when {
                    !tracks.canShow(track) -> tracks.missingSubtitlesNote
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
        if (tracks.canFindSubtitles) {
            OptionRow("Find subtitles…", detail = null, isSelected = false, Modifier.clickable(role = Role.Button, onClick = onFind))
        }
    }
}

@Composable
private fun SubtitleTiming(
    tracks: PlayerTracks.State,
    onChange: (Duration) -> Unit,
) {
    val shown = tracks.shownSubtitles ?: return
    if (shown.isImage) {
        Text(
            text = BURNED_SUBTITLES,
            color = Color.White.copy(alpha = 0.7f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    } else {
        DelayControls("Subtitle timing", tracks.subtitleDelay, onChange)
    }
}

@Composable
private fun Qualities(
    qualities: PlayerHandle.Qualities,
    onSelect: (VideoQuality?) -> Unit,
    onSelectAutomatic: () -> Unit,
) {
    val isAutomatic = qualities.automatic?.isOn == true
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        TracksTitle("Quality")
        qualities.limits?.let { limits ->
            Text(
                text = limits.qualityNote,
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            )
        }
        qualities.automatic?.let { TrackRow(AUTOMATIC_QUALITY, isAutomatic, detail = it.detail, onClick = onSelectAutomatic) }
        if (qualities.limits?.maxBitrate == null) {
            TrackRow(
                label = "Original",
                isSelected = qualities.selected == null && !isAutomatic,
                detail = qualities.original?.label,
                onClick = { onSelect(null) },
            )
        }
        qualities.options.forEach { quality ->
            TrackRow(quality.label, isSelected = quality == qualities.selected && !isAutomatic, onClick = { onSelect(quality) })
        }
    }
}

/** @param focusRequester null when something else gets the focus first. */
@Composable
private fun Speeds(
    speed: Float,
    focusRequester: FocusRequester?,
    onSelect: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        TracksTitle("Speed")
        PLAYBACK_SPEEDS.forEach { (value, label) ->
            TrackRow(
                label = label,
                isSelected = value == speed,
                onClick = { onSelect(value) },
                modifier = if (value == speed && focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier,
            )
        }
    }
}

@Composable
private fun SleepTimes(
    sleep: SleepTimer.State?,
    onSelect: (SleepTime?) -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        TracksTitle("Sleep timer")
        TrackRow("Off", isSelected = sleep == null, onClick = { onSelect(null) })
        SleepTime.entries.forEach { time ->
            val isSelected = time == sleep?.time
            TrackRow(time.label, isSelected, onClick = { onSelect(time) }, detail = sleep?.detail.takeIf { isSelected })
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
) = OptionRow(
    label = label,
    detail = detail,
    isSelected = isSelected,
    isEnabled = isEnabled,
    modifier = modifier.selectable(selected = isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = onClick),
)

/** @param modifier makes the row react to clicks. */
@Composable
private fun OptionRow(
    label: String,
    detail: String?,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusBorder(RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .then(modifier)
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
