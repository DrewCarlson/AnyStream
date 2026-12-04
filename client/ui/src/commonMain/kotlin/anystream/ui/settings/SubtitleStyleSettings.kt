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
package anystream.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import anystream.client.SubtitleBackground
import anystream.client.SubtitleColor
import anystream.client.SubtitlePosition
import anystream.client.SubtitlePreferences
import anystream.client.SubtitleSize
import anystream.client.SubtitleStyle
import anystream.models.SubtitleCue
import anystream.ui.util.systemSubtitleLook
import anystream.ui.video.SubtitleLook
import anystream.ui.video.Subtitles
import anystream.ui.video.toLook
import kotlin.time.Duration.Companion.ZERO

private val sizes = SubtitleSize.entries.map { it to it.label }
private val colors = SubtitleColor.entries.map { it to it.label }
private val backgrounds = SubtitleBackground.entries.map { it to it.label }
private val positions = SubtitlePosition.entries.map { it to it.label }

private val exampleCues = listOf(SubtitleCue(ZERO, ZERO, "This is how <i>subtitles</i> look"))

/** Bright and dark, as both are hard to read on. */
private val examplePicture = Brush.verticalGradient(listOf(Color(0xFF9CC4E4), Color(0xFFE9D8B4), Color(0xFF3B4A3A)))

/** @param systemLook what the captioning settings of the system want, null when it has none. */
@Composable
internal fun SubtitleStyleSettings(
    preferences: SubtitlePreferences,
    systemLook: SubtitleLook? = systemSubtitleLook(),
) {
    var style by remember { mutableStateOf(preferences.style) }
    var usesSystemStyle by remember { mutableStateOf(preferences.usesSystemStyle) }
    val change = { changed: SubtitleStyle ->
        preferences.style = changed
        style = changed
    }
    val usedSystemLook = systemLook?.takeIf { usesSystemStyle }
    val look = style.toLook().run { usedSystemLook?.copy(margin = margin) ?: this }

    Column {
        SettingsHeading("Look of subtitles")
        Text(
            text = "Used on this device for all subtitles that are text. Those of Blu-rays and DVDs are pictures, which can't be changed.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Box(
            Modifier
                .padding(16.dp)
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .aspectRatio(16f / 9)
                .clip(RoundedCornerShape(8.dp))
                .background(examplePicture),
        ) { Subtitles(cues = exampleCues, bottomInset = 0.dp, look = look) }
        if (systemLook != null) {
            ToggleRow(
                label = "Use the captioning settings of the system",
                description = "For the size, the colors and the font",
                isChecked = usesSystemStyle,
                isEnabled = true,
                onCheckedChange = {
                    preferences.usesSystemStyle = it
                    usesSystemStyle = it
                },
            )
        }
        val isEnabled = usedSystemLook == null
        ChoiceRow(
            label = "Size",
            description = "Compared to the picture",
            options = sizes,
            selected = style.size,
            isEnabled = isEnabled,
            onSelect = { change(style.copy(size = it)) },
        )
        ChoiceRow(
            label = "Color",
            description = "Gray is easier on the eyes in a dark room",
            options = colors,
            selected = style.color,
            isEnabled = isEnabled,
            onSelect = { change(style.copy(color = it)) },
        )
        ChoiceRow(
            label = "Background",
            description = "Keeps the text readable on any picture",
            options = backgrounds,
            selected = style.background,
            isEnabled = isEnabled,
            onSelect = { change(style.copy(background = it)) },
        )
        ChoiceRow(
            label = "Position",
            description = "The distance from the bottom",
            options = positions,
            selected = style.position,
            isEnabled = true,
            onSelect = { change(style.copy(position = it)) },
        )
    }
}
