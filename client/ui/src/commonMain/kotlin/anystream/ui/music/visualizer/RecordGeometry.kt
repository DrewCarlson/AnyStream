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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import anystream.ui.util.supportsVertices
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** Geometry shared across the record's ribbons. Only the two edges move with the sound. */
internal class RecordGeometry(
    val samples: Int,
) {
    val ticks = Array(120) { polarUnit(it * (2 * PI / 120).toFloat()) }
    val thin = Stroke(1f)
    val bold = Stroke(2.3f)
    val rim = Stroke(1.6f)
    val dash = Stroke(1.7f, cap = StrokeCap.Round)
    val lines = Path()
    val lower = FloatArray(samples + 1)
    val groove = FloatArray(samples + 1)
    val lift = FloatArray(samples + 1)
    val spread = FloatArray(samples + 1)
    val sine = FloatArray(samples + 1)
    val cosine = FloatArray(samples + 1)
    val stripes = Array(samples + 1) { FloatArray(5) }
    private val paint = Paint().apply { color = Color.White }
    private val points = FloatArray((samples + 1) * 4)
    private val colors = IntArray((samples + 1) * 2)
    private val mesh = Vertices(VertexMode.TriangleStrip, points, FloatArray(points.size), colors, ShortArray(colors.size) { it.toShort() })
    private val ramps = Array(2 * 33) { IntArray(samples + 1) }
    private val brushes = arrayOfNulls<Brush>(ramps.size)
    private val ends = IntArray(ramps.size)
    private val centers = IntArray(ramps.size)
    private var width = 0f

    fun resize(extent: Float) {
        if (extent == width) return
        width = extent
        brushes.fill(null)
        for (k in 0..samples) {
            val u = k * (2 * extent / samples) - extent
            stripes[k][0] = u
            points[k * 4] = u
            points[k * 4 + 2] = u
            lift[k] = exp(-u * u / 51000)
            spread[k] = exp(-u * u / 146000)
            sine[k] = sin(u * .012f)
            cosine[k] = cos(u * .012f)
        }
    }

    fun ribbon(
        canvas: Canvas,
        alternate: Int,
        base: Color,
        peach: Color,
        mid: Float,
    ) {
        // Quantize only the gradient highlight so adjacent levels reuse their color ramps.
        val level = (mid * 32).roundToInt().coerceIn(0, 32)
        val slot = alternate * 33 + level
        val edge = base.toArgb()
        val center = lerp(base, peach, .32f + .42f * level / 32).toArgb()
        val ramp = ramps[slot]
        if (ends[slot] != edge || centers[slot] != center) {
            ends[slot] = edge
            centers[slot] = center
            brushes[slot] = null
            for (k in 0..samples) {
                val weight = ((1 - abs(2f * k / samples - 1) / .81f).coerceAtLeast(0f) * 256).roundToInt()

                fun component(shift: Int): Int {
                    val a = (edge ushr shift) and 255
                    val b = (center ushr shift) and 255
                    return (a + (((b - a) * weight + 128) shr 8)) shl shift
                }
                ramp[k] = (255 shl 24) or component(16) or component(8) or component(0)
            }
        }
        if (supportsVertices) {
            for (k in 0..samples) {
                points[k * 4 + 1] = lower[k]
                points[k * 4 + 3] = groove[k]
                colors[k * 2] = ramp[k]
                colors[k * 2 + 1] = ramp[k]
            }
            canvas.drawVertices(mesh, BlendMode.Dst, paint)
        } else {
            val brush = brushes[slot] ?: Brush
                .horizontalGradient(listOf(base, Color(center), base), -width * .81f, width * .81f)
                .also { brushes[slot] = it }
            lines.rewind()
            lines.moveTo(-width, lower[0])
            for (k in 1..samples) lines.lineTo(stripes[k][0], lower[k])
            for (k in samples downTo 0) lines.lineTo(stripes[k][0], groove[k])
            lines.close()
            brush.applyTo(Size(width * 2, width * 2), paint, 1f)
            canvas.drawPath(lines, paint)
        }
    }

    private fun polarUnit(angle: Float) = Offset(cos(angle), sin(angle))
}
