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

import kotlin.math.ceil

/** A strip's seed.xy runs from 0 to 1 along its length and -1 to 1 across it. */
internal fun shader(
    colors: IntArray,
    code: ShaderCode,
    build: SceneMesh.() -> Unit,
) = ShaderScene(colors, code, { size, light -> SceneMesh(size, light).apply(build) })

internal fun SceneMesh.across(stride: Int) = ceil(2 * x / stride).toInt() + 2
