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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.ui.util.ComposePlatform
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.composePlatform

/** Content that is loaded again by pulling it down on touch devices. */
@Composable
internal fun RefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    indicatorPadding: Dp = 0.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    // Turning the wheel of a mouse would pull as well.
    if (composePlatform == ComposePlatform.DESKTOP) {
        Box(modifier.fillMaxSize(), content = content)
        return
    }
    val state = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        state = state,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = state,
                isRefreshing = isRefreshing,
                containerColor = Color(0xFF35383F),
                color = Color.White,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = indicatorPadding),
            )
        },
        modifier = modifier.fillMaxSize(),
        content = content,
    )
}

/** Shows [message] for some seconds. */
@Composable
internal fun MessageBar(
    message: String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hostState = remember { SnackbarHostState() }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        hostState.showSnackbar(message)
        currentOnDismiss()
    }
    SnackbarHost(hostState, modifier) { data ->
        Snackbar(
            containerColor = Color(0xFF35383F),
            contentColor = Color.White,
            modifier = Modifier.padding(12.dp),
        ) {
            Text(data.visuals.message)
        }
    }
}

/** What lists leave free at their end, so they can scroll behind the navigation bar. */
@Composable
internal fun navigationBarHeight(): Dp {
    val margin = if (LocalKeyFocus.current.isTelevision) TV_MARGIN else 0.dp
    return WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + margin
}
