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

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAU = 6.2831853f

private fun polar(
    r: Float,
    a: Float,
) = Offset(r * cos(a), r * sin(a))

private fun DrawScope.glow(
    p: Offset,
    r: Float,
    col: Color,
) = drawCircle(Brush.radialGradient(listOf(col, col.copy(alpha = 0f)), p, r), r, p)

private val hairline = Stroke(0f)
private val jellyColors = intArrayOf(0x48f2ff, 0xba88ff, 0xff93dc)
private val fishColors = intArrayOf(0xff623c, 0xffc44c, 0xfaf0ce)
private val sides = floatArrayOf(-1f, 1f)

// One instance per drawing surface. No mutable state is shared across players.
internal class SceneRenderer {
    private val faces by lazy { FaceBatch() }
    private val path = Path()

    private fun resetPath(): Path = path.apply { rewind() }

    private val smooth = Array(82) { silence }
    private val raw = Array(85) { silence }
    private var x = 0f
    private var y = 0f
    private var t = 0f
    private var bg = 0
    private var b = 0f
    private var m = 0f
    private var h = 0f
    private val colors = ColorCache()

    private fun ink(
        rgb: Int,
        a: Float = 1f,
    ) = colors.color(rgb, a)

    private val depths = FloatArray(156)
    private val threadOrder = IntArray(4) { it }
    private val linePaint = Paint().apply { strokeCap = StrokeCap.Round }
    private val grain by lazy { Grain() }
    private val waveHeights = FloatArray(251)
    private var record: RecordGeometry? = null
    private val currentAudio = Array(59) { silence }
    private val wingAudio = Array(27) { silence }
    var reduced = false

    // Stable insertion sort: depth changes by only a few places between frames.
    private inline fun sortDepth(
        indices: IntArray,
        depth: (Int) -> Float,
    ) {
        for (i in indices.indices) depths[i] = depth(i)
        for (i in 1 until indices.size) {
            val id = indices[i]
            var j = i
            while (j > 0 && depths[indices[j - 1]] > depths[id]) {
                indices[j] = indices[j - 1]
                j--
            }
            indices[j] = id
        }
    }

    private fun count(
        full: Int,
        light: Int,
    ) = if (reduced) light else full

    private val allKeys = IntArray(156) { it }
    private val fewerKeys = IntArray(104) { it }
    private val dance by lazy { DancePreview() }
    private var fieldCache: LiquidField? = null

    private var samples = 0
    private var input: (Int) -> Sound = { silence }

    private fun history(i: Int): Sound {
        // Compute only the history actually reached by this scene, once per frame.
        if (samples == 0) for (k in 0..2) raw[k] = input(k)
        while (samples <= i) {
            val k = samples++
            raw[k + 3] = input(k + 3)
            smooth[k] = smoothSound(raw[k], raw[k + 1], raw[k + 2], raw[k + 3])
        }
        return smooth[i]
    }

    private fun delayed(frames: Float): Sound {
        val u = frames.coerceIn(0f, 80f)
        return history(u.toInt()).mix(history(u.toInt() + 1), u % 1)
    }

    fun draw(
        scope: DrawScope,
        index: Int,
        time: Float,
        palette: Int,
        blend: Blend?,
        source: (Int) -> Sound,
    ) {
        if (scope.size.minDimension <= 0f) return
        val unit = scope.size.minDimension / 600f
        x = scope.size.width / 2 / unit
        y = scope.size.height / 2 / unit
        t = time
        bg = backgrounds[index]
        colors.begin(palette, blend)
        // Three older samples soften geometry while highlights keep their attack.
        input = source
        samples = 0
        val now = history(0)
        b = now.low
        m = now.mid
        h = now.high
        with(scope) {
            drawRect(ink(bg))
            translate(center.x, center.y) {
                scale(unit, Offset.Zero) {
                    when (index) {
                        0 -> moonJellies()
                        1 -> solarTide()
                        2 -> paperCyclone()
                        3 -> koiPond()
                        4 -> slipstream()
                        5 -> glassGarden()
                        6 -> murmuration()
                        7 -> aftershocks()
                        8 -> nightTrain()
                        9 -> pearlLoom()
                        10 -> blinkReef()
                        11 -> knotPiano()
                        12 -> phaseChange()
                        13 -> echoChamber()
                        14 -> eventHorizon()
                        15 -> lumenWings()
                        DEFAULT_SCENE -> onTheRecord()
                        DANCE_SCENE -> dance.draw(drawContext.canvas, faces, colors, size, reduced, t, now, hipBounce(input), history(6))
                    }
                }
            }
        }
    }

