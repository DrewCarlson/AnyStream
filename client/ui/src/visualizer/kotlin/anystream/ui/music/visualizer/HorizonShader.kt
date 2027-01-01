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

internal val horizonShader = shader(
    intArrayOf(0x28247c, 0x58dfff, 0xff894a, 0xfff4d4, 0xffb782, 0x18276b, 0xad195c, 0x01020b),
    ShaderPrograms.horizon,
) {
    shape(0)
    repeat(count(380, 210)) { i ->
        strip(1) { u, e -> vertex(1, i.toFloat(), noise(76 + i), noise(i + 55), u, e, noise(i), noise(i + 610)) }
    }
    repeat(2) { shape(2, it) }
    repeat(9) { shape(3, it, steps = 64) }
    val layers = count(27, 17)
    for (side in -1..1 step 2) {
        repeat(layers) { i ->
            repeat(if (i % 9 == 0) 2 else 1) { shape(4, i, it, side, 116, i.toFloat() / (layers - 1), noise(i)) }
        }
    }
    repeat(8) { shape(5, it, steps = if (it == 0) 1 else 64) }
    repeat(130) { shape(6, it, a = noise(it)) }
    val slices = count(23, 14)
    repeat(slices) { i ->
        repeat(if (i % 7 == 0) 2 else 1) { shape(7, i, it, steps = 68, a = i.toFloat() / (slices - 1), b = noise(i + 4)) }
    }
    repeat(210) { i ->
        strip(1) { u, e -> vertex(8, i.toFloat(), noise(i + 134), noise(i + 10), u, e, noise(i), noise(i + 89)) }
    }
}
