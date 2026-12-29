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
package anystream.ui.requests

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.presentation.requests.RequestMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import kotlinx.coroutines.delay

private const val MESSAGE_MILLIS = 6_000L
private val HEADER_HEIGHT = 56.dp

/** What is new about the requests of the user, for some seconds above all screens. A TV only shows it, its button would take the focus. */
@Composable
internal fun RequestMessageBar(
    message: RequestMessage?,
    isTelevision: Boolean,
    modifier: Modifier = Modifier,
) {
    val notice = message?.notice ?: return
    val currentOnShown by rememberUpdatedState(message.onShown)
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(notice.until) {
        // Those who need more time to read or to press something can get it from the system.
        val recommended = accessibility?.calculateRecommendedTimeoutMillis(MESSAGE_MILLIS, containsText = true, containsControls = true)
        delay(recommended ?: MESSAGE_MILLIS)
        currentOnShown()
    }
    Surface(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            // The buttons at the top of a page can still be pressed.
            .padding(top = if (isTelevision) 0.dp else HEADER_HEIGHT)
            .padding(if (isTelevision) Space.xl else Space.s)
            .widthIn(max = 480.dp),
        color = colors.surfaceContainerHighest,
        contentColor = Color.White,
        shape = Corners.medium,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = Space.m, top = Space.xs, end = if (isTelevision) Space.m else Space.xs, bottom = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .padding(vertical = Space.xs)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(notice.title, style = MaterialTheme.typography.titleSmall)
                notice.text?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!isTelevision) TextButton(onClick = message.onOpen) { Text("Open") }
        }
    }
}
