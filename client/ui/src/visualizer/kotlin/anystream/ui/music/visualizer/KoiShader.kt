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

internal val koiShader = shader(
    intArrayOf(0x148280, 0x8cebd0, 0xff663e, 0xffd075, 0xfff3de, 0xffecd2, 0x052a32),
    ShaderPrograms.koi,
) {
    shape(0)
    repeat(14) { i ->
        repeat(3) { k ->
            strip(48) { u, e -> vertex(1, i.toFloat(), k.toFloat(), noise(i + 3), u, e, noise(i), noise(i + 22)) }
        }
    }
    val fish = count(8, 6)
    repeat(fish) { i ->
        for (k in 50 downTo 0) {
            if (k == 13 || k == 48) for (side in -1..1 step 2) shape(2, i, k, side, a = fish.toFloat())
            if (k < 50) shape(3, i, k, 1, a = fish.toFloat())
            shape(3, i, k, a = fish.toFloat())
        }
        for (side in -1..1 step 2) shape(4, i, layer = side, a = fish.toFloat())
    }
}
