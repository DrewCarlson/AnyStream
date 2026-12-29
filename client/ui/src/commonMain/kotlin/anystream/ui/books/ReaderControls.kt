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
package anystream.ui.books

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.keepScreenOn
import anystream.ui.components.ScreenHeader
import anystream.ui.theme.Motion
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_SIDE_MARGIN
import anystream.ui.util.screenMargin
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.minutes

/** Large text would be seen through the bars of a TV. */
private val barColor: Color
    @Composable get() = if (LocalKeyFocus.current.isTelevision) colors.background else colors.background.copy(alpha = 0.8f)

/** Nobody reads a page for longer, the TV may protect its screen then. */
private val LONGEST_PAGE = 20.minutes

internal val SHOW_BARS_KEYS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

@Composable
internal fun ReaderBar(
    isVisible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) = AnimatedVisibility(isVisible, modifier, enter = fadeIn(tween(Motion.STANDARD)), exit = fadeOut(tween(Motion.STANDARD))) { content() }

/** @param contentPadding what TVs may cut off, the bar still reaches to the edge. */
@Composable
internal fun ReaderHeader(
    title: String,
    onBackClick: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit,
) {
    val margin = if (LocalKeyFocus.current.isTelevision) TV_SIDE_MARGIN else screenMargin
    ScreenHeader(
        title = title,
        onBackClick = onBackClick,
        modifier = modifier.background(barColor).padding(top = contentPadding.calculateTopPadding()),
        margin = margin,
        endMargin = margin,
        actions = actions,
    )
}

/** See [ReaderHeader]. */
@Composable
internal fun ReaderFooter(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) = Box(
    modifier = modifier.fillMaxWidth().background(barColor).padding(bottom = contentPadding.calculateBottomPadding()),
    contentAlignment = Alignment.Center,
) { content() }

/** @param lastInput changes with every key. */
@Composable
internal fun Modifier.keepsScreenOnToRead(lastInput: Any?): Modifier {
    if (!LocalKeyFocus.current.isTelevision) return keepScreenOn()
    var isReading by remember { mutableStateOf(true) }
    LaunchedEffect(lastInput) {
        isReading = true
        delay(LONGEST_PAGE)
        isReading = false
    }
    return if (isReading) keepScreenOn() else this
}
