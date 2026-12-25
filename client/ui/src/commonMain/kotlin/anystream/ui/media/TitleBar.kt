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
package anystream.ui.media

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.ui.components.BackButton
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.prefersReducedMotion

/** What a page leaves free at its top for the [TitleBar], unless a picture is there. TVs have none. */
internal val titleBarHeight: Dp
    @Composable get() = if (LocalKeyFocus.current.isTelevision) 0.dp else 56.dp

/**
 * The button to go back on top of a page. It becomes a bar with the [title] once that has scrolled away.
 *
 * @param isCollapsed read in here, so that scrolling doesn't recompose the page.
 * @param content what is below for a keyboard, null while there is nothing.
 * @param topInset what the bar of the system covers, unless the page already ends below it.
 */
@Composable
internal fun TitleBar(
    title: String,
    isCollapsed: () -> Boolean,
    content: FocusRequester?,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
) {
    if (LocalKeyFocus.current.isTelevision) return
    val shown = animateFloatAsState(
        targetValue = if (isCollapsed()) 1f else 0f,
        animationSpec = if (prefersReducedMotion()) snap() else Motion.enter(),
    )
    val barColor = MaterialTheme.colorScheme.background
    val buttonColor = MaterialTheme.colorScheme.surfaceContainerHigh
    Row(
        modifier = modifier
            .fillMaxWidth()
            // What is hidden behind the bar can't be pressed.
            .then(if (isCollapsed()) Modifier.pointerInput(Unit) {} else Modifier)
            .drawBehind { drawRect(barColor, alpha = shown.value) }
            .padding(top = topInset)
            .height(titleBarHeight)
            .padding(start = Space.xxs, end = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackButton(
            onClick = onBackClick,
            modifier = Modifier
                .then(if (content == null) Modifier else Modifier.focusProperties { down = content })
                .drawBehind { drawCircle(buttonColor, alpha = 0.8f * (1f - shown.value)) },
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(start = Space.xs)
                .graphicsLayer {
                    alpha = shown.value
                    translationY = (1f - shown.value) * Space.xs.toPx()
                }
                // The page has it as a heading.
                .clearAndSetSemantics {},
        )
    }
}

/** Whether the start of the list has moved further than [distance], for a [TitleBar]. */
@Composable
internal fun LazyListState.isScrolledPast(distance: Dp): () -> Boolean {
    val pixels = with(LocalDensity.current) { distance.roundToPx() }
    return remember(this, pixels) { derivedStateOf { firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > pixels }::value }
}

@Composable
internal fun LazyGridState.isScrolledPast(distance: Dp): () -> Boolean {
    val pixels = with(LocalDensity.current) { distance.roundToPx() }
    return remember(this, pixels) { derivedStateOf { firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > pixels }::value }
}

/** Fades in what takes the place of its skeleton. [isEnabled] must not change. */
@Composable
internal fun Modifier.fadesIn(isEnabled: Boolean): Modifier {
    if (!isEnabled || prefersReducedMotion()) return this
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(alpha) { alpha.animateTo(1f, Motion.enter()) }
    return graphicsLayer { this.alpha = alpha.value }
}
