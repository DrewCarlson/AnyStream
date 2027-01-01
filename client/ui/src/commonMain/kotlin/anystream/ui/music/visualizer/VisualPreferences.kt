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
package anystream.ui.music.visualizer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import anystream.client.MusicVisualizer
import anystream.client.PlaybackPreferences
import anystream.ui.components.BottomSheet
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.components.SheetTitle
import anystream.ui.music.ControlButton
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.takesFocus

internal class VisualPreferences(
    private val preferences: PlaybackPreferences,
) {
    private var saved by mutableStateOf(preferences.musicVisualizer)
    val scene get() = titles.indexOf(saved.scene).takeIf { it >= 0 } ?: DEFAULT_SCENE
    val palette get() = palettes.indexOf(saved.colors[titles[scene]]).coerceAtLeast(0)
    val detail get() = Detail.Mode.entries.find { it.name == saved.detail } ?: Detail.Mode.Auto
    val keepsScreenOn get() = saved.keepsScreenOn

    fun selectScene(index: Int) = update(saved.copy(scene = titles[index]))

    fun selectPalette(index: Int) = update(saved.copy(colors = saved.colors + (titles[scene] to palettes[index])))

    fun selectDetail(index: Int) = update(saved.copy(detail = Detail.Mode.entries[index].name))

    fun keepScreenOn(enabled: Boolean) = update(saved.copy(keepsScreenOn = enabled))

    private fun update(value: MusicVisualizer) {
        saved = value
        preferences.musicVisualizer = value
    }
}

@Composable
internal fun VisualSettings(
    options: VisualPreferences,
    onDismiss: () -> Unit,
) {
    BottomSheet(onDismiss, header = { SheetTitle("Visualizer settings") }) {
        Choice("Scene", titles, options.scene, options::selectScene, Modifier.takesFocus())
        Choice("Color", palettes, options.palette, options::selectPalette)
        Choice("Detail", Detail.Mode.entries.map { it.name }, options.detail.ordinal, options::selectDetail)
        if (LocalKeyFocus.current.isTelevision) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(options.keepsScreenOn, role = Role.Switch, onValueChange = options::keepScreenOn)
                    .padding(horizontal = Space.l, vertical = Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Keep screen on during playback", Modifier.weight(1f))
                Switch(checked = options.keepsScreenOn, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun Choice(
    label: String,
    choices: List<String>,
    index: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val remote = LocalKeyFocus.current.isTelevision
    val previous = { onSelect((index + choices.lastIndex) % choices.size) }
    val next = { onSelect((index + 1) % choices.size) }
    val controls = if (remote) {
        modifier
            .onPreviewKeyEvent { event ->
                when {
                    event.type != KeyEventType.KeyDown -> {
                        false
                    }

                    event.key == Key.DirectionLeft -> {
                        previous()
                        true
                    }

                    event.key == Key.DirectionRight -> {
                        next()
                        true
                    }

                    else -> {
                        false
                    }
                }
            }.clickable(role = Role.Button, onClick = next)
            .padding(horizontal = Space.m)
    } else {
        modifier
    }
    Row(
        controls.fillMaxWidth().padding(horizontal = Space.s, vertical = Space.s),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val left = Icons.AutoMirrored.Rounded.KeyboardArrowLeft
        if (remote) Icon(left, null) else ControlButton(left, "Previous ${label.lowercase()}", previous)
        Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = SecondaryLabelColor)
            Text(choices[index], style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
        val right = Icons.AutoMirrored.Rounded.KeyboardArrowRight
        if (remote) Icon(right, null) else ControlButton(right, "Next ${label.lowercase()}", next)
    }
}
