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
package anystream.ui.music.visualizer

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.StateFlow

@Composable
internal actual fun TelevisionCanvas(
    frames: StateFlow<SceneFrame>,
    scene: Int,
    limit: Int,
    onRenderTime: (Float) -> Unit,
    modifier: Modifier,
) = SceneCanvas(frames, active = true, modifier = modifier)

// Desktop keeps the shared Canvas in the cover slot.
@Composable
internal actual fun MobileShader(
    frames: StateFlow<SceneFrame>,
    scene: Int,
    limit: Int,
    onRenderTime: (Float) -> Unit,
    onReady: () -> Unit,
    onFailure: () -> Unit,
    modifier: Modifier,
) = Unit
