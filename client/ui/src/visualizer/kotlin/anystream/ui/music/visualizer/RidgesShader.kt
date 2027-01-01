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

internal val ridgesShader = shader(
    intArrayOf(0xfcda77, 0x1aeeee, 0x051720),
    ShaderPrograms.ridges,
) {
    val layers = count(74, 46)
    repeat(layers) { i ->
        val v = i.toFloat() / (layers - 1)
        val previous = (i - 1).coerceAtLeast(0).toFloat() / (layers - 1)
        repeat(2) { shape(it, i, steps = count(140, 96), a = v, b = previous) }
    }
}
