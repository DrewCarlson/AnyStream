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

internal val tideShader = shader(
    intArrayOf(0xf04422, 0x387b98, 0x215986, 0x0d3a62, 0x102e50, 0x081d34, 0xffedc6, 0xb0dfd6, 0x143b50, 0x291721),
    ShaderPrograms.tide,
) {
    shape(0)
    repeat(5) { j ->
        shape(1, layer = j, steps = 240)
        repeat(count(18, 10)) { shape(2, it, layer = j, steps = count(144, 96), a = count(5, 8).toFloat()) }
        repeat(90) { shape(3, it, layer = j, a = noise(it + j * 121), b = noise(it + 31)) }
        repeat(count(150, 80)) { shape(4, it, layer = j, a = noise(it + j * 278), b = noise(it + 3)) }
    }
    if (!reduced) repeat(3488) { shape(5, it, it % 8, a = noise(it), b = noise(it + 4681)) }
}
