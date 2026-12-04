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
package anystream.ui.video

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import anystream.client.SubtitleBackground
import anystream.client.SubtitlePosition
import anystream.client.SubtitlePreferences
import anystream.client.SubtitleStyle
import anystream.ui.util.systemSubtitleLook

internal enum class SubtitleEdge { NONE, OUTLINE, SHADOW }

/** How text subtitles are drawn. The system can want more than a [SubtitleStyle] offers. */
@Immutable
internal data class SubtitleLook(
    val scale: Float = 1f,
    val color: Color = Color.White,
    val edge: SubtitleEdge = SubtitleEdge.OUTLINE,
    val edgeColor: Color = Color.Black,
    /** Directly behind the text. */
    val background: Color = Color.Transparent,
    /** Around the [background]. */
    val window: Color = Color.Transparent,
    val fontFamily: FontFamily? = null,
    /** Below the text, compared to the height of the picture. */
    val margin: Float = SubtitlePosition.NORMAL.margin.toFloat(),
)

internal fun SubtitleStyle.toLook(): SubtitleLook =
    SubtitleLook(
        scale = size.scale.toFloat(),
        color = Color(color.rgb).copy(alpha = 1f),
        edge = if (background == SubtitleBackground.OUTLINE) SubtitleEdge.OUTLINE else SubtitleEdge.NONE,
        background = Color.Black.copy(alpha = background.opacity.toFloat()),
        margin = position.margin.toFloat(),
    )

/** What the user has chosen, the player is created again after a change. */
@Composable
internal fun rememberSubtitleLook(preferences: SubtitlePreferences): SubtitleLook {
    val style = remember(preferences) { preferences.style }
    val systemLook = systemSubtitleLook().takeIf { remember(preferences) { preferences.usesSystemStyle } }
    // The system has no setting for the position.
    return remember(style, systemLook) { style.toLook().run { systemLook?.copy(margin = margin) ?: this } }
}
