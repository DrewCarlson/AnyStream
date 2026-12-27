/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.together

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.client.together.TogetherClient
import anystream.client.together.fullTitle
import anystream.client.together.positionAfter
import anystream.client.together.status
import anystream.models.api.PlayerCommand
import anystream.models.api.RemoteDevice
import anystream.models.api.RemotePlayer
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.components.SheetTitle
import anystream.ui.theme.Corners
import anystream.ui.theme.colors
import anystream.ui.util.focusShape
import anystream.ui.util.leavesUpAndDown
import anystream.ui.util.systemBarHeight
import anystream.ui.util.takesFocus
import anystream.util.formatted
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark

private val SKIP_TIME = 10.seconds
private val POSITION_INTERVAL = 500.milliseconds

/** Until the device has told that it is somewhere else. */
private val ANSWER_TIME = 2.seconds

/** @param receivedAt when [device] has told what it plays. */
@Composable
internal fun RemoteControl(
    device: RemoteDevice,
    receivedAt: TimeMark,
    onCommand: (PlayerCommand) -> Unit,
) {
    val player = device.player ?: return
    Column {
        Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(player.fullTitle, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("Playing on ${device.name}", style = MaterialTheme.typography.bodyMedium, color = SecondaryLabelColor)
            var position by remember { mutableStateOf(player.position) }
            LaunchedEffect(player, receivedAt) {
                while (true) {
                    position = player.positionAfter(receivedAt.elapsedNow())
                    delay(POSITION_INTERVAL)
                }
            }
            if (player.duration > ZERO) {
                Position(position, player.duration, onSeek = { onCommand(PlayerCommand.Seek(it)) })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                ControlButton(
                    name = "Go back 10 seconds",
                    icon = Icons.Default.Replay10,
                    onClick = { onCommand(PlayerCommand.Seek((position - SKIP_TIME).coerceAtLeast(ZERO))) },
                )
                ControlButton(
                    name = if (player.isPlaying) "Pause" else "Play",
                    icon = if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    onClick = { onCommand(if (player.isPlaying) PlayerCommand.Pause else PlayerCommand.Play) },
                    modifier = Modifier.takesFocus(),
                    size = 64.dp,
                )
                ControlButton(
                    name = "Go forward 10 seconds",
                    icon = Icons.Default.Forward10,
                    onClick = { onCommand(PlayerCommand.Seek(position + SKIP_TIME)) },
                )
                ControlButton("Stop", Icons.Default.Stop, onClick = { onCommand(PlayerCommand.Stop) })
            }
            player.volume?.let { Volume(it, onChange = { volume -> onCommand(PlayerCommand.SetVolume(volume)) }) }
        }
        RemoteTracks(player, onCommand)
    }
}

@Composable
private fun Position(
    position: Duration,
    duration: Duration,
    onSeek: (Duration) -> Unit,
) {
    var chosen by remember { mutableStateOf<Float?>(null) }
    var isDragging by remember { mutableStateOf(false) }
    LaunchedEffect(isDragging, chosen) {
        if (isDragging || chosen == null) return@LaunchedEffect
        delay(ANSWER_TIME)
        chosen = null
    }
    val shown = chosen?.let { duration * it.toDouble() } ?: position
    val slider = rememberSliderState()
    slider.value = chosen ?: (position / duration).toFloat()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Slider(
            state = slider,
            onValueChange = {
                isDragging = true
                chosen = it
            },
            onValueChangeFinished = {
                isDragging = false
                chosen?.let { onSeek(duration * it.toDouble()) }
            },
            modifier = Modifier.leavesUpAndDown().semantics {
                contentDescription = "Position"
                stateDescription = "${shown.formatted()} of ${duration.formatted()}"
            },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(shown.formatted(), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.weight(1f))
            Text(duration.formatted(), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun Volume(
    volume: Float,
    onChange: (Float) -> Unit,
) {
    var chosen by remember { mutableStateOf<Float?>(null) }
    var isDragging by remember { mutableStateOf(false) }
    LaunchedEffect(isDragging, chosen) {
        if (isDragging || chosen == null) return@LaunchedEffect
        delay(ANSWER_TIME)
        chosen = null
    }
    val slider = rememberSliderState()
    slider.value = chosen ?: volume
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Volume", style = MaterialTheme.typography.labelLarge, color = SecondaryLabelColor)
        Slider(
            state = slider,
            onValueChange = {
                isDragging = true
                chosen = it
            },
            onValueChangeFinished = {
                isDragging = false
                chosen?.let(onChange)
            },
            modifier = Modifier.leavesUpAndDown().semantics { contentDescription = "Volume" },
        )
    }
}

@Composable
private fun RemoteTracks(
    player: RemotePlayer,
    onCommand: (PlayerCommand) -> Unit,
) {
    Column {
        if (player.audioTracks.size > 1) {
            SheetTitle("Audio")
            Column(Modifier.selectableGroup()) {
                player.audioTracks.forEach { track ->
                    ChoiceRow(track.label, track.index == player.audioTrack) { onCommand(PlayerCommand.SelectAudio(track.index)) }
                }
            }
        }
        if (player.subtitleTracks.isNotEmpty()) {
            SheetTitle("Subtitles")
            Column(Modifier.selectableGroup()) {
                ChoiceRow("Off", player.subtitleTrack == null) { onCommand(PlayerCommand.SelectSubtitles(null)) }
                player.subtitleTracks.forEach { track ->
                    ChoiceRow(track.label, track.id == player.subtitleTrack) { onCommand(PlayerCommand.SelectSubtitles(track.id)) }
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusShape(Corners.small)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (isSelected) Icon(Icons.Default.Check, contentDescription = null)
    }
}

@Composable
private fun ControlButton(
    name: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
) {
    IconButton(onClick = onClick, modifier = modifier.size(size)) {
        Icon(icon, contentDescription = name, modifier = Modifier.size(size * 0.7f))
    }
}

/** Shown on the other screens while something plays on another device. */
@Composable
internal fun RemotePlayerBar(
    together: TogetherClient,
    devices: TogetherClient.Devices,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    isLowest: Boolean = false,
) {
    val device = devices.devices.filter { it.player != null }.maxByOrNull { it.player?.isPlaying == true } ?: return
    val player = device.player ?: return
    Surface(color = colors.surfaceContainer, contentColor = Color.White, modifier = modifier.fillMaxWidth()) {
        // Its color goes on behind the bar of the system.
        val space = if (isLowest) systemBarHeight() else 0.dp
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 8.dp, bottom = space)) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .focusShape(Corners.small)
                    .clickable(onClickLabel = "Open controls", role = Role.Button, onClick = onOpen)
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Devices, contentDescription = null, tint = SecondaryLabelColor)
                Column {
                    Text(device.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = device.status,
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryLabelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            ControlButton(
                name = if (player.isPlaying) "Pause on ${device.name}" else "Play on ${device.name}",
                icon = if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                onClick = { together.control(device.id, if (player.isPlaying) PlayerCommand.Pause else PlayerCommand.Play) },
            )
        }
    }
}
