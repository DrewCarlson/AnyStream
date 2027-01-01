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

internal val wingsShader = shader(
    intArrayOf(0x40f6dc, 0xff557f, 0x8241ff, 0xffd390, 0x112b5a, 0xfff6cc),
    ShaderPrograms.wings,
) {
    shape(0)
    repeat(240) { i ->
        strip(1) { u, e -> vertex(1, i.toFloat(), noise(i + 83), noise(i + 34), u, e, noise(i), noise(i + 18)) }
    }
    for (side in -1..1 step 2) {
        repeat(2) { shape(2, it, layer = side) }
        repeat(2) { lobe ->
            val n = if (lobe == 1) count(38, 26) else count(28, 18)
            repeat(n) { k ->
                val v = k.toFloat() / n
                shape(3, k, lobe, side, 46, v)
                if (k % 9 == 0) {
                    shape(3, k, lobe, side, 46, v, 7f)
                    shape(3, k, lobe, side, 46, v, 1.8f)
                }
                if (k % 4 == 0) shape(4, k, lobe, side, a = v, b = noise(k))
                shape(5, k, lobe, side, a = v, b = noise(k))
            }
            repeat(7) { shape(6, it, lobe, side, 26) }
        }
        shape(7, layer = side, steps = 45)
    }
    for (i in -6..10) repeat(2) { shape(8, i, it) }
    shape(9)
}
