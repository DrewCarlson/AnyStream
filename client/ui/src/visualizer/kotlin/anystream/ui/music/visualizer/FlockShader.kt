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

internal val flockShader = shader(
    intArrayOf(0xf85a36, 0x27152d),
    ShaderPrograms.flock,
) {
    shape(0)
    repeat(count(920, 510)) { i ->
        for (k in 1..2) strip(1) { u, e -> vertex(k, i.toFloat(), noise(i + 9), noise(i + 4), u, e, noise(i), noise(i + 13)) }
    }
}
