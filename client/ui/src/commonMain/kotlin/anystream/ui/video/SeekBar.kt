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
package anystream.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp

/** High enough for a finger, the visible bar is much thinner. */
internal val SEEK_BAR_HEIGHT = 32.dp

/**
 * Shows the position as a fraction of the duration. While the user drags, [scrubbed] is the
 * position below the finger and [onSeek] is only called at the end.
 */
@Composable
internal fun SeekBar(
    progress: Float,
    buffered: Float,
    scrubbed: Float?,
    onScrub: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnScrub by rememberUpdatedState(onScrub)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val shown = (scrubbed ?: progress).coerceIn(0f, 1f)
    BoxWithConstraints(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .fillMaxWidth()
            .height(SEEK_BAR_HEIGHT)
            .semantics {
                contentDescription = "Position"
                progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                setProgress { target ->
                    onSeek(target.coerceIn(0f, 1f))
                    true
                }
            }.pointerInput(Unit) {
                awaitEachGesture {
                    fun fractionAt(x: Float) = (x / size.width).coerceIn(0f, 1f)

                    val down = awaitFirstDown()
                    down.consume()
                    var target = fractionAt(down.position.x)
                    try {
                        currentOnScrub(target)
                        val isReleased = drag(down.id) { change ->
                            change.consume()
                            target = fractionAt(change.position.x)
                            currentOnScrub(target)
                        }
                        if (isReleased) currentOnSeek(target)
                    } finally {
                        currentOnScrub(null)
                    }
                }
            },
    ) {
        val bar = Modifier.height(if (scrubbed == null) 6.dp else 8.dp)
        Spacer(bar.fillMaxWidth().background(Color.White.copy(alpha = 0.3f)))
        Spacer(bar.fillMaxWidth(buffered.coerceIn(0f, 1f)).background(Color.White.copy(alpha = 0.4f)))
        Spacer(bar.fillMaxWidth(shown).background(Color.Red))
        val handleSize = if (scrubbed == null) 12.dp else 18.dp
        Spacer(
            Modifier
                .offset(x = (maxWidth - handleSize) * shown)
                .size(handleSize)
                .background(Color.Red, CircleShape),
        )
    }
}
