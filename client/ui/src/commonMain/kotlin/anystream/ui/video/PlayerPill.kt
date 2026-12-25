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
package anystream.ui.video

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.prefersReducedMotion

/** Dark enough for the text on a bright picture. */
internal val PILL_COLOR = Color.Black.copy(alpha = 0.7f)

private const val PRESSED_SCALE = 0.96f

/** Goes on somewhere else in the video, or behind it. */
internal class PillAction(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

/**
 * A button with a text on the picture.
 *
 * @param isHighlighted looks like the mouse is over it.
 * @param timeLeft from 1 to 0, null without a time. Only read while drawing.
 * @param onPressChange with whether a finger or key is on it.
 */
@Composable
internal fun PlayerPill(
    label: String,
    icon: ImageVector,
    isHighlighted: Boolean,
    timeLeft: (() -> Float)?,
    onClick: () -> Unit,
    onPressChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    val isPressed by interactions.collectIsPressedAsState()
    val currentOnPressChange by rememberUpdatedState(onPressChange)
    if (isPressed) {
        DisposableEffect(Unit) {
            currentOnPressChange(true)
            onDispose { currentOnPressChange(false) }
        }
    }
    var isFocused by remember { mutableStateOf(false) }
    val isReduced = prefersReducedMotion()
    val highlight = animateFloatAsState(
        targetValue = if (isHighlighted || isHovered || isFocused) 1f else 0f,
        animationSpec = if (isReduced) snap() else Motion.enter(),
    )
    val scale = animateFloatAsState(
        targetValue = if (isPressed) PRESSED_SCALE else 1f,
        animationSpec = if (isReduced) snap() else Motion.enter(Motion.QUICK),
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }.onFocusChanged { isFocused = it.isFocused }
            .heightIn(min = PLAYER_BUTTON_SIZE)
            .clip(CircleShape)
            .drawBehind {
                drawPill(highlight.value, isFocused)
                timeLeft?.let { drawTime(it()) }
            }.clickable(interactions, LocalIndication.current, role = Role.Button, onClick = onClick)
            .padding(start = Space.l, end = Space.m),
    ) {
        Text(label, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(PLAYER_ICON_SIZE))
    }
}

private fun DrawScope.drawPill(
    highlight: Float,
    isFocused: Boolean,
) {
    val radius = CornerRadius(size.height / 2)
    drawRoundRect(PILL_COLOR, cornerRadius = radius)
    drawRoundRect(Color.White, cornerRadius = radius, alpha = 0.16f * highlight)
    val stroke = (if (isFocused) 2.dp else 1.dp).toPx()
    drawRoundRect(
        color = Color.White,
        topLeft = Offset(stroke / 2, stroke / 2),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius((size.height - stroke) / 2),
        style = Stroke(stroke),
        alpha = if (isFocused) 1f else 0.2f + 0.2f * highlight,
    )
}

/** A thin line between the round ends. */
private fun DrawScope.drawTime(left: Float) {
    if (left <= 0f) return
    val start = size.height / 2
    val y = size.height - 5.dp.toPx()
    drawLine(
        color = Color.White.copy(alpha = 0.6f),
        start = Offset(start, y),
        end = Offset(start + (size.width - 2 * start) * left, y),
        strokeWidth = 2.dp.toPx(),
        cap = StrokeCap.Round,
    )
}
