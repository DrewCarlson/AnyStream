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

// The HTML client has no Compose UI graphics dependency.
internal class MeshSize(
    val width: Float,
    val height: Float,
) {
    val minDimension get() = minOf(width, height)
}

internal class MeshColor(
    val red: Float,
    val green: Float,
    val blue: Float,
)

internal fun meshRgb(rgb: Int) = MeshColor((rgb shr 16 and 255) / 255f, (rgb shr 8 and 255) / 255f, (rgb and 255) / 255f)

internal fun mixColor(
    a: MeshColor,
    b: MeshColor,
    amount: Float,
) = MeshColor(
    a.red + (b.red - a.red) * amount,
    a.green + (b.green - a.green) * amount,
    a.blue + (b.blue - a.blue) * amount,
)

internal class ColorCache {
    private val colors = mutableMapOf<Int, MeshColor>()
    private var palette = -1
    private var blend: Blend? = null

    fun begin(
        next: Int,
        transition: Blend?,
    ) {
        if (palette != next || blend != transition) colors.clear()
        palette = next
        blend = transition
    }

    fun color(rgb: Int): MeshColor =
        colors.getOrPut(rgb) {
            val mix = blend
            if (mix == null) tint(rgb, palette) else mixColor(tint(rgb, mix.from), tint(rgb, mix.to), mix.amount)
        }
}
