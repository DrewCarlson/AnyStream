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

internal val jelliesShader = shader(
    intArrayOf(0x046183, 0x96faff, 0x2ffad4, 0xffa8ff, 0x87dbff, 0xfffaff),
    ShaderPrograms.jellies,
) {
    shape(0)
    repeat(count(250, 130)) { i ->
        strip(1) { u, e -> vertex(1, i.toFloat(), noise(i + 71), 0f, u, e, noise(i), noise(i + 6)) }
    }
    repeat(3) { j ->
        shape(2, layer = j)
        val arms = count(23, 15)
        repeat(arms) { i -> shape(3, i, layer = j, steps = count(48, 30), a = 2f * i / (arms - 1) - 1, b = noise(i)) }
        val rings = count(40, 26)
        repeat(rings) { i -> shape(4, i, layer = j, steps = 46, a = i.toFloat() / (rings - 1)) }
        repeat(55) { i ->
            strip(1) { u, e -> vertex(5, i.toFloat(), noise(i + 23), j.toFloat(), u, e, noise(i), noise(i + 2)) }
        }
    }
}
