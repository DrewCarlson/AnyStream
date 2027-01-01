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

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.toArgb
import anystream.ui.util.supportsVertices

private fun FloatArray.at(
    joint: Float,
    x: Float,
    y: Float,
): Offset {
    val i = joint.toInt() * 6
    return Offset(this[i] * x + this[i + 1] * y + this[i + 2], this[i + 3] * x + this[i + 4] * y + this[i + 5])
}

// Keep the same strip topology as the GPU. Expanding each quad into six
// vertices in FaceBatch is expensive on the TV player before fullscreen.
private class DanceStrip(
    val art: DanceMesh,
) {
    private val count = art.used / SceneMesh.STRIDE
    val points = FloatArray(count * 2)
    private val inks = IntArray(count)
    private val palette = IntArray(danceShader.swatches.size)
    private val vertices = Vertices(VertexMode.TriangleStrip, points, FloatArray(points.size), inks, ShortArray(count) { it.toShort() })
    private val paint = Paint().apply { color = Color.White }

    fun draw(
        canvas: Canvas,
        colors: ColorCache,
    ) {
        var changed = false
        for (i in palette.indices) {
            val argb = colors.color(danceShader.swatches[i]).toArgb()
            if (argb != palette[i]) changed = true
            palette[i] = argb
        }
        if (changed) {
            for (i in inks.indices) inks[i] = palette[art.data[i * SceneMesh.STRIDE + 3].toInt()]
        }
        canvas.drawVertices(vertices, BlendMode.Dst, paint)
    }
}

internal class DancePreview {
    private var mesh: DanceMesh? = null
    private var strip: DanceStrip? = null
    private val pose = FloatArray(192)

    fun draw(
        canvas: Canvas,
        faces: FaceBatch,
        colors: ColorCache,
        size: Size,
        reduced: Boolean,
        t: Float,
        q: Sound,
        bump: Float,
        echo: Sound,
    ) {
        val art = mesh?.takeIf { it.size == size && it.reduced == reduced } ?: DanceMesh(size, reduced).also { mesh = it }
        pose.dancePose(t, q, bump, echo)
        val data = art.data

        fun point(i: Int): Offset {
            val a = pose.at(data[i], data[i + 4], data[i + 5])
            if (data[i + 2] == 0f) return a
            var b = pose.at(data[i + 1], data[i + 6], data[i + 7])
            // Match dance.vert: hair stores an offset relative to the torso.
            if (data[i + 1] == DANCE_HAIR.toFloat()) {
                b += pose.at(DANCE_BODY.toFloat(), data[i + 4], data[i + 5] - 166f)
            }
            return a + (b - a) * data[i + 2]
        }
        if (supportsVertices && art.used / SceneMesh.STRIDE <= Short.MAX_VALUE) {
            val batch = strip?.takeIf { it.art === art } ?: DanceStrip(art).also { strip = it }
            var dst = 0
            for (i in 0 until art.used step SceneMesh.STRIDE) {
                val p = point(i)
                batch.points[dst++] = p.x
                batch.points[dst++] = p.y
            }
            batch.draw(canvas, colors)
            return
        }
        var a = point(0)
        var b = point(8)
        for (i in 16 until art.used step 16) {
            val c = point(i)
            val d = point(i + 8)
            // The duplicate vertices between strips must never form a visible quad.
            if (b != c) faces.quad(canvas, a, b, d, c, colors.color(danceShader.swatches[data[i + 3].toInt()], 1f))
            a = c
            b = d
        }
        faces.flush(canvas)
    }
}