    private inline fun DrawScope.trace(
        n: Int,
        c: Color,
        w: Float,
        point: (Float) -> Offset,
    ) {
        val path = resetPath()
        for (i in 0..n) {
            val p = point(i.toFloat() / n)
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        drawPath(path, c, style = if (w == 0f) hairline else Stroke(w))
    }

    private fun DrawScope.moonJellies() {
        glow(Offset(0f, -150f), 550f, ink(0x046183, .55f))
        repeat(count(250, 130)) { i ->
            drawCircle(
                ink(0x96faff, .15f + noise(i) * h),
                .5f + noise(i + 71) * 2,
                Offset((noise(i + 6) * 2 - 1) * x, y - (noise(i) * 2 * y + t * (9 + noise(i) * 22)) % (2 * y)),
            )
        }
        repeat(3) { j ->
            val level = history(j * 2)
            val color = jellyColors[j]
            val pos =
                Offset(
                    (j - 1) * x * .6f + 20 * sin(t + j),
                    (if (y > x) (j - 1) * 165f else 0f) - 85f + 42 * cos(.8f * t + j * 3) - 22 * level.low,
                )
            translate(pos.x, pos.y) {
                rotate(12 * sin(t * .6f + j * 3), Offset.Zero) {
                    scale(if (j == 1) 1.2f else .74f, Offset.Zero) {
                        glow(Offset.Zero, 155f, ink(color, .15f + .35f * level.mid))
                        val r = 85 - 15 * level.low
                        val arms = count(23, 15)
                        repeat(arms) { i ->
                            val u = i * 2f / (arms - 1) - 1
                            trace(count(48, 30), ink(color, .35f + .25f * cos(i * 2f)), if (i % 4 == 0) 2.8f else 1f) { v ->
                                Offset(
                                    u * r * .76f * (1 - .5f * v) + v * 34 * sin(9 * v - 3 * t + i * .3f) + v * 13 * cos(24 * v - 4 * t + i),
                                    v * (150 + 95 * noise(i) + 30 * level.mid),
                                )
                            }
                        }
                        val rings = count(40, 26)
                        repeat(rings) { i ->
                            val u = i.toFloat() / (rings - 1)
                            val arcRadius = r * sin(u * 1.7f)
                            trace(46, ink(color, .32f + u * u * .45f), if (i % 6 == 0) 1.6f else 0f) { v ->
                                val a = v * TAU
                                Offset(
                                    arcRadius * cos(a),
                                    -85 * (1 - u * u) * (1 + .27f * level.low) +
                                        u * (12 * sin(a) + 5 * cos(a * 9 + t * 3)),
                                )
                            }
                        }
                        repeat(55) { i ->
                            val a = noise(i) * TAU
                            drawCircle(
                                ink(0xfffaff, .65f),
                                noise(i + 23) * (1.7f + level.high * 3),
                                Offset(cos(a) * r * noise(i + 2), -65 * noise(i + 2) + 8),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun DrawScope.solarTide() {
        val vermilion = ink(0xf04422)
        val sun = Offset(-x * .31f, -y * .29f)
        val radius = 178 + 22 * b
        drawCircle(vermilion, radius, sun)
        // The sea cuts the sun into strips. Each crest carries an earlier beat.
        val sea = listOf(0x387b98, 0x215986, 0x0d3a62, 0x102e50, 0x081d34)
        repeat(5) { j ->
            val q = history(j * 3)
            val phase = t * .69f + j * 1.22f

            fun wave(z: Float): Float {
                val a = z * .006f + phase
                return y * (-.07f + j * .242f) +
                    (52 + q.low * 49) * sin(a) + 24 * sin(2 * a + .8f) +
                    (7 + q.mid * 15) * sin(3 * a + 1.3f) + .85f * sin(z * .19f + t)
            }
            // Reuse each sample for the fill, contours, spray and reflection.
            val step = x / 120
            for (i in waveHeights.indices) waveHeights[i] = wave(i * step - x)

            fun crest(z: Float): Float {
                val k = (z + x) / step
                if (k < 0 || k >= waveHeights.lastIndex) return wave(z)
                val i = k.toInt()
                return waveHeights[i] + (waveHeights[i + 1] - waveHeights[i]) * (k - i)
            }
            val water = resetPath()
            for (k in 0..240) {
                val z = x * (k / 120f - 1)
                if (k == 0) water.moveTo(z, crest(z)) else water.lineTo(z, crest(z))
            }
            water.lineTo(x, y + 1)
            water.lineTo(-x, y + 1)
            water.close()
            drawPath(water, ink(sea[j]))
            // Keep strokes below the sampled crest without clipping the entire canvas.
            repeat(count(18, 10)) { i ->
                val depth = i * if (reduced) 8f else 5f
                val c = if (i < 2) ink(bg) else ink(0xb0dfd6, .52f - i * .022f)
                trace(count(144, 96), c, if (i < 2) 3f else 0f) { u ->
                    val z = x * (2 * u - 1)
                    Offset(z, max(crest(z) + 1, crest(z + depth * .42f) + depth + 3 + sin(z * .04f + phase) * i * .46f))
                }
            }
            repeat(90) { i ->
                val v = noise(i + j * 121)
                val z = sun.x + 45 * sin(t * 2 + v * 7 + j) +
                    (noise(i + 31) - .5f) * (260 - 28 * j)
                val top = crest(z) + v * 115
                val end = z + 6 + noise(i + 28) * 50
                if (top >= crest(end) + 4 && top >= crest((z + end) * .5f) + 3) {
                    drawLine(if (i % 4 == 0) ink(bg) else vermilion, Offset(z, top), Offset(end, top - 3), 1 + noise(i + 7) * 5)
                }
            }
            repeat(count(150, 80)) { i ->
                val z = (noise(i + 278 * j) * 2 - 1) * x
                val a = z * .006f + phase
                val jump = (1 - sin(a)) * .5f * (10 + 52 * q.high) * noise(i + 3)
                drawCircle(
                    ink(if (j == 0) 0x143b50 else bg),
                    .8f + noise(i + 31) * 2.6f,
                    Offset(z + sin(t * 3 + i) * 6, crest(z) - jump),
                )
            }
        }
        if (!reduced) grain.draw(this, x, y, linePaint, ink(0x291721, .21f), ink(bg, .21f))
    }

    private fun DrawScope.paperCyclone() {
        val palette = listOf(0xff5c39, 0xffaf43, 0xffedb2, 0x52ddd1, 0x365bc5, 0xc94377)
        val bound = hypot(x, y) * 1.04f
        val folds = Array(6) { lerp(ink(palette[it]), ink(bg), .52f) }
        val petals = count(14, 11)
        for (j in 17 downTo 0) {
            val q = delayed(j * 1.2f)
            val r = 26f * 1.23f.pow(j) * (1 + .13f * q.low)
            if (r > bound) continue
            val a = t * .32f + j * .35f + .42f * sin(j * .42f + t) + q.mid * .23f
            repeat(petals) { i ->
                val k = a + i * TAU / petals
                val p = polar(r, k)
                val tip = polar(r * 1.56f, k + .38f + q.high * .13f)
                val next = polar(r, k + TAU / petals)
                val fold = polar(r * 1.13f, k + .29f)

                fun triangle(
                    a: Offset,
                    b: Offset,
                    c: Offset,
                    col: Color,
                ) {
                    faces.triangle(drawContext.canvas, a, b, c, col)
                }
                val col = ink(palette[(i / 2 + j) % 6])
                triangle(p, tip, next, col)
                triangle(p, fold, next, folds[(i / 2 + j) % 6])
            }
        }
        faces.flush(drawContext.canvas)
    }

    private fun DrawScope.koiPond() {
        glow(Offset(-150f, -220f), 740f, ink(0x148280, .56f))
        repeat(14) { i ->
            val v = (t * .36f + noise(i)) % 1
            val p = Offset(x * (noise(i + 22) * 2 - 1), y * (noise(i + 3) * 2 - 1))
            repeat(3) { k -> drawCircle(ink(0x8cebd0, (1 - v) * (.08f + h * .66f)), (90 + k * 12) * v, p, style = Stroke(1.4f)) }
        }
        repeat(count(8, 6)) { i ->
            val color = ink(fishColors[i % 3])

            fun at(u: Float): Offset {
                val a = i * TAU / count(8, 6) + t * .52f - u * .56f
                val r = .63f + .14f * sin(i * 4 + t + u) + .073f * b
                return Offset(x * r * cos(a), y * r * sin(a * 2 + .32f * sin(t)))
            }
            var previous: Offset? = null
            var next = at(1.02f)
            for (k in 50 downTo 0) {
                val u = k / 50f
                val p = at(u)
                val d = next - p
                next = p
                val norm = Offset(-d.y, d.x) / max(1f, d.getDistance())
                val body = p + norm * (u * u * (10 + 28 * m) * sin(6 * t - 8 * u + i))
                val width = 3 + 17 * sin((.25f + .75f * u) * 3.14159f).pow(2) * (1 + .2f * m)
                if (k == 13 || k == 48) {
                    for (s in sides) {
                        drawLine(color.copy(alpha = .72f), body, body + norm * (s * 34) + d * 5f, 10f, StrokeCap.Round)
                    }
                }
                val stripe = if (k in 18..24 || k in 33..36) ink(0xffecd2) else color
                previous?.let { drawLine(stripe, it, body, width * 2, StrokeCap.Round) }
                previous = body
                if (k == 0) for (s in sides) drawCircle(ink(bg), 2.6f, body + norm * (s * 9))
            }
        }
    }

    private fun DrawScope.slipstream() {
        fun gate(
            v: Float,
            a: Float,
        ): Offset {
            val z = v * v
            return Offset(140 * sin(t * .8f + v * 3), 73 * cos(t + v * 4)) * (1 - z) +
                polar(9 + z * max(x, y) * 1.44f, a + v * 1.5f + (.24f + .32f * m) * sin(t + 4 * v))
        }
        repeat(12) { i -> trace(count(70, 44), ink(0x675eff, .55f), 1.3f) { v -> gate(v, i * TAU / 12) } }
        val gates = count(38, 26)
        repeat(gates) { i ->
            val v = (i.toFloat() / gates + t * .32f) % 1
            val q = delayed(v * 18)
            var last = gate(v, 0f)
            repeat(6) { j ->
                val p = last
                val end = gate(v, (j + 1) * TAU / 6)
                last = end
                val c = ink(if (j % 3 == 0) 0xff489c else 0x4adfff)
                val w = .4f + v * (2 + q.low * 8)
                drawLine(c.copy(alpha = .12f), p, end, w * 4)
                drawLine(c.copy(alpha = .42f + .56f * v), p, end, w)
                if (i % 3 == 0) drawCircle(ink(0xffffff), v * (3 + q.high * 7), p)
            }
        }
        glow(gate(0f, 0f), 82 + 55 * b, ink(0xf839ff, .35f + .48f * h))
    }

    private fun DrawScope.glassGarden() {
        glow(Offset.Zero, 360f, ink(0x992772, .48f))
        val layers = count(55, 32)
        repeat(layers) { i ->
            val v = i.toFloat() / (layers - 1)
            val q = delayed(v * 24.55f)
            val col = lerp(ink(0x44fafa), ink(0xff68ac), v)
            trace(count(252, 168), col.copy(alpha = .65f), if (i % 8 == 0) 1.6f else 0f) { u ->
                val a = u * TAU
                val r = 142 + 62 * sin(7 * a + t + v * 5) + 46 * q.low + 32 * cos(3 * a - t) + 13 * q.high * sin(21 * a)
                polar(r, a + t * .14f + v * .54f) + polar(43 + 23 * q.mid, -6 * a + v * 4)
            }
        }
        repeat(7) { i -> glow(polar(125f, t * .14f + i * TAU / 7), 64f, ink(0xffbd68, .25f + h * .25f)) }
    }

    private fun DrawScope.murmuration() {
        drawCircle(ink(0xf85a36), 129 + 21 * b, Offset(0f, -32f))
        repeat(count(920, 510)) { i ->
            val u = (noise(i) + t * .076f) % 1
            val a = TAU * u
            val v = noise(i + 13) - .5f
            val q = delayed(u * 19)
            val p = Offset(
                (u * 2 - 1) * x,
                98 * sin(a + t * .84f) + (26 + 58 * q.mid) * cos(2 * a - t) +
                    v * (114 + 170 * q.low + 95 * sin(a - t)) + 30 * sin(t * 2 + i),
            )
            val wing = polar(4 + noise(i + 9) * 8, -.45f + sin(i + t * (7 + noise(i) * 3)) * (.7f + .55f * q.high))
            val color = ink(0x27152d, .55f + .45f * noise(i + 4))
            drawLine(color, p, p - wing, 1.9f)
            drawLine(color, p, p + Offset(wing.x, -wing.y), 1.9f)
        }
    }

    private fun DrawScope.aftershocks() {
        val layers = count(74, 46)
        val samples = count(140, 96)
        var bottom = -y
        repeat(layers) { i ->
            val v = i.toFloat() / (layers - 1)
            val q = delayed(v * 56.21f)
            val offset = .32f * sin(t * .92f - 4 * v)
            val p = resetPath()
            for (k in 0..samples) {
                val u = k * 2f / samples - 1
                val z = u + offset
                val amp = exp(-z * z * 5)
                val top = y * (-.34f + v * 1.3f) - amp * (
                    37 + 119 * q.low + 64 * q.mid * sin(10 * u - 7 * v + t) +
                        23 * q.high * cos(42 * u + 5 * v)
                ) + 13 * sin(8 * u + 12 * v + t)
                bottom = max(bottom, top + 3)
                if (k == 0) p.moveTo(-x, top) else p.lineTo(u * x, top)
            }
            val col = lerp(ink(0xfcda77), ink(0x1aeeee), v)
            drawPath(p, col, style = Stroke(if (i % 3 == 0) 2 + q.high * 2 else 0f))
            // Everything below the lowest ridge is still the background.
            p.lineTo(x, bottom)
            p.lineTo(-x, bottom)
            drawPath(p, ink(bg, .84f))
        }
    }

    private fun DrawScope.nightTrain() {
        drawRect(
            Brush.verticalGradient(
                listOf(ink(0x141839), ink(0x854579), ink(0xff895e)),
                -y,
                70f,
            ),
            Offset(-x, -y),
            Size(2 * x, y + 70),
        )
        val dark = ink(0x10102a)
        val gold = ink(0xffda87)
        repeat(3) { layer ->
            val stride = 45f + layer * 17
            val travel = t * (7 + layer * 14)
            val first = floor(travel / stride).toInt()
            val wall = lerp(ink(0x774068), dark, .26f + layer * .31f)
            repeat(ceil(2 * x / stride).toInt() + 2) { i ->
                val id = (i + first + layer * 1003).mod(10000)
                val left = i * stride - x - travel % stride
                val roof = 35 - (y * .64f + 78) * noise(id) + layer * 33
                drawRect(wall, Offset(left, roof), Size(stride + 1, max(0f, 62 - roof)))
                if (id % 4 == 0) {
                    drawLine(wall, Offset(left + 9, roof), Offset(left + 9, roof - 45), 3f)
                    drawCircle(ink(0xff654f), 2 + 2 * h, Offset(left + 9, roof - 45))
                }
                val q = delayed((id % 8) * 1.33f)
                repeat(min(46, 4 * ceil((54 - roof) / 14).toInt().coerceAtLeast(0))) { k ->
                    val brightness = ease((.24f + q.mid * .62f - noise(id * 197 + k)) / .32f)
                    if (brightness > 0f) {
                        drawRect(
                            if (id % 3 == 0) ink(0x94f4fb, .78f * brightness) else gold.copy(alpha = .87f * brightness),
                            Offset(left + 6 + k % 4 * stride * .22f, roof + 8 + k / 4 * 14),
                            Size(stride * .11f, 5f),
                        )
                    }
                }
            }
        }
        // Elevated railway. A delayed kick switches each carriage on in sequence.
        drawRect(dark, Offset(-x, 62f), Size(2 * x, y))
        drawRect(
            Brush.verticalGradient(listOf(ink(0x6b3d63), ink(0x181538)), 80f, y),
            Offset(-x, 82f),
            Size(2 * x, y - 82),
        )
        repeat(count(540, 300)) { i ->
            val v = noise(i)
            val z = x - ((noise(i + 781) * 2 * x + t * 66) % (2 * x))
            val shimmer = sin(27 * v + t * 3 + z * .02f)
            val p = Offset(z + shimmer * 16, 82 + (y - 82) * v)
            val color = if (i % 3 == 0) {
                0xffbf71
            } else if (i % 3 == 1) {
                0xef6e85
            } else {
                0x24183d
            }
            drawLine(ink(color, (1 - v) * (.33f + .25f * shimmer + .19f * b)), p, p + Offset(5 + 42 * noise(i + 6), 0f), 1 + 4 * v)
        }
        repeat(ceil(2 * x / 219).toInt() + 2) { i ->
            val z = i * 219f - x - (t * 130) % 219
            drawRect(dark, Offset(z, 81f), Size(22f, y))
            drawLine(dark, Offset(z + 10, 136f), Offset(z + 80, 77f), 11f)
            drawLine(dark, Offset(z + 10, 136f), Offset(z - 60, 77f), 11f)
        }
        repeat(ceil(2 * x / 182).toInt() + 1) { i ->
            val z = i * 182f - x - (t * 67) % 182
            val q = delayed(abs(z + 89) / 38)
            drawRoundRect(ink(0xc2a7b3), Offset(z, 1f), Size(178f, 57f), CornerRadius(7f))
            drawRect(ink(0xe74541), Offset(z, 42f), Size(178f, 9f))
            repeat(6) { k ->
                val p = Offset(z + 8 + k * 28, 12f)
                drawRoundRect(dark, p, Size(23f, 24f), CornerRadius(3f))
                val warmth = ease(.08f + .82f * q.low + .2f * q.mid)
                val light = lerp(ink(0x702f3b), ink(0xfff9bb), warmth)
                drawRect(light, p + Offset(2f, 2f), Size(19f, 20f))
                if (k % 3 != 0) {
                    drawCircle(dark, 4f, p + Offset(12f, 13f))
                    drawRect(dark, p + Offset(7f, 17f), Size(10f, 5f))
                }
                glow(p + Offset(10f, 10f), 38f, light.copy(alpha = warmth * .53f))
            }
        }
        repeat(ceil(2 * x / 410).toInt() + 2) { i ->
            val z = i * 410f - x - (t * 235) % 410
            drawLine(dark, Offset(z, -204f), Offset(z, y), 11f)
            drawLine(dark, Offset(z - 32, -174f), Offset(z + 32, -174f), 6f)
            repeat(3) { k -> trace(22, dark, 2f) { u -> Offset(z + 410 * u, -173 + k * 17f + (55 + k * 13) * sin(u * 3.14159f)) } }
        }
        repeat(count(185, 105)) { i ->
            val p = Offset(x - ((noise(i) * 2 * x + t * 325) % (2 * x)), -y + (noise(i + 19) * 2 * y + t * 525) % (2 * y))
            drawLine(ink(0xffeded, .16f + h * .22f), p, p + Offset(-9f, 15f), 1.4f)
        }
    }

    private fun DrawScope.pearlLoom() {
        glow(Offset.Zero, 440f, ink(0x03616d, .57f))
        val portrait = y > x
        val length = max(x, y)
        rotate(if (portrait) 90f else 0f, Offset.Zero) {
            // Sort the threads at every crossing so they weave over and under.
            val colors = listOf(0x64efdf, 0xff9573, 0xffdf99, 0xbbadff)

            fun strand(
                u: Float,
                j: Int,
                q: Sound,
            ): Offset {
                val a = u * 9 + t * .78f + j * TAU / 4
                return Offset((u * 2 - 1) * length, (132 + 60 * q.low) * sin(a) + 46 * sin(u * 14 - t))
            }
            repeat(100) { i ->
                val u = i * .01f
                val q = delayed(abs(u - .5f) * 54)
                val nextQ = delayed(abs(u + .01f - .5f) * 54)
                sortDepth(threadOrder) { cos(u * 9 + t * .78f + it * TAU / 4) }
                for (j in threadOrder) {
                    val a = u * 9 + t * .78f + j * TAU / 4
                    val z = .5f + .5f * depths[j]
                    val col = lerp(ink(0x123542), ink(colors[j]), .28f + .72f * z)
                    val p = strand(u, j, q)
                    val next = strand(u + .01f, j, nextQ)
                    val dy = (4 + 3 * q.mid) * sin(a * 2 + t * .6f)
                    val nextDy = (4 + 3 * nextQ.mid) * sin((a + .09f) * 2 + t * .6f)
                    val thread = col.copy(alpha = .6f)
                    for (k in -4..4 step if (reduced) 2 else 1) {
                        drawLine(thread, p + Offset(0f, k * dy), next + Offset(0f, k * nextDy), 1.5f, StrokeCap.Round)
                    }
                    if ((i + j * 2) % 5 == 0) {
                        val r = (7 + 15 * z) * (1 + .53f * q.mid)
                        val dot = p + Offset(0f, 3 * sin(i + t * 2))
                        glow(dot, r * 2.2f, col.copy(alpha = .21f + .3f * q.high))
                        drawCircle(
                            Brush.radialGradient(
                                listOf(ink(0xfffbed), col, ink(0x051824), col),
                                dot - Offset(.29f * r, .41f * r),
                                r * 1.54f,
                            ),
                            r,
                            dot,
                        )
                        drawCircle(ink(0xffffff, .82f), r * (.11f + q.high * .12f), dot - Offset(.3f * r, .45f * r))
                    }
                }
            }
        }
    }

    private fun DrawScope.blinkReef() {
        // Each stalk follows the moth with its own latency. The blink travels around the reef.
        val moth = Offset(x * .53f * sin(t * 1.45f), y * .32f * cos(2.13f * t))
        glow(moth, 460f, ink(0x902872, .59f))
        repeat(180) { i ->
            val p = Offset((noise(i) * 2 - 1) * x, (noise(i + 7) * 2 - 1) * y)
            drawCircle(ink(0xff9676, .55f + .35f * sin(i + t * 2)), 1 + noise(i + 2) * 2, p)
        }
        repeat(2) { row ->
            val count = if (row == 0) count(25, 17) else 14
            repeat(count) { i ->
                val a = (i + .5f + row * .25f) * TAU / count + .08f * sin(t * .6f)
                val q = delayed((i + row * 3) * .72f)
                val r = if (row == 0) .89f else .61f + .08f * sin(4 * a + t) - .12f * q.low
                val eye = Offset(x * r * cos(a), y * r * sin(a)) + polar(13f, t + i)
                val radius = (if (row == 0) 22f else 40f) * (1 + .22f * q.mid)
                val col = if (i % 3 == 0) {
                    0xff8663
                } else if (i % 3 == 1) {
                    0xd15ff5
                } else {
                    0x6bf3ae
                }

                fun stalk(u: Float) = eye * (1f + 1.55f * u) + polar(40 * sin(7 * u - t * 2 + i) * u, a + 1.57f)
                trace(34, ink(0x311140), radius * 1.32f, ::stalk)
                repeat(14) { k ->
                    val u = k / 19f
                    drawCircle(ink(col, .68f - u * .55f), radius * (.62f - .47f * u), stalk(u))
                    drawCircle(ink(0x311140), radius * (.55f - .44f * u), stalk(u))
                }
                val blink = (1 - abs(sin(1.35f * t - a * 2)) * 7).coerceAtLeast(0f)
                val open = 1 - (.32f + .66f * q.low) * ease(blink)
                drawCircle(ink(col), radius, eye)
                drawCircle(ink(0x230f32), radius * .92f, eye)
                scale(1f, open, eye) {
                    drawCircle(ink(0xffeabe), radius * .84f, eye)
                    val delta = moth - eye
                    val pupil = eye + delta / max(1f, delta.getDistance()) * (radius * .34f)
                    drawCircle(ink(col), radius * .47f, pupil)
                    drawCircle(ink(0x10091e), radius * (.23f + .15f * q.high), pupil)
                    drawCircle(ink(0xffffff), radius * .112f, pupil - Offset(radius * .14f, radius * .16f))
                }
            }
        }
        repeat(56) { i ->
            val u = t - i * .013f
            drawCircle(
                ink(0xffc745, (1 - i / 56f) * .83f),
                5 - i * .08f,
                Offset(x * .53f * sin(u * 1.45f), y * .32f * cos(2.13f * u)) + polar(i * .32f, i * .7f),
            )
        }
        glow(moth, 106 + 28 * b, ink(0xffcb54, .86f))
        for (s in sides) {
            for (k in 0..1) {
                val tip = moth + Offset(s * (32 + 14 * sin(18 * t) + 16 * h), if (k == 0) -36f else 24f)
                val wing = resetPath().apply {
                    moveTo(moth.x, moth.y)
                    quadraticTo(tip.x, tip.y + 23, tip.x, tip.y)
                    quadraticTo(tip.x - s * 29, tip.y - 8, moth.x, moth.y)
                }
                drawPath(wing, ink(if (k == 0) 0xffffd1 else 0xffad47))
            }
        }
        drawCircle(ink(0xfff8dc), 7f, moth)
    }

    private fun DrawScope.knotPiano() {
        // A rotating trefoil carries a series of hinged piano keys. Depth determines overlap.
        glow(Offset.Zero, 440f, ink(0x334e91, .6f))
        val portrait = y > x
        rotate(if (portrait) 90f else 0f, Offset.Zero) {
            val stretch = min(1.45f, max(x, y) / 360)

            fun orbit(a: Float): Offset {
                val p = Offset(77 * (sin(a) + 2 * sin(2 * a)), 72 * (cos(a) - 2 * cos(2 * a)))
                val angle = t * .23f
                return Offset((cos(angle) * p.x - sin(angle) * p.y) * stretch, sin(angle) * p.x + cos(angle) * p.y)
            }

            fun depth(a: Float) = .5f - .5f * sin(3 * a)
            repeat(100) { i ->
                val a = i * TAU / 100 - t * .48f
                val p = orbit(a) * 1.36f
                drawCircle(ink(0x8fcbff, .53f), 1 + depth(a) * 2, p)
            }
            val order = if (reduced) fewerKeys else allKeys
            val count = order.size
            val phase = t * .33f
            sortDepth(order) { depth(it * TAU / count + phase) }
            for (slot in 0 until count) {
                val i = order[slot]
                val a = i * TAU / count + phase
                val q = delayed(min(i, count - i) * .43f)
                val p = orbit(a)
                val d = orbit(a + .01f) - orbit(a - .01f)
                val tangent = d / d.getDistance()
                val n = Offset(-tangent.y, tangent.x)
                val z = depths[i]
                val short = i % 7 != 0 && i % 7 != 3
                val span = (18 + 38 * z) * (if (short) .69f else 1f)
                val axis = n * cos(3 * a + t * .7f) + Offset(.44f, -.8f) * sin(3 * a + t * .7f)
                val hinge = p - axis * span
                val tip = p + axis * (span * (1 + q.low * .8f)) + Offset(0f, -q.mid * 32)
                val w = tangent * (d.getDistance() * .93f * 156 / count)
                val extrude = Offset(4f, 9 + q.high * 11)
                val c = if (short) {
                    lerp(ink(0x2c4acd), ink(0x52f6de), q.mid)
                } else {
                    lerp(ink(0xff815c), ink(0xffefa1), q.low)
                }

                fun quad(
                    a: Offset,
                    b: Offset,
                    c: Offset,
                    d: Offset,
                    color: Color,
                ) {
                    faces.quad(drawContext.canvas, a, b, c, d, color)
                }
                val shade = lerp(ink(0x080b26), c, .32f + .68f * z)
                quad(hinge - w, tip - w, tip - w + extrude, hinge - w + extrude, ink(0x151535))
                quad(tip - w, tip + w, tip + w + extrude, tip - w + extrude, lerp(ink(0x101337), shade, .55f))
                quad(hinge - w, tip - w, tip + w, hinge + w, shade)
                val lip = Offset(0f, 1.5f + q.high * 2)
                quad(tip - w, tip + w, tip + w + lip, tip - w + lip, ink(0xfafad1, .5f + .5f * z))
                if (i % 7 == 0) {
                    faces.flush(drawContext.canvas)
                    val satellite = tip + axis * (22 + 45 * q.high)
                    drawLine(shade, tip, satellite, 1.7f)
                    glow(satellite, 19f, ink(0xffb13b, .74f))
                    drawCircle(ink(0xfff3b3), 3 + 4 * q.low, satellite)
                }
            }
            faces.flush(drawContext.canvas)
        }
    }

    private fun DrawScope.phaseChange() {
        // The bass closes the gap between two pools. A pulse travels through the outer contours.
        val wide = x >= y
        val reach = min(max(x, y), 590f)
        val step = max(if (reduced) 7.5f else 4.5f, max(x, y) / 200f)
        val field = fieldCache?.takeIf { it.x == x && it.y == y && it.step == step } ?: LiquidField(x, y, step).also { fieldCache = it }
        field.values.fill(0f)

        fun pool(
            u: Float,
            v: Float,
            r: Float,
        ) {
            field.add(if (wide) u else v, if (wide) v else u, r)
        }
        for (sign in sides) {
            val angle = t * .82f + sign * .5f
            val dist = reach * (.39f - .245f * b + .038f * sin(t * .95f))
            val offset = 82 * sin(t * .76f) * (1 - .62f * b)
            pool(sign * dist, sign * offset, 114 + 21 * b)
            pool(sign * (dist + 77 * cos(angle)), sign * (offset + 119 * sin(angle)), 48 + 52 * m)
            pool(sign * (dist - 113 * sin(angle)), sign * (offset - 99 * cos(angle)), 42 + 45 * m)
            repeat(6) { k ->
                val a = angle + k * TAU / 6
                val q = history(k * 3)
                pool(
                    sign * (dist + (175 + 24 * q.mid) * cos(a)),
                    sign * (offset + 158 * sin(a)),
                    8 + noise(k + 1) * 11 + 17 * q.high,
                )
            }
        }
        val stops = listOf(0x132455, 0x1a4d91, 0x148ca8, 0x44e1c6, 0xfff7c3, 0xffaa52, 0xff4d37, 0xb81750, 0x3a0e43, 0x100c28)
        repeat(26) { i ->
            val q = delayed((25 - i) * .58f)
            val level = .197f * 1.166f.pow(i) * (1 - .084f * q.low)
            val p = field.contour(level)
            val k = i * 9f / 25
            val n = min(k.toInt(), 8)
            val base = lerp(ink(stops[n]), ink(stops[n + 1]), k - n)
            drawPath(p, base)
            drawPath(p, ink(0x090e2b, .62f), style = hairline)
            if (i % 4 == 1) drawPath(p, ink(0xffefaf, .17f + .8f * q.high), style = Stroke(.9f + q.high * 3))
        }
    }

    private fun DrawScope.echoChamber() {
        // A hexagonal delay line. Each ring reads one earlier slice of sound.
        val spacing = if (reduced) 1.35f else 1f
        val span = spacing * (if (y > x) 16.5f else 17.5f)
        val dx = span * 1.73205f
        val dy = span * .91f
        val cy = if (y > x) 40f else 35f
        val dark = ink(0x0a071e)
        val violet = ink(0x793dff)
        val peach = ink(0xff865c)
        val gold = ink(0xfffac0)
        glow(Offset(0f, cy), 420f, ink(0x49236e, .7f))

        fun facet(
            a: Offset,
            b: Offset,
            c: Offset,
            d: Offset,
            color: Color,
        ) {
            faces.quad(drawContext.canvas, a, b, c, d, color)
        }
        val rings = ceil((if (y > x) 21f else 19f) / spacing).toInt()
        for (row in -rings..rings) {
            for (col in -rings..rings) {
                val ix = col + .5f * row
                val z = row * .8660254f
                val r = spacing * sqrt(ix * ix + z * z)
                val a = atan2(z, ix)
                val limit = if (y > x) spacing * sqrt((ix * .111f).pow(2) + (z * .056f).pow(2)) else r / 16
                if (limit > 1 || r < 1.7f || abs(ix * dx) > x + dx || row * dy + cy + dy < -y) continue
                val delay = r * 2.75f
                val q = history(delay.toInt())
                val next = history(delay.toInt() + 1)
                val f = delay % 1
                val bass = q.low * (1 - f) + next.low * f
                val mid = q.mid * (1 - f) + next.mid * f
                val high = q.high * (1 - f) + next.high * f
                val blade = (.5f + .5f * cos(5 * a - r * .55f + t * .91f)).pow(2)
                val fade = (1 - limit.pow(3)).coerceIn(0f, 1f)
                val height = 5 + fade * (12 + 73 * bass + blade * (13 + 101 * mid))
                val p = Offset(ix * dx, row * dy + cy - height)
                val down = Offset(0f, height)
                val l = p + Offset(-dx * .48f, dy * .315f)
                val rgt = p + Offset(dx * .48f, dy * .315f)
                val front = p + Offset(0f, dy * .64f)
                val light = (bass * .8f + blade * mid * .72f).coerceIn(0f, 1f)
                val tone = lerp(violet, peach, light)
                val top = lerp(dark, tone, fade * (.23f + .77f * light))
                facet(l, front, front + down, l + down, lerp(dark, top, .46f))
                facet(front, rgt, rgt + down, front + down, lerp(dark, top, .16f))
                val back = p - Offset(0f, dy * .64f)
                val upperLeft = Offset(l.x, p.y - dy * .315f)
                val upperRight = Offset(rgt.x, p.y - dy * .315f)
                val surface = lerp(top, gold, high * fade * .59f)
                facet(l, front, rgt, back, surface)
                faces.triangle(drawContext.canvas, l, back, upperLeft, surface)
                faces.triangle(drawContext.canvas, rgt, upperRight, back, surface)
                val edge = lerp(top, gold, fade * (.19f + high * .77f))
                val lip = Offset(0f, 1.4f)
                facet(l, front, front + lip, l + lip, edge)
                facet(front, rgt, rgt + lip, front + lip, edge)
                val spark = ease((high * .59f - noise(527 + row * 43 + col)) / .28f)
                if (spark > 0f) {
                    faces.flush(drawContext.canvas)
                    val star = p - Offset(0f, high * fade * (23 + 74 * noise(row + 798 * col)))
                    drawLine(gold.copy(alpha = fade * .32f * spark), p, star, 1f)
                    drawCircle(gold.copy(alpha = spark), 1 + 2 * high, star)
                }
            }
        }
        faces.flush(drawContext.canvas)
        val origin = Offset(0f, cy - 160 - 44 * b)
        val radius = 37 + 19 * b
        val apex = origin - Offset(0f, radius * 1.3f)
        val bottom = origin + Offset(0f, radius * 1.3f)
        glow(origin, 150f, peach.copy(alpha = .23f + .45f * b))
        drawLine(gold.copy(alpha = .5f), bottom, Offset(0f, cy - 30), 1.5f)

        fun equator(i: Int): Offset {
            val a = i * TAU / 6 + t * .74f
            return origin + Offset(radius * cos(a), radius * .33f * sin(a))
        }
        for (i in 0..5) {
            val a = (i + .5f) * TAU / 6 + t * .74f
            if (sin(a) < 0) continue
            val p = equator(i)
            val q = equator(i + 1)
            val col = lerp(peach, gold, .5f + .5f * cos(a))
            facet(apex, p, q, apex, col)
            facet(bottom, p, q, bottom, lerp(violet, peach, .5f + .5f * cos(a)))
            faces.flush(drawContext.canvas)
            drawLine(gold, p, q, 1.4f)
            drawLine(gold, apex, p, 1f)
        }
    }

    private fun DrawScope.eventHorizon() {
        val radius = 90 + 48 * b
        val ice = ink(0x58dfff)
        val hot = ink(0xff894a)
        val white = ink(0xfff4d4)
        // A pulse passes through the photon ring and spreads into the disk.
        glow(Offset.Zero, 460f, ink(0x28247c, .48f + .21f * m))
        repeat(count(380, 210)) { i ->
            val a = noise(i) * TAU
            val distance = 134 + noise(i + 610) * max(x, y) * 1.23f
            val v = polar(distance, a + t * (.009f + 4000 / (distance * distance * distance)))
            if (abs(v.x) > x + 2 || abs(v.y) > y + 2) return@repeat
            val intensity = .17f + noise(i + 55) * (.38f + .45f * h)
            drawCircle(
                if (i % 3 == 0) white.copy(alpha = intensity) else ice.copy(alpha = intensity),
                .42f + noise(76 + i) * 1.32f,
                v,
            )
        }
        rotate((if (y > x) -57f else -12f) + 6 * sin(t * .29f), Offset.Zero) {
            glow(Offset(-radius, 0f), 265 + 59 * m, ice.copy(alpha = .43f))
            glow(Offset(radius, 0f), 257 + 47 * m, hot.copy(alpha = .39f))
            repeat(9) { k ->
                val v = k / 8f
                val q = delayed(k * 1.6f)
                val r = radius + 6 + v * 132
                drawCircle(ink(0xffb782, (1 - v) * (.04f + .21f * q.low)), r, Offset.Zero, style = Stroke(1 + q.low * 3))
            }
            val length = max(x, y) * 1.42f

            // Light from the far side bends above the core and forms a fainter lower image.
            fun plume(
                u: Float,
                v: Float,
                side: Float,
                q: Sound,
            ): Offset {
                val z = u * length
                val bend = radius + 14 + v * (32 + 54 * q.mid)
                val edge = abs(z) / bend
                val arc = bend * sqrt(max(0f, 1 - edge * edge * .55f)) * ease((1.35f - edge) * 2.4f)
                val fall = ease(1.25f - edge)
                val curl = sin(u * 9 + v * 5 - t * 2) * (8 + q.mid * 16)
                val height = arc * (.74f + .26f * fall) + curl + v * 31 + 5 * sin(t * 2 + v * 14 + u * 6)
                return Offset(z, side * height * (if (side > 0) .84f else 1f))
            }
            val gradient = Brush.horizontalGradient(
                listOf(ink(0x18276b, .05f), ice, white, hot, ink(0xad195c, .08f)),
                -length * .88f,
                length * .88f,
            )
            for (side in sides) {
                val layers = count(27, 17)
                repeat(layers) { i ->
                    val v = i.toFloat() / (layers - 1)
                    val q = delayed(v * 15)
                    val path = resetPath()
                    for (j in 0..116) {
                        val p = plume(j / 58f - 1, v, side, q)
                        if (j == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                    }
                    val alpha = (1 - v * .84f) * (.37f + .6f * noise(i)) * (if (side < 0) 1f else .57f)
                    drawPath(path, gradient, alpha = alpha, style = Stroke(if (i % 4 == 0) 2.4f + q.high * 1.3f else 0f))
                    if (i % 9 == 0) drawPath(path, gradient, alpha = alpha * .13f, style = Stroke(15f))
                }
            }
            drawCircle(ink(0x01020b), radius, Offset.Zero)
            for (k in 1..6) drawCircle(hot.copy(alpha = .36f / k), radius, Offset.Zero, style = Stroke(k * 4f))
            drawCircle(white, radius, Offset.Zero, style = Stroke(1.6f + h * 2))
            repeat(130) { i ->
                val a = i * TAU / 130 + t * .38f
                val q = delayed((1 + sin(a)) * 4)
                val intensity = .32f + .68f * noise(i)
                drawLine(
                    white.copy(alpha = intensity),
                    polar(radius + 3, a),
                    polar(radius + 5 + intensity * (5 + 21 * q.high), a + .013f),
                    1.4f,
                )
            }
            val slices = count(23, 14)
            repeat(slices) { i ->
                val v = i.toFloat() / (slices - 1)
                val q = delayed(v * 10)
                val path = resetPath()
                for (j in 0..68) {
                    val u = j / 34f - 1
                    val z = u * length
                    val depth = exp(-u * u * 12)
                    val ripple = sin(u * 9 + t * 1.7f + v * 4) * (8 + 16 * q.mid)
                    val top = (v - .5f) * (13 + depth * (32 + 32 * q.low)) + depth * (radius * .32f + 8) + ripple
                    if (j == 0) path.moveTo(z, top) else path.lineTo(z, top)
                }
                drawPath(path, gradient, alpha = .17f + .6f * noise(i + 4), style = Stroke(if (i % 3 == 0) 2f + q.high else 0f))
                if (i % 7 == 0) drawPath(path, gradient, alpha = .08f, style = Stroke(20f))
            }
            repeat(210) { i ->
                val u = ((noise(i) + t * (.09f + .24f * noise(i + 89))) % 1) * 2 - 1
                val d = exp(-u * u * 12)
                val p = Offset(u * length, d * radius * .34f + (noise(i + 134) - .5f) * (61 + 38 * m) + 12 * sin(9 * u + t * 1.7f))
                drawLine(white.copy(alpha = .18f + .67f * h), p, p + Offset(3 + 16 * noise(i + 10), -u * d * 4), .7f + h)
            }
        }
    }

    private fun DrawScope.lumenWings() {
        val cyan = ink(0x40f6dc)
        val coral = ink(0xff557f)
        val violet = ink(0x8241ff)
        val honey = ink(0xffd390)
        glow(Offset.Zero, 410f, ink(0x112b5a, .8f))
        repeat(240) { i ->
            val p = Offset((noise(i) * 2 - 1) * x + 12 * sin(i + t), y - (noise(i + 18) * 2 * y + t * (14 + 17 * noise(i))) % (2 * y))
            drawCircle(honey.copy(alpha = .08f + (.22f + .4f * h) * noise(i + 34)), .6f + 1.6f * noise(i + 83), p)
        }
        val width = min(1.55f, x / 278)
        val stretch = min(1.34f, y / 300)
        for (s in sides) {
            glow(Offset(s * 142 * width, -65f), 235f, cyan.copy(alpha = .1f + .13f * b))
            glow(Offset(s * 91 * width, 112f), 157f, coral.copy(alpha = .19f + .11f * m))
            // The wings open together on bass, while individual filaments carry midrange echoes.
            for (lobe in 0..1) {
                val upper = lobe == 1
                val start = if (upper) violet else coral
                val end = if (upper) cyan else honey

                fun point(
                    u: Float,
                    v: Float,
                    q: Sound,
                ): Offset {
                    val arch = sin(u * 3.1415926f).coerceAtLeast(0f)
                    val spread = .57f + .37f * b + .045f * sin(t * 2.4f)
                    val feather = sin(17 * v - 3 * u + t * 1.5f) * q.mid
                    val reach = if (upper) 266 - 145 * v + 16 * feather else 192 - 149 * v + 12 * feather
                    val height = if (upper) -206 + 204 * v else 104 + 111 * v
                    val curve = if (upper) -87f else 58f
                    val z = arch * (reach + 41 * cos(u * 3.14159f) + 19 * q.mid)
                    val lift = arch * (height + curve * cos(u * 3.14159f) + 14 * sin(6 * u + t + v * 5) * q.mid)
                    return Offset(s * (9 + z * width * spread), stretch * lift + (if (upper) -21f else 18f))
                }
                val count = if (upper) count(38, 26) else count(28, 18)
                repeat(count) { k ->
                    val v = k.toFloat() / count
                    val q = delayed(v * 11 + (if (upper) 0 else 3))
                    val col = lerp(start, end, .5f + .5f * cos(v * 6.28f + t * .41f))
                    trace(46, col.copy(alpha = .46f + .52f * (1 - v)), 0f) { u -> point(u, v, q) }
                    if (k % 9 == 0) {
                        drawPath(path, col.copy(alpha = .15f), style = Stroke(7f))
                        drawPath(path, col.copy(alpha = .95f), style = Stroke(1.8f))
                    }
                    val phase = (t * (.22f + .08f * noise(k)) + k * .618f) % 1
                    val p = point(phase, v, q)
                    val strength = sin(phase * 3.14159f).coerceAtLeast(0f)
                    val size = (1.1f + 4 * noise(k + 8) * q.high) * strength
                    if (k % 4 == 0) glow(p, 5 + size * 3, col.copy(alpha = .62f * strength))
                    drawCircle(honey.copy(alpha = .45f + .54f * q.high), size, p)
                }
                for (k in wingAudio.indices) wingAudio[k] = delayed(k / 26f * 11 + if (upper) 0f else 3f)
                repeat(7) { i ->
                    val u = .23f + .088f * i
                    trace(26, ink(0xfff6cc, .3f + .38f * h), 0f) { v ->
                        point(u + v * .07f, v, wingAudio[(v * 26).roundToInt()])
                    }
                }
            }
            trace(45, cyan.copy(alpha = .8f), 1.7f) { v ->
                Offset(s * (6 + 86 * v * v + 13 * v * sin(6 * v + t)), -51 - v * (105 + 29 * m))
            }
        }
        for (i in -6..10) {
            val p = Offset(0f, i * 10f)
            val r = 11 - abs(i) * .77f + 6 * b
            glow(p, r * 2.4f, honey.copy(alpha = .24f))
            drawCircle(lerp(coral, honey, 1 - abs(i) * .08f), r, p)
        }
        glow(Offset.Zero, 42f + 48 * b, honey.copy(alpha = .55f))
    }

    private fun DrawScope.onTheRecord() {
        val coal = ink(0x15151e)
        val cream = ink(0xfff4dc)
        val red = ink(0xff081c)
        val darkRed = ink(0xc7081c)
        val peach = ink(0xff9273)
        val core = 81f + 31 * b
        val extent = (x + y) * .707107f
        val samples = count(100, 68)
        val geometry = record?.takeIf { it.samples == samples } ?: RecordGeometry(samples).also { record = it }
        geometry.resize(extent)
        val stripes = geometry.stripes
        val groove = geometry.groove
        // A diagonal score: each strip splits into fine grooves at the play head.
        rotate(45f, Offset.Zero) {
            val n = ceil(extent / 58).toInt() + 1
            for (k in 0..samples) {
                val u = stripes[k][0]
                val q = delayed(abs(u) * .038f)
                val lift = geometry.lift[k]
                val spread = geometry.spread[k]
                val wave = (13 + 34 * q.mid) * sin(.016f * u - t * 2.3f) +
                    (9 + 12 * q.high) * sin(u * .033f - t * 1.7f)
                val sample = stripes[k]
                sample[1] = (core + 39) * lift
                sample[2] = spread * (14 + 21 * q.low)
                sample[3] = wave * (1 - lift * .94f)
                sample[4] = (14 + 13 * q.mid) * (.9f - .75f * spread)
            }

            // Each lane shares the same samples; calculate lateral coefficients just once.
            fun lane(l: Float) {
                val z = abs(l)
                val attenuation = sign(l) * exp(-z * .0038f)
                val sway = sign(l) * sin(z * .022f - t * 2)
                val flow = cos(l * .008f + t * .24f)
                val phase = l * .019f + t
                val sinPhase = sin(phase)
                val cosPhase = cos(phase)
                for (k in 0..samples) {
                    val a = stripes[k]
                    groove[k] =
                        l + a[1] * attenuation + a[2] * sway + a[3] * flow +
                        a[4] * (geometry.sine[k] * cosPhase + geometry.cosine[k] * sinPhase)
                }
            }

            fun at(u: Float): Offset {
                val k = (u * samples).toInt().coerceIn(0, samples - 1)
                return Offset(u * 2 * extent - extent, groove[k] + (groove[k + 1] - groove[k]) * (u * samples - k))
            }
            for (j in -n until n) {
                val l = (j + .5f) * 58
                val q = delayed(abs(l) * .022f)
                val w = 14 + 8 * q.low
                lane(l - w)
                groove.copyInto(geometry.lower)
                lane(l + w)
                val alternate = j.mod(2)
                val c = if (alternate == 0) red else darkRed
                geometry.ribbon(drawContext.canvas, alternate, c, peach, q.mid)
                lane(l + w + 3)
                val path = geometry.lines
                path.rewind()
                path.moveTo(-extent, groove[0])
                for (k in 1..samples) path.lineTo(stripes[k][0], groove[k])
                drawPath(path, cream.copy(alpha = .68f), style = geometry.rim)
                path.rewind()
                for (i in 1..count(4, 2)) {
                    lane(l + w + 3 + i * (if (reduced) 5.2f else 2.6f))
                    path.moveTo(-extent, groove[0])
                    for (k in 1..samples) path.lineTo(stripes[k][0], groove[k])
                }
                drawPath(path, c.copy(alpha = .7f), style = hairline)
                path.rewind()
                lane(l)
                repeat(6) { i ->
                    val u = (noise(j * 43 + i) + (t * (.07f + .038f * noise(j)))) % 1
                    val o = Offset(0f, (noise(i + 37 * j) - .5f) * w * 1.4f)
                    val p = at(u) + o
                    val end = at(min(1f, u + .006f + .031f * q.high)) + o
                    path.moveTo(p.x, p.y)
                    path.lineTo(end.x, end.y)
                }
                drawPath(path, cream.copy(alpha = .18f + q.high * .77f), style = geometry.dash)
            }
        }
        for (k in currentAudio.indices) currentAudio[k] = delayed(k / 58f * 18)
        // Two small currents orbit the label, then unwind into the diagonal stripes.
        rotate(45f, Offset.Zero) {
            for (side in 0..1) {
                rotate(side * 180f, Offset.Zero) {
                    fun current(
                        u: Float,
                        v: Float,
                        q: Sound,
                    ): Offset {
                        val reach = core + 53 + u * (extent - core - 53)
                        val curl = (v - .5f) * (1 - u)
                        val angle = curl * (1.68f + .26f * q.mid) * exp(-u * 2.1f)
                        return polar(reach, angle) + Offset(0f, (19 + 12 * q.mid) * sin(10 * u - t * 2 + side) * sin(u * 3.14159f))
                    }
                    val strands = count(12, 7)
                    repeat(strands) { i ->
                        val v = i.toFloat() / (strands - 1)
                        trace(58, cream.copy(alpha = .14f + .12f * h), 0f) { u -> current(u, v, currentAudio[(u * 58).roundToInt()]) }
                        val u = (t * (.18f + noise(i) * .11f) + i * .618f + side * .47f) % 1
                        val strength = ease(u * 10) * ease((1 - u) * 7)
                        val q = delayed(u * 18)
                        val p = current(u, v, q)
                        val r = (2 + noise(i + 21) * 4 + 5 * q.high) * strength
                        drawCircle(coal, r + 1, p)
                        drawCircle(if (i % 3 == 0) red else cream, r, p)
                        if (i % 3 == 0) drawCircle(cream, r * .55f, p)
                    }
                }
            }
        }
        // Scalloped popcorn edges break into waves of concentric, printed arcs.
        for (side in -1..1 step 2) {
            rotate(if (side == 1) 0f else 180f, Offset.Zero) {
                val slope = atan2(y, x)
                val length = hypot(x, y)
                val normal = Offset(-sin(slope), cos(slope))
                val along = Offset(cos(slope), sin(slope))
                val edge = 2 * x * y / length
                for (row in 0..2) {
                    val offset = edge * (.91f + row * .19f)
                    for (i in -7..7) {
                        val u = i * 111f + row * 51 + 22 * sin(t * .52f + row)
                        val q = delayed(abs(i) * 1.9f + row * 3)
                        val p = along * u + normal * offset
                        if (abs(p.x) > x + 160 || abs(p.y) > y + 160) continue
                        val r = 78 + 38 * noise(i + row * 35) + 27 * q.mid + 11 * cos(i + t)
                        val dx = max(0f, abs(p.x) - x)
                        val dy = max(0f, abs(p.y) - y)
                        val distance = sqrt(dx * dx + dy * dy)
                        if (distance > r + 6) continue
                        val base = when (row) {
                            0 -> cream
                            1 -> coal
                            else -> darkRed
                        }
                        val line = when (row) {
                            0 -> darkRed
                            1 -> cream
                            else -> peach
                        }
                        drawCircle(coal, r + 5, p)
                        drawCircle(base, r, p)
                        repeat(8) { k ->
                            val radius = r * (.17f + k * .105f)
                            if (radius + 2 >= distance) {
                                drawCircle(
                                    line.copy(alpha = .39f + .5f * q.high),
                                    radius,
                                    p,
                                    style = if (k % 3 == 0) geometry.bold else geometry.thin,
                                )
                            }
                        }
                        drawCircle(line, 6f + 8 * q.high, p)
                    }
                }
            }
        }
        // The record is a circular history. A beat starts at the tip and runs both ways.
        drawCircle(coal, core + 48, Offset.Zero)
        drawCircle(cream, core + 46, Offset.Zero, style = Stroke(2f))
        repeat(120) { i ->
            val direction = geometry.ticks[i]
            val q = delayed(min(i, 120 - i) * .31f)
            val reach = 10 + 25 * q.low + 13 * q.mid + q.high * (7 + noise(i) * 23)
            val tip = direction * (core + 8 + reach)
            drawLine(
                if (i % 5 == 0) cream else lerp(darkRed, peach, q.high),
                direction * (core + 7),
                tip,
                if (i % 5 == 0) 3.5f else 2.2f,
            )
            if (i % 5 == 0) drawCircle(cream, 1.5f + q.high * 2, tip)
        }
        drawCircle(ink(0x090912), core + 3, Offset.Zero)
        repeat(9) { j ->
            val radius = core * (.53f + .051f * j)
            drawCircle(ink(0xffe6ce, .17f), radius, Offset.Zero, style = Stroke(1.15f))
            repeat(2) { k ->
                val start = t * 55 + 180 * k + 4 * j
                drawArc(
                    if (j % 3 == 0) cream else red,
                    start,
                    24 + 35 * m,
                    false,
                    Offset(-radius, -radius),
                    Size(2 * radius, 2 * radius),
                    style = Stroke(1.9f),
                )
            }
        }
        drawCircle(cream, core * .57f, Offset.Zero)
        val play = resetPath().apply {
            val r = core * .37f
            moveTo(-.54f * r, -.71f * r)
            quadraticTo(-.54f * r, -1.04f * r, -.23f * r, -.86f * r)
            lineTo(.97f * r, -.17f * r)
            quadraticTo(1.25f * r, 0f, .97f * r, .17f * r)
            lineTo(-.23f * r, .86f * r)
            quadraticTo(-.54f * r, 1.04f * r, -.54f * r, .71f * r)
            close()
        }
        drawPath(play, coal)
    }
}

// Interpolate crossings on shared grid edges, then follow the edges into closed contours.
private class LiquidField(
    val x: Float,
    val y: Float,
    val step: Float,
) {
    val cols = ceil(2 * x / step).toInt() + 5
    val rows = ceil(2 * y / step).toInt() + 5
    val values = FloatArray(cols * rows)
    val links = IntArray(values.size * 2)
    val startX = -(cols - 1) * step * .5f
    val startY = -(rows - 1) * step * .5f
    private val path = Path().apply { fillType = PathFillType.EvenOdd }

    fun add(
        cx: Float,
        cy: Float,
        r: Float,
    ) {
        val rr = r * r
        for (j in 1 until rows - 1) {
            val dy = startY + j * step - cy
            val d = dy * dy + 16
            for (i in 1 until cols - 1) {
                val dx = startX + i * step - cx
                values[j * cols + i] += rr / (d + dx * dx)
            }
        }
    }

    fun contour(level: Float): Path {
        links.fill(-1)
        path.rewind()
        for (j in 0 until rows - 1) {
            for (i in 0 until cols - 1) {
                val k = j * cols + i
                val a = values[k] >= level
                val b = values[k + 1] >= level
                val c = values[k + cols + 1] >= level
                val d = values[k + cols] >= level
                if (a == b && b == c && c == d) continue
                val top = k * 2
                val right = top + 3
                val bottom = top + cols * 2
                val left = top + 1
                // Clockwise traversal of the cell, interior to the right.
                if (a && !b) {
                    links[top] = if (c && !d) {
                        left
                    } else if (c) {
                        right
                    } else if (d) {
                        bottom
                    } else {
                        left
                    }
                }
                if (b && !c) {
                    links[right] = if (d && !a) {
                        top
                    } else if (d) {
                        bottom
                    } else if (a) {
                        left
                    } else {
                        top
                    }
                }
                if (c && !d) {
                    links[bottom] = if (a && !b) {
                        right
                    } else if (a) {
                        left
                    } else if (b) {
                        top
                    } else {
                        right
                    }
                }
                if (d && !a) {
                    links[left] = if (b && !c) {
                        bottom
                    } else if (b) {
                        top
                    } else if (c) {
                        right
                    } else {
                        bottom
                    }
                }
            }
        }
        for (start in links.indices) {
            if (links[start] < 0) continue
            var edge = start
            do {
                val k = edge / 2
                val vertical = edge % 2 == 1
                val end = k + if (vertical) cols else 1
                val f = (level - values[k]) / (values[end] - values[k])
                val px = startX + step * (k % cols + if (vertical) 0f else f)
                val py = startY + step * (k / cols + if (vertical) f else 0f)
                if (edge == start) path.moveTo(px, py) else path.lineTo(px, py)
                val next = links[edge]
                links[edge] = -1
                edge = next
            } while (edge >= 0 && edge != start)
            path.close()
        }
        return path
    }
}

// Cache unboxed colors across frames. Drift invalidates only the blended result.
internal class ColorCache {
    private val keys = IntArray(256) { -1 }
    private val values = LongArray(256)
    private var palette = -1
    private var blend: Blend? = null

    fun begin(
        next: Int,
        transition: Blend?,
    ) {
        if (next != palette || blend != transition) keys.fill(-1)
        palette = next
        blend = transition
    }

    fun color(
        rgb: Int,
        alpha: Float = 1f,
    ): Color {
        val slot = (rgb * 0x9e3779b9.toInt()) ushr 24
        if (keys[slot] != rgb) {
            val mix = blend
            val result = if (mix == null) tint(rgb, palette) else lerp(tint(rgb, mix.from), tint(rgb, mix.to), mix.amount)
            keys[slot] = rgb
            values[slot] = result.value.toLong()
        }
        val c = Color(values[slot].toULong())
        return if (alpha == 1f) c else c.copy(alpha = alpha.coerceIn(0f, 1f))
    }
}

// Fixed grain positions, grouped by color and dot size. Only resize the coordinates when the viewport changes.
private class Grain {
    private val points = Array(8) { FloatArray(872) }
    private var width = 0f
    private var height = 0f

    fun draw(
        scope: DrawScope,
        x: Float,
        y: Float,
        paint: Paint,
        dark: Color,
        light: Color,
    ) {
        if (width != x || height != y) {
            width = x
            height = y
            for (i in points.indices) {
                val batch = points[i]
                for (j in batch.indices step 2) {
                    val seed = i + j * 4
                    batch[j] = x * (noise(seed) * 2 - 1)
                    batch[j + 1] = y * (noise(seed + 4681) * 2 - 1)
                }
            }
        }
        for (i in points.indices) {
            paint.color = if (i % 2 == 0) dark else light
            paint.strokeWidth = 1f + (i / 2) * .5f
            scope.drawContext.canvas.drawRawPoints(PointMode.Points, points[i], paint)
        }
    }
}
