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
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.toArgb
import anystream.ui.util.supportsVertices

// Keep painter order while submitting adjacent solid faces in one canvas call.
// Draws consume the buffers synchronously. A trailing partial batch ends in degenerate triangles.
internal class FaceBatch {
    private val capacity = 1536
    private val points = FloatArray(capacity * 2)
    private val colors = IntArray(capacity)
    private val vertices = Vertices(VertexMode.Triangles, points, FloatArray(capacity * 2), colors, ShortArray(capacity) { it.toShort() })
    private val paint = Paint().apply { color = Color.White }

    // Hardware canvases before Android 10 omit drawVertices.
    private val fallback = if (supportsVertices) null else Path()
    private var used = 0

    private fun point(
        p: Offset,
        argb: Int,
    ) {
        points[2 * used] = p.x
        points[2 * used + 1] = p.y
        colors[used++] = argb
    }

    fun triangle(
        canvas: Canvas,
        a: Offset,
        b: Offset,
        c: Offset,
        color: Color,
    ) {
        fallback?.let { path ->
            path.rewind()
            path.moveTo(a.x, a.y)
            path.lineTo(b.x, b.y)
            path.lineTo(c.x, c.y)
            path.close()
            paint.color = color
            canvas.drawPath(path, paint)
            return
        }
        val argb = color.toArgb()
        point(a, argb)
        point(b, argb)
        point(c, argb)
        if (used == capacity) flush(canvas)
    }

    fun quad(
        canvas: Canvas,
        a: Offset,
        b: Offset,
        c: Offset,
        d: Offset,
        color: Color,
    ) {
        triangle(canvas, a, b, c, color)
        triangle(canvas, a, c, d, color)
    }

    fun flush(canvas: Canvas) {
        if (used == 0) return
        if (used < capacity) points.fill(0f, used * 2)
        canvas.drawVertices(vertices, BlendMode.Dst, paint)
        used = 0
    }
}
