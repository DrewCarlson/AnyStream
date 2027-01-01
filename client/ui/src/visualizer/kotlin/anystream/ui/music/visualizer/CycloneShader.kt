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

internal val cycloneShader = shader(
    intArrayOf(0xff5c39, 0xffaf43, 0xffedb2, 0x52ddd1, 0x365bc5, 0xc94377, 0x111025),
    ShaderPrograms.cyclone,
) {
    val petals = count(14, 11)
    for (j in 17 downTo 0) repeat(petals) { i -> repeat(2) { shape(0, i, it, j, a = petals.toFloat()) } }
}
