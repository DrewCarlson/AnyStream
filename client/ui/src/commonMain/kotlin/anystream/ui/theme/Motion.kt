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
package anystream.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween

/** How things move. Only opacity, translation and scale change, so that nothing has to be measured again. */
internal object Motion {
    /** What reacts to a touch, in milliseconds. */
    const val QUICK = 120

    /** What appears or changes in place. */
    const val STANDARD = 200

    /** A whole screen. */
    const val SCREEN = 260

    val Enter = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val Exit = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    fun <T> enter(duration: Int = STANDARD): FiniteAnimationSpec<T> = tween(duration, easing = Enter)

    fun <T> exit(duration: Int = QUICK): FiniteAnimationSpec<T> = tween(duration, easing = Exit)
}
