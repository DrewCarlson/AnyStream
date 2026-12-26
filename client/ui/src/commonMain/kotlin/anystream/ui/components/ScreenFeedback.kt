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
package anystream.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.ComposePlatform
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.composePlatform
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin

/** Content that is loaded again by pulling it down on touch devices. TVs need a [RefreshButton] on the screen. */
@Composable
internal fun RefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    indicatorPadding: Dp = 0.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    // Turning the wheel of a mouse would pull as well, and so would moving the focus up.
    val keyFocus = LocalKeyFocus.current
    if (composePlatform == ComposePlatform.DESKTOP || keyFocus.isTelevision) {
        Box(modifier.fillMaxSize(), content = content)
        return
    }
    val state = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        state = state,
        enabled = !keyFocus.isShown,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = state,
                isRefreshing = isRefreshing,
                containerColor = colors.surfaceContainerHighest,
                color = Color.White,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = indicatorPadding),
            )
        },
        modifier = modifier.fillMaxSize(),
        content = content,
    )
}

/** Loads the content of a [RefreshBox] again on TVs, where nothing can be pulled down. */
@Composable
internal fun RefreshButton(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!LocalKeyFocus.current.isTelevision) return
    Box(modifier, contentAlignment = Alignment.Center) {
        RoundIconButton(
            icon = Icons.Rounded.Refresh,
            label = "Refresh",
            onClick = { if (!isRefreshing) onRefresh() },
            isFilled = false,
            state = if (isRefreshing) "Refreshing" else null,
        )
        if (isRefreshing) CircularProgressIndicator(Modifier.size(36.dp).clearAndSetSemantics {}, color = Color.White, strokeWidth = 2.dp)
    }
}

/** Shows [message] for some seconds, longer with a button for [onUndo]. */
@Composable
internal fun MessageBar(
    message: String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onUndo: (() -> Unit)? = null,
) {
    val hostState = remember { SnackbarHostState() }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnUndo by rememberUpdatedState(onUndo)
    val canUndo = onUndo != null
    LaunchedEffect(message, canUndo) {
        if (message == null) return@LaunchedEffect
        val result = if (canUndo) {
            hostState.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Long)
        } else {
            hostState.showSnackbar(message)
        }
        if (result == SnackbarResult.ActionPerformed) currentOnUndo?.invoke() else currentOnDismiss()
    }
    SnackbarHost(hostState, modifier) { data ->
        Snackbar(
            containerColor = colors.surfaceContainerHighest,
            contentColor = Color.White,
            modifier = Modifier.padding(Space.s),
            action = data.visuals.actionLabel?.let { label ->
                { TextButton(onClick = data::performAction) { Text(label) } }
            },
        ) {
            Text(data.visuals.message)
        }
    }
}

/** The space around the cards of a grid. */
@Composable
internal fun gridPadding(): PaddingValues =
    PaddingValues(start = screenMargin, top = Space.xs, end = screenEndMargin, bottom = Space.xs + navigationBarHeight())

/** Shows that newer content is on its way, while the former one stays. Its place is always kept free. */
@Composable
internal fun UpdatingBar(
    isUpdating: Boolean,
    label: String,
) {
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        val isStill = prefersReducedMotion()
        AnimatedVisibility(
            visible = isUpdating,
            enter = if (isStill) EnterTransition.None else fadeIn(Motion.enter()),
            exit = if (isStill) ExitTransition.None else fadeOut(Motion.exit()),
        ) {
            LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = label })
        }
    }
}
