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

internal val reefShader = shader(
    intArrayOf(
        0x902872,
        0xff9676,
        0xff8663,
        0xd15ff5,
        0x6bf3ae,
        0x311140,
        0x230f32,
        0xffeabe,
        0x10091e,
        0xffffff,
        0xffc745,
        0xffcb54,
        0xffffd1,
        0xffad47,
        0xfff8dc,
    ),
    ShaderPrograms.reef,
) {
    shape(0)
    repeat(180) { shape(1, it, a = noise(it), b = noise(it + 7)) }
    repeat(2) { row ->
        val n = if (row == 0) count(25, 17) else 14
        repeat(n) { i ->
            shape(2, i, layer = row, steps = 34, a = n.toFloat())
            repeat(14) { k -> for (kind in 3..4) shape(kind, i, k, row, a = n.toFloat()) }
            repeat(6) { shape(5, i, it, row, a = n.toFloat()) }
        }
    }
    repeat(56) { shape(6, it) }
    shape(7)
    for (s in -1..1 step 2) repeat(2) { shape(8, s, it, steps = 16) }
    shape(9)
}
