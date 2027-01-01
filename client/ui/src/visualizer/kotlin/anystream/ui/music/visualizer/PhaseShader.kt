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

// Sample the moving field on a grid. Interpolating the field before choosing
// the contour preserves the joins between pools without CPU path tracing.
internal val phaseShader = shader(
    intArrayOf(
        0x132455,
        0x1a4d91,
        0x148ca8,
        0x44e1c6,
        0xfff7c3,
        0xffaa52,
        0xff4d37,
        0xb81750,
        0x3a0e43,
        0x100c28,
        0x090e2b,
        0xffefaf,
        0x080d27,
    ),
    ShaderPrograms.phase,
) {
    val step = maxOf(if (reduced) 7.5f else 4.5f, x / 200)
    val rows = ceil(2 * y / step).toInt()
    val cols = ceil(2 * x / step).toInt()
    repeat(rows) { shape(0, it, steps = cols, a = rows.toFloat()) }
}
