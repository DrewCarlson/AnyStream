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

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.prefersReducedMotion

/** Around what opens over the picture, like the playback options. */
internal val MENU_SCRIM = Color.Black.copy(alpha = 0.4f)

internal val MENU_SHAPE = Corners.medium

@Composable
internal fun playerFadeIn(): EnterTransition = if (prefersReducedMotion()) EnterTransition.None else fadeIn(Motion.enter())

@Composable
internal fun playerFadeOut(): ExitTransition = if (prefersReducedMotion()) ExitTransition.None else fadeOut(Motion.exit())

/** For what opens over the picture and closes at once. */
@Composable
internal fun Modifier.fadesIn(): Modifier {
    if (prefersReducedMotion()) return this
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) { alpha.animateTo(1f, Motion.enter()) }
    return graphicsLayer { this.alpha = alpha.value }
}

@Composable
internal fun MenuTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.titleLarge,
        modifier = modifier.padding(horizontal = Space.s).semantics { heading() },
    )
}

/** Above a group of options. */
@Composable
internal fun MenuGroupTitle(text: String) {
    Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        modifier = Modifier.padding(horizontal = Space.s, vertical = Space.xs).semantics { heading() },
    )
}
