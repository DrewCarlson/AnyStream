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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import anystream.client.AUTOMATIC_QUALITY
import anystream.client.PlayerTracks
import anystream.client.PlayerTracks.SubtitleStatus
import anystream.models.VideoQuality
import anystream.presentation.player.BURNED_SUBTITLES
import anystream.presentation.player.PLAYBACK_SPEEDS
import anystream.presentation.player.REMEMBERED_TRACKS_NOTE
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.presentation.player.detail
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import kotlin.time.Duration

private val COLUMNS_WIDTH = 800.dp

/** Below it the options are a sheet at the bottom. */
private val DIALOG_WIDTH = 600.dp

/**
 * Lets the user choose the audio, the subtitles, the sound, the quality, the speed and when to pause.
 *
 * @param isNightModeOn null when it can't be changed.
 * @param audioDelay null when the sound can't be moved.
 * @param onShowChapters null without chapters.
 * @param takesFocus for a keyboard or remote control, which continue in the panel then and leave it with their own key.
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
    onReportProblem: (() -> Unit)? = null,
    currentChapter: String? = null,
    onShowChapters: (() -> Unit)? = null,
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
            .background(MENU_SCRIM),
    ) {
        // Behind the panel, because screen readers would see a button around it as one element. They use the one in the panel.
        Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { currentOnClose() } })
        // Unknown while it loads and for older servers.
        val hasTracks = tracks.audio.isNotEmpty() || tracks.subtitles.isNotEmpty()
        val nightMode = @Composable { if (isNightModeOn != null) NightMode(isNightModeOn, onNightModeChange) }
        val audioTiming = @Composable { if (audioDelay != null) DelayControls("Audio timing", audioDelay, onAudioDelayChange) }
        val subtitleTiming = @Composable { SubtitleTiming(tracks, onSubtitleDelayChange) }
        val otherOptions = @Composable {
            if (!hasTracks) nightMode()
            if (onShowChapters != null) {
                OptionRow(
                    label = CHAPTERS,
                    detail = currentChapter,
                    isSelected = false,
                    modifier = Modifier.clickable(role = Role.Button, onClick = onShowChapters),
                    icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                    end = {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = SECONDARY_TEXT)
                    },
                )
            }
            if (qualities.options.isNotEmpty() || qualities.limits != null || qualities.automatic != null) {
                Qualities(qualities, onSelectQuality, onSelectAutomaticQuality)
            }
            Speeds(speed, if (hasTracks) null else firstFocus, onSelectSpeed)
            SleepTimes(sleep, onSelectSleep)
            if (onReportProblem != null) {
                OptionRow(
                    label = REPORT_PROBLEM,
                    detail = null,
                    isSelected = false,
                    modifier = Modifier.clickable(role = Role.Button, onClick = onReportProblem),
                    icon = Icons.Rounded.Flag,
                )
            }
        }
        val panel = if (maxWidth < DIALOG_WIDTH) {
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(top = Space.xxl)
                .clip(MENU_SHAPE.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize))
                .background(colors.surfaceContainer)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
        } else {
            Modifier
                .align(Alignment.BottomEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(Space.m)
                .widthIn(max = if (hasTracks) 960.dp else 480.dp)
                .clip(MENU_SHAPE)
                .background(colors.surfaceContainer)
        }
        Column(
            // Taps between the tracks don't close it.
            modifier = Modifier
                .fadesIn()
                .then(panel)
                .pointerInput(Unit) { detectTapGestures {} }
                .padding(Space.xs),
        ) {
            PanelHeader(onClose.takeUnless { takesFocus })
            if (tracks.audio.size > 1 || tracks.subtitles.isNotEmpty()) {
                Text(
                    text = REMEMBERED_TRACKS_NOTE,
                    color = SECONDARY_TEXT,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = Space.s),
                )
            }
            val columnSpacing = Arrangement.spacedBy(Space.s)
            if (hasTracks && this@BoxWithConstraints.maxWidth >= COLUMNS_WIDTH) {
                Row(Modifier.weight(1f, fill = false), horizontalArrangement = columnSpacing) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = columnSpacing) {
                        AudioTracks(tracks, firstFocus, onSelectAudio)
                        nightMode()
                        audioTiming()
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = columnSpacing) {
                        SubtitleTracks(tracks, onSelectSubtitles, onFindSubtitles)
                        subtitleTiming()
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = columnSpacing) {
                        otherOptions()
                    }
                }
            } else {
                Column(
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = columnSpacing,
                ) {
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
}

/** @param onClose null without a button. */
@Composable
private fun PanelHeader(onClose: (() -> Unit)?) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = PLAYER_BUTTON_SIZE),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MenuTitle(PLAYBACK_OPTIONS, Modifier.weight(1f))
        if (onClose != null) PlayerButton(Icons.Rounded.Close, "Close", onClick = onClose)
    }
}

