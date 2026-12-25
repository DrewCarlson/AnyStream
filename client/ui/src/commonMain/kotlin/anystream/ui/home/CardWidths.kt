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
package anystream.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize
import kotlin.math.floor

private val TV_POSTER_WIDTH = 120.dp

/** How much of the last card in sight is shown at least, and how much is cut off. */
private const val MIN_PEEK = 0.25f

/** How much of the size of the text the cards follow, and how far. */
private const val TEXT_SHARE = 0.5f
private const val MAX_TEXT_SCALE = 1.5f

/** Of the cards in the rows of the home screen. */
@Immutable
internal data class CardWidths(
    val poster: Dp,
    val still: Dp,
) {
    /** Albums are as high as the posters next to them. */
    val cover: Dp get() = poster / POSTER_ASPECT_RATIO
}

/** @param available the width of the rows, null on TVs, where a row moves below the focused card. */
@Composable
internal fun cardWidths(available: Dp?): CardWidths {
    val size = windowSize
    if (available == null) {
        return CardWidths(if (LocalKeyFocus.current.isTelevision) TV_POSTER_WIDTH else size.posterWidth, size.stillWidth)
    }
    val scale = (1f + (LocalDensity.current.fontScale - 1f) * TEXT_SHARE).coerceIn(1f, MAX_TEXT_SCALE)
    val rowWidth = available - screenMargin
    return CardWidths(
        poster = peekingWidth(size.posterWidth * scale, size.cardSpacing, rowWidth),
        still = peekingWidth(size.stillWidth * scale, size.cardSpacing, rowWidth),
    )
}

/** Close to [width], so that the last card in sight is cut off and shows that the row goes on. */
internal fun peekingWidth(
    width: Dp,
    spacing: Dp,
    available: Dp,
): Dp {
    val count = available / (width + spacing)
    val whole = floor(count)
    val part = count - whole
    val shownCount = when {
        whole < 1f -> 1f + MIN_PEEK
        part < MIN_PEEK -> whole + MIN_PEEK
        part > 1f - MIN_PEEK -> whole + 1f - MIN_PEEK
        else -> return width
    }
    return available / shownCount - spacing
}
