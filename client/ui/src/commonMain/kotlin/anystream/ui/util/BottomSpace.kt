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

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** What covers the lower end of a screen, like the tabs. Null outside of the app, where only the bar of the system does. */
internal val LocalBottomSpace = compositionLocalOf<Dp?> { null }

/** What lists leave free at their end, so they can scroll behind the bars at the bottom. */
@Composable
internal fun navigationBarHeight(): Dp =
    LocalBottomSpace.current ?: (systemBarHeight() + if (LocalKeyFocus.current.isTelevision) TV_MARGIN else 0.dp)

@Composable
internal fun systemBarHeight(): Dp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** For columns that scroll, after the modifier for that. */
@Composable
internal fun Modifier.bottomInset(): Modifier = padding(bottom = navigationBarHeight())
