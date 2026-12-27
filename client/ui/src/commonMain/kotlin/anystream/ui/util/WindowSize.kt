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
package anystream.ui.util

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

/**
 * How much fits into the window. All layouts depend on it instead of their own widths, so they change together.
 *
 * @param posterWidth of the cards in a row.
 * @param stillWidth of the cards in a row that show a scene.
 * @param minGridPosterWidth of the posters in a grid, which grow until they fill it.
 */
internal enum class WindowSize(
    val posterWidth: Dp,
    val stillWidth: Dp,
    val minGridPosterWidth: Dp,
    val cardSpacing: Dp,
) {
    /** Phones, and small ones in landscape as well. */
    COMPACT(posterWidth = 120.dp, stillWidth = 220.dp, minGridPosterWidth = 96.dp, cardSpacing = 12.dp),

    /** Tablets in portrait and everything that is wide but not high, like phones in landscape. */
    MEDIUM(posterWidth = 150.dp, stillWidth = 280.dp, minGridPosterWidth = 140.dp, cardSpacing = 16.dp),

    /** As wide as [MEDIUM], but seen as a whole. The focus moves from card to card, so more of them fit. Never the result of [of]. */
    TELEVISION(posterWidth = 96.dp, stillWidth = 184.dp, minGridPosterWidth = 88.dp, cardSpacing = 12.dp),

    /** Unfolded phones, large tablets in portrait and small windows on a desktop. */
    EXPANDED(posterWidth = 180.dp, stillWidth = 320.dp, minGridPosterWidth = 160.dp, cardSpacing = 16.dp),

    /** Tablets in landscape and windows on a desktop, with room for another column. */
    LARGE(posterWidth = 200.dp, stillWidth = 360.dp, minGridPosterWidth = 180.dp, cardSpacing = 16.dp),
    ;

    companion object {
        fun of(window: DpSize): WindowSize =
            when {
                window.width < SIDE_TABS_WIDTH -> COMPACT
                window.height < 480.dp && window.width < 800.dp -> COMPACT
                window.width < 840.dp || window.height < SHORT_HEIGHT -> MEDIUM
                window.width < 1080.dp -> EXPANDED
                else -> LARGE
            }

        /** Whether the list of the settings fits beside its pages. */
        fun hasListBeside(window: DpSize): Boolean = window.width >= SIDE_TABS_WIDTH && window.height >= SHORT_HEIGHT
    }
}

private val SIDE_TABS_WIDTH = 600.dp
private val SHORT_HEIGHT = 600.dp

internal val windowSize: WindowSize
    @Composable get() = if (LocalKeyFocus.current.isTelevision) WindowSize.TELEVISION else fromWindow(WindowSize::of)

/** Whether the tabs are at the side, because a bar at the bottom would take too much of the height. */
internal val hasSideTabs: Boolean
    @Composable get() = fromWindow { it.width >= SIDE_TABS_WIDTH }

/** Always on a TV, which is seen as a whole. */
@Composable
internal fun hasListBeside(isTelevision: Boolean): Boolean = isTelevision || fromWindow(WindowSize::hasListBeside)

/** Whether the list beside a page has to leave more of the width to it. */
internal val isNarrowWindow: Boolean
    @Composable get() = fromWindow { it.width < 840.dp }

/** Whether text fits beside a large picture, which needs more than what the tabs leave of the smallest tablets. */
internal val hasWideDetails: Boolean
    @Composable get() = fromWindow { WindowSize.of(it) >= WindowSize.MEDIUM && it.width >= 720.dp }

/** Whether decoration has to leave the height to what can be used. */
internal val isShortWindow: Boolean
    @Composable get() = fromWindow { it.height < SHORT_HEIGHT }

/** Keeps the end of a row close to its start in large windows. Belongs inside of what scrolls, so the margins scroll too. */
internal fun Modifier.listWidth(): Modifier =
    fillMaxWidth()
        .wrapContentWidth()
        .widthIn(max = 720.dp)
        .fillMaxWidth()

/** Only recomposes when the result changes, not for every step while a window is resized. */
@Composable
private fun <T> fromWindow(read: (DpSize) -> T): T {
    val window = LocalWindowInfo.current
    val value by remember(window) { derivedStateOf { read(window.containerDpSize) } }
    return value
}
