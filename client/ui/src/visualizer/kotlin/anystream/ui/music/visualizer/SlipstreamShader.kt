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

internal val slipstreamShader = shader(
    intArrayOf(0x675eff, 0xff489c, 0x4adfff, 0xffffff, 0xf839ff),
    ShaderPrograms.slipstream,
) {
    repeat(12) { shape(0, it, steps = count(70, 44)) }
    val gates = count(38, 26)
    repeat(gates) { i ->
        repeat(6) { j ->
            repeat(if (i % 3 == 0) 3 else 2) { shape(1, i, j, it, a = i.toFloat() / gates) }
        }
    }
    shape(2)
}
