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
import androidx.compose.runtime.setValue
import anystream.client.SubtitleStyle
import anystream.models.SubtitleCue
import anystream.screens.SubtitleOverlay
import org.jetbrains.compose.web.dom.Div
import kotlin.time.Duration.Companion.ZERO

private val exampleCues = listOf(SubtitleCue(ZERO, ZERO, "This is how <i>subtitles</i> look"))

/** How text subtitles look with this [style]. */
@Composable
internal fun SubtitlePreview(style: SubtitleStyle) {
    Div({ classes("as-subtitle-preview") }) { SubtitleOverlay(exampleCues, style, isRaised = false) }
}