@Composable
private fun AudioTracks(
    tracks: PlayerTracks.State,
    focusRequester: FocusRequester,
    onSelect: (index: Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        MenuGroupTitle("Audio")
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
        MenuGroupTitle("Sound")
        OptionRow(
            label = "Night mode",
            detail = "Louder speech, quieter effects",
            isSelected = isOn,
            modifier = Modifier.toggleable(value = isOn, role = Role.Checkbox, onValueChange = onChange),
            icon = Icons.AutoMirrored.Rounded.VolumeDown,
            end = { Switch(checked = isOn, onCheckedChange = null) },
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
        MenuGroupTitle("Subtitles")
        TrackRow("Off", isSelected = tracks.subtitleTrack == null, onClick = { onSelect(null) })
        tracks.subtitles.forEach { track ->
            val isSelected = track.id == tracks.subtitleTrack
            TrackRow(
                label = track.label,
                detail = when {
                    !tracks.canShow(track) -> tracks.missingSubtitlesNote
                    !isSelected -> null
                    tracks.subtitleStatus == SubtitleStatus.LOADING -> "Loading…"
                    tracks.subtitleStatus == SubtitleStatus.FAILED -> "Couldn't load. Select to try again."
                    else -> null
                },
                isSelected = isSelected,
                isEnabled = tracks.canShow(track),
                onClick = { onSelect(track.id) },
            )
        }
        if (tracks.canFindSubtitles) {
            OptionRow(
                label = "Find subtitles…",
                detail = null,
                isSelected = false,
                modifier = Modifier.clickable(role = Role.Button, onClick = onFind),
                icon = Icons.Rounded.Search,
            )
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
            color = SECONDARY_TEXT,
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
        MenuGroupTitle("Quality")
        qualities.limits?.let { limits ->
            Text(
                text = limits.qualityNote,
                color = SECONDARY_TEXT,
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
        MenuGroupTitle("Speed")
        OptionChips {
            PLAYBACK_SPEEDS.forEach { (value, label) ->
                OptionChip(
                    label = label,
                    isSelected = value == speed,
                    onClick = { onSelect(value) },
                    modifier = if (value == speed && focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier,
                )
            }
        }
    }
}

@Composable
private fun SleepTimes(
    sleep: SleepTimer.State?,
    onSelect: (SleepTime?) -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        MenuGroupTitle("Sleep timer")
        OptionChips {
            OptionChip("Off", isSelected = sleep == null, onClick = { onSelect(null) })
            SleepTime.entries.forEach { time ->
                OptionChip(time.label, isSelected = time == sleep?.time, onClick = { onSelect(time) })
            }
        }
        sleep?.detail?.let {
            Text(
                text = it,
                color = SECONDARY_TEXT,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = Space.s, vertical = Space.xs),
            )
        }
    }
}

@Composable
private fun OptionChips(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
        modifier = Modifier.padding(horizontal = Space.s),
    ) { content() }
}

/** For short options that are compared more easily next to each other. */
@Composable
private fun OptionChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .focusBorder(Corners.full)
            .clip(Corners.full)
            .background(Color.White.copy(alpha = if (isSelected) 0.2f else 0.08f))
            .then(modifier)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = Space.m),
    ) {
        if (isSelected) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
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

/**
 * @param modifier makes the row react to clicks.
 * @param icon in the place of the check mark.
 * @param end shows a state or where the row leads.
 */
@Composable
private fun OptionRow(
    label: String,
    detail: String?,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true,
    icon: ImageVector? = null,
    end: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusBorder(Corners.small)
            .clip(Corners.small)
            .then(modifier)
            .alpha(if (isEnabled) 1f else 0.5f)
            .heightIn(min = 48.dp)
            .padding(horizontal = Space.s, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp)) {
            when {
                icon != null -> Icon(icon, contentDescription = null, tint = SECONDARY_TEXT)
                isSelected -> Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium)
            detail?.let { Text(it, color = SECONDARY_TEXT, style = MaterialTheme.typography.bodySmall) }
        }
        end()
    }
}
