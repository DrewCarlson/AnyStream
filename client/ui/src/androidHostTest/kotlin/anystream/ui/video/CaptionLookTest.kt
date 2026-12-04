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

import android.view.accessibility.CaptioningManager.CaptionStyle
import androidx.compose.ui.graphics.Color
import anystream.ui.util.captionLook
import kotlin.test.Test
import kotlin.test.assertEquals

class CaptionLookTest {
    private val yellow = 0xFFFFFF00.toInt()
    private val black = 0xFF000000.toInt()

    @Test
    fun `what the user has left to the app looks like without the settings of the system`() {
        val look = captionLook(1f, color = null, background = null, window = null, edgeType = null, edgeColor = null)
        assertEquals(SubtitleLook(), look)
    }

    @Test
    fun `everything that is set is used`() {
        val look = captionLook(
            fontScale = 1.5f,
            color = yellow,
            background = black,
            window = yellow,
            edgeType = CaptionStyle.EDGE_TYPE_DROP_SHADOW,
            edgeColor = yellow,
        )
        val expected = SubtitleLook(
            scale = 1.5f,
            color = Color.Yellow,
            edge = SubtitleEdge.SHADOW,
            edgeColor = Color.Yellow,
            background = Color.Black,
            window = Color.Yellow,
        )
        assertEquals(expected, look)
    }

    @Test
    fun `text without a box keeps an outline unless the user doesn't want one`() {
        fun edge(
            background: Int?,
            type: Int?,
        ) = captionLook(1f, color = null, background, window = null, type, edgeColor = null).edge
        assertEquals(SubtitleEdge.OUTLINE, edge(background = 0, type = null))
        assertEquals(SubtitleEdge.NONE, edge(background = black, type = null))
        assertEquals(SubtitleEdge.NONE, edge(background = null, type = CaptionStyle.EDGE_TYPE_NONE))
    }
}
