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
package anystream.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Whether the app runs on a TV, where a remote control moves the focus. */
@Composable
internal expect fun isTelevision(): Boolean

/** Whether the window lost the focus while the key was held. */
internal expect val KeyEvent.isCanceled: Boolean

/** What is free at the start of a screen, and on both sides of lists. The tabs of TVs keep more of that side free. */
internal val screenMargin: Dp
    @Composable get() = when {
        LocalKeyFocus.current.isTelevision || windowSize == WindowSize.COMPACT -> 16.dp
        windowSize == WindowSize.LARGE -> 32.dp
        else -> 24.dp
    }

/** What is free at the end of a screen, TVs may cut off the edges. */
internal val screenEndMargin: Dp
    @Composable get() = if (LocalKeyFocus.current.isTelevision) TV_SIDE_MARGIN else screenMargin

internal val TV_SIDE_MARGIN = 48.dp
internal val TV_MARGIN = 24.dp
