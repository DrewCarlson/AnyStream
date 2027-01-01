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

internal val pianoShader = shader(
    intArrayOf(0x334e91, 0x8fcbff, 0x2c4acd, 0x52f6de, 0xff815c, 0xffefa1, 0x080b26, 0x151535, 0x101337, 0xfafad1, 0xffb13b, 0xfff3b3),
    ShaderPrograms.piano,
) {
    shape(0)
    repeat(100) { shape(1, it) }
    val keys = count(156, 104)
    repeat(keys) { i -> repeat(7) { shape(2, i, it, a = keys.toFloat()) } }
}
