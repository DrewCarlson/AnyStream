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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.UserMediaState

/** How much of a title was watched, on top of its image. */
@Composable
internal fun BoxScope.WatchedOverlay(state: UserMediaState?) {
    if (state == null) return
    val unwatchedCount = state.unwatchedCount ?: 0
    if (state.isWatched) {
        Icon(
            imageVector = Icons.Default.Check,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .background(scrimColor, CircleShape)
                .padding(4.dp)
                .size(14.dp),
        )
    } else if (unwatchedCount > 0) {
        Text(
            text = if (unwatchedCount > 999) "999+" else unwatchedCount.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .height(22.dp)
                .widthIn(min = 22.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape)
                .wrapContentHeight()
                .padding(horizontal = 5.dp)
                .clearAndSetSemantics {},
        )
    }
    state.progress?.let { WatchedProgress(it, Modifier.align(Alignment.BottomCenter).clearAndSetSemantics {}) }
}

@Composable
internal fun WatchedProgress(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    LinearProgressIndicator(
        progress = { progress },
        modifier = modifier.fillMaxWidth().height(3.dp),
        trackColor = Color(0x66FFFFFF),
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}
