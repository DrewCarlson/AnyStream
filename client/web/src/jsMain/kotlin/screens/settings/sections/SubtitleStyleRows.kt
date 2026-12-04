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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.SubtitleBackground
import anystream.client.SubtitleColor
import anystream.client.SubtitlePosition
import anystream.client.SubtitleSize
import anystream.client.SubtitleStyle
import anystream.models.SubtitleCue
import anystream.screens.SubtitleOverlay
import org.jetbrains.compose.web.dom.Div
import kotlin.time.Duration.Companion.ZERO

private val sizes = SubtitleSize.entries.map { it to it.label }
private val colors = SubtitleColor.entries.map { it to it.label }
private val backgrounds = SubtitleBackground.entries.map { it to it.label }
private val positions = SubtitlePosition.entries.map { it to it.label }

private val exampleCues = listOf(SubtitleCue(ZERO, ZERO, "This is how <i>subtitles</i> look"))

/** How text subtitles look in this browser, with an example. */
@Composable
internal fun SubtitleStyleRows() {
    val preferences = LocalAnyStreamClient.current.playbackPreferences.subtitles
    var look by remember { mutableStateOf(preferences.style) }
    val change = { changed: SubtitleStyle ->
        preferences.style = changed
        look = changed
    }
    Div({ classes("as-subtitle-preview") }) { SubtitleOverlay(exampleCues, look, isRaised = false) }
    SelectRow(
        label = "Size of subtitles on this device",
        description = "For all subtitles that are text. Those of Blu-rays and DVDs are pictures, which can't be changed.",
        options = sizes,
        selected = look.size,
        isEnabled = true,
    ) { change(look.copy(size = it)) }
    SelectRow(
        label = "Color of subtitles on this device",
        description = "Gray is easier on the eyes in a dark room",
        options = colors,
        selected = look.color,
        isEnabled = true,
    ) { change(look.copy(color = it)) }
    SelectRow(
        label = "Background of subtitles on this device",
        description = "Keeps the text readable on any picture",
        options = backgrounds,
        selected = look.background,
        isEnabled = true,
    ) { change(look.copy(background = it)) }
    SelectRow(
        label = "Position of subtitles on this device",
        description = "The distance from the bottom",
        options = positions,
        selected = look.position,
        isEnabled = true,
    ) { change(look.copy(position = it)) }
}
