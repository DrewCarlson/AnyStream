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

internal val echoShader = shader(
    intArrayOf(0x0a071e, 0x793dff, 0xff865c, 0xfffac0, 0x49236e),
    ShaderPrograms.echo,
) {
    shape(0)
    val spacing = if (reduced) 1.35f else 1f
    val rings = kotlin.math.ceil(19f / spacing).toInt()
    for (row in -rings..rings) {
        for (col in -rings..rings) {
            val ix = col + row * .5f
            val r = spacing * kotlin.math.hypot(ix, row * .8660254f)
            if (r !in 1.7f..16f || (kotlin.math.abs(ix) - 1) * spacing * 30.31f > x) continue
            val seed = noise(527 + row * 43 + col)
            repeat(if (seed < .59f) 9 else 7) { shape(1, col, it, row, a = spacing, b = seed) }
        }
    }
    shape(2)
    shape(3)
    repeat(6) { i -> for (k in 4..7) shape(k, i) }
}
