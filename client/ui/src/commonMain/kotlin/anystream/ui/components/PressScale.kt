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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import anystream.ui.theme.Motion
import anystream.ui.util.focusRing
import anystream.ui.util.focusShape
import anystream.ui.util.prefersReducedMotion

private const val PRESSED_SCALE = 0.97f

/** [focusShape] for a card, in the same layer that makes it a little smaller while it is pressed. */
@Composable
internal fun Modifier.pressScale(
    interactions: InteractionSource,
    shape: Shape,
): Modifier {
    if (prefersReducedMotion()) return focusShape(shape)
    val isPressed by interactions.collectIsPressedAsState()
    val scale = animateFloatAsState(if (isPressed) PRESSED_SCALE else 1f, Motion.enter(Motion.QUICK))
    return focusRing(shape).graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        this.shape = shape
        clip = true
    }
}
