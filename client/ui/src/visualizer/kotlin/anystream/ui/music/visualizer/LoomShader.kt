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

internal val loomShader = shader(
    intArrayOf(0x03616d, 0x123542, 0x64efdf, 0xff9573, 0xffdf99, 0xbbadff, 0xffffff),
    ShaderPrograms.loom,
) {
    shape(0)
    repeat(100) { i ->
        repeat(4) { slot ->
            for (k in -4..4 step count(1, 2)) shape(1, i, slot, k)
            for (kind in 2..4) shape(kind, i, slot)
        }
    }
}
