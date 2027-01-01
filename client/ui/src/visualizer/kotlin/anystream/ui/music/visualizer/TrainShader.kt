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

/** The building ID advances only when a whole building scrolls past the left edge. */
internal val trainShader = shader(
    intArrayOf(
        0x141839,
        0x854579,
        0xff895e,
        0x10102a,
        0xffda87,
        0x774068,
        0xff654f,
        0x94f4fb,
        0x6b3d63,
        0x181538,
        0xffbf71,
        0xef6e85,
        0x24183d,
        0xc2a7b3,
        0xe74541,
        0x702f3b,
        0xfff9bb,
        0xffeded,
    ),
    ShaderPrograms.train,
) {
    repeat(2) { shape(0, it) }
    repeat(3) { layer ->
        repeat(across(45 + layer * 17)) { i -> repeat(49) { shape(1, i, it, layer) } }
    }
    repeat(2) { shape(2, it) }
    repeat(count(540, 300)) { i ->
        strip(1) { u, edge -> vertex(3, i.toFloat(), 0f, noise(i + 6), u, edge, noise(i), noise(i + 781)) }
    }
    repeat(across(219)) { i -> repeat(3) { shape(4, i, it) } }
    repeat(across(182)) { i ->
        repeat(2) { shape(5, i, it) }
        repeat(6) { k ->
            repeat(5) { layer -> if (k % 3 != 0 || layer !in 2..3) shape(6, i, k, layer) }
        }
    }
    repeat(across(410)) { i ->
        repeat(2) { shape(7, i, it) }
        repeat(3) { shape(8, i, it, steps = 22) }
    }
    repeat(count(185, 105)) { i -> shape(9, i, a = noise(i), b = noise(i + 19)) }
}
