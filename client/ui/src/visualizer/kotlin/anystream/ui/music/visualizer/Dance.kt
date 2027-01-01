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

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal const val DANCE_SCENE = 17

private class MeshPoint(
    val x: Float,
    val y: Float,
)

private const val STILL = 0
private const val HIP = 1
internal const val DANCE_BODY = 2
private const val HEAD = 3
internal const val DANCE_HAIR = 4
private const val VEIL = 5
private const val HEM = 6
private const val LEFT = 7
private const val RIGHT = 10
private const val HALO = 13
private const val WAVE = 14
private const val JEWEL = 15
private const val BEAT = 16
private const val SPOKE = 17

// Three frequency bands drive the spokes. Use the remaining transform slots
// for a chain of cloth sections, from the pinned shoulder to the fringe.
private val silkJoints = intArrayOf(20, 21, 22, 23, 24, 31, VEIL)
private const val SILK_SPAN = 404f
private const val LEFT_FINGERS = 27
private const val RIGHT_FINGERS = 30
private const val HAND_SCALE = 1.16f
private const val KNUCKLE = 16f
private const val FLOOR = 254
private const val PLEAT_CENTER = .5925f
private const val SHOULDER_X = -34
private const val SHOULDER_Y = -100
private const val SHOULDER_RADIUS = 20

// Grounded toes use the stage transform, leaving two slots for the hands.
internal enum class DanceFoot(
    val joint: Int,
    val toe: Int,
) {
    LEFT(25, -13),
    RIGHT(28, 86),
}

private const val BLACK = 0
private const val WINE = 1
private const val RED = 2
private const val MARIGOLD = 3
private const val CREAM = 4
private const val GOLD = 5
private const val SKIN = 6
private const val SHADE = 7
private const val LIGHT = 8
private const val VIOLET = 9
private const val PLUM = 10
private const val SILK = 11
private const val LILAC = 12
private const val INK = 13
private const val RUBY = 14
private const val SAFFRON = 15
private const val AMBER = 16
private const val LEAF = 17
private const val FOREST = 18
private const val JADE = 19
private const val INDIGO = 20
private const val COBALT = 21
private const val AZURE = 22
private const val PEARL = 23

private val dyes = intArrayOf(
    0x100d19,
    0x54162e,
    0xcb2140,
    0xda701c,
    0xffebc0,
    0xffbf4c,
    0xc3643c,
    0x783131,
    0xff9d61,
    0x7230bf,
    0x370f61,
    0xa84ae2,
    0xe495ff,
    0x382342,
    0xa30e34,
    0xfa8030,
    0x99460b,
    0x148434,
    0x095829,
    0x49be76,
    0x0c183b,
    0x204bbc,
    0x609bf2,
    0xdfdee3,
)

internal val danceShader = ShaderScene(dyes, ShaderPrograms.dance, ::DanceMesh, opaque = true)

// Each joint occupies two vec3 rows in the existing uniform buffer. Derive
// the pose once per frame so both renderers share the same articulated motion.
private fun FloatArray.joint(
    id: Int,
    parent: Int,
    x: Float,
    y: Float,
    angle: Float,
    scale: Float = 1f,
) {
    val p = parent * 6
    val k = id * 6
    val c = cos(angle) * scale
    val s = sin(angle) * scale
    this[k] = this[p] * c + this[p + 1] * s
    this[k + 1] = this[p + 1] * c - this[p] * s
    this[k + 2] = this[p] * x + this[p + 1] * y + this[p + 2]
    this[k + 3] = this[p + 3] * c + this[p + 4] * s
    this[k + 4] = this[p + 4] * c - this[p + 3] * s
    this[k + 5] = this[p + 3] * x + this[p + 4] * y + this[p + 5]
}

private fun FloatArray.footPose(
    foot: DanceFoot,
    pitch: Float,
    lean: Float,
) {
    joint(foot.joint, STILL, foot.toe.toFloat(), FLOOR.toFloat(), pitch)
    joint(foot.joint + 1, foot.joint, -30f, -15f, lean - pitch)
}

// A bass attack lifts the hip, then settles through a smaller rebound.
// Sample the response every 1/30 s, independent of the display refresh rate.
private val hipResponse = floatArrayOf(.18f, .64f, 1f, .84f, .42f, -.08f, -.46f, -.55f, -.32f, -.1f)

internal inline fun hipBounce(sample: (Int) -> Sound): Float {
    var level = sample(0).low
    var bounce = 0f
    for (i in hipResponse.indices) {
        val older = sample(i + 1).low
        // Count only rises above the quiet floor, so held notes settle.
        val rise = (level - maxOf(.28f, older)).coerceAtLeast(0f)
        bounce += rise * hipResponse[i]
        level = older
    }
    return .8f * (2.15f * bounce).coerceIn(-.55f, 1f)
}

internal fun FloatArray.dancePose(
    t: Float,
    q: Sound,
    bump: Float,
    echo: Sound,
) {
    this[0] = 1f
    this[4] = 1f
    // Lead with the hips. The ribs, head and hands follow on different
    // phases so the weight transfer travels through the whole silhouette.
    val reach = sin(t * 1.34f + .5f)
    val cycle = t * 2.4f + .21f * reach
    val sway = sin(cycle)
    val turn = cos(cycle)
    val lift = sin(2 * cycle)
    val roll = sin(cycle - .62f)
    val breath = sin(t * 1.1f - .4f)
    val pulse = .65f * q.low + .35f * echo.low
    val accent = bump * (sway + .32f * turn)
    val depth = 8f * turn * turn + 8f * pulse - 5f * bump
    val tilt = -.155f * sway + .062f * turn - .16f * accent
    val shift = (34f + pulse * 7) * sway + 4f * lift + 9f * accent
    joint(HIP, STILL, shift, depth + 5f * lift, tilt)
    // Counterbalance at the ribs so the head stays steady on a kick.
    joint(DANCE_BODY, HIP, 0f, 0f, -.19f * roll - tilt + .09f * breath - .045f * accent)
    // Pivot at the base of the skull. Keep (2, 25) in head space pinned
    // to (4, -141) on the neck throughout the tilt.
    val nod = -.23f * turn - .13f * q.mid + .14f * reach + .09f * roll
    joint(HEAD, DANCE_BODY, 4f - 2 * cos(nod) + 25 * sin(nod), -141f - 2 * sin(nod) - 25 * cos(nod), nod)
    // The hair joint moves each lock along a shallow ellipse. The mesh
    // supplies the phase delay so no per-vertex trigonometry is needed.
    val ripple = 3.65f * t + .28f * roll
    val amplitude = 14f + 6f * echo.mid
    val hair = DANCE_HAIR * 6
    this[hair] = 4f * cos(ripple)
    this[hair + 1] = 4f * sin(ripple)
    this[hair + 2] = 0f
    this[hair + 3] = amplitude * sin(ripple)
    this[hair + 4] = -amplitude * cos(ripple)
    this[hair + 5] = -30f * sin(cycle - 1.15f) - 12f * echo.mid
    silkPose(t, cycle, echo.mid)
    // The hem trails the hips and rises at either end of its swing.
    val sweep = sin(cycle - 1.18f)
    joint(HEM, STILL, 24f * sweep, -7f - 15f * sweep * sweep - 10f * echo.low, -.16f * sweep)
    joint(LEFT, DANCE_BODY, SHOULDER_X.toFloat(), SHOULDER_Y.toFloat(), -2.76f + .36f * turn - .28f * reach)
    joint(LEFT + 1, LEFT, 87f, 0f, 1.03f + .33f * roll + .18f * q.mid + .28f * reach)
    joint(LEFT + 2, LEFT + 1, 77f, 0f, .53f + .56f * sin(cycle - 1.32f) + .24f * lift + .12f * q.high, HAND_SCALE)
    joint(RIGHT, DANCE_BODY, 34f, -100f, .32f + .51f * sway - .18f * q.mid + .35f * reach)
    joint(RIGHT + 1, RIGHT, 90f, 0f, -.73f - .5f * cos(cycle - .48f) + .33f * sin(t * 2.93f))
    joint(RIGHT + 2, RIGHT + 1, 77f, 0f, -.42f + .65f * sin(cycle - 1.55f) - .29f * lift - .15f * q.high, HAND_SCALE)
    // Let the fingers finish each gesture slightly after the wrists.
    joint(LEFT_FINGERS, LEFT + 2, KNUCKLE, 0f, -.11f + .24f * sin(cycle - 1.93f) + .08f * breath)
    joint(RIGHT_FINGERS, RIGHT + 2, KNUCKLE, 0f, .14f - .26f * sin(cycle - 2.18f) - .07f * breath)
    joint(HALO, STILL, 0f, -37f, t * .17f)
    joint(WAVE, STILL, 0f, 22f * sin(t * 2f) + 44f * q.mid, .09f * sway)
    joint(JEWEL, HEAD, -15f, 11f, .34f * lift)
    joint(BEAT, STILL, 0f, -37f, 0f, 1f + .075f * q.low)
    // Rock the unloaded foot around its ball while the other heel settles.
    // The shin follows its moving ankle but counter-rotates toward the knee.
    val transfer = sin(cycle + .24f)
    val rise = .82f + .22f * pulse
    val left = transfer.coerceAtLeast(0f)
    val right = (-transfer).coerceAtLeast(0f)
    footPose(DanceFoot.LEFT, rise * left * left, .12f + .16f * sway)
    footPose(DanceFoot.RIGHT, rise * right * right, -.22f + .15f * sway)
    for (i in 0..2) {
        val strength = when (i) {
            0 -> q.low
            1 -> q.mid
            else -> q.high
        }
        joint(SPOKE + i, HALO, 0f, 0f, 0f, 1f + strength * (.07f + .05f * sin(t * 4f + i)))
    }
}

// Sample one travelling wave and its derivative. The shoulder carries the
// seam, while the tail can trail it without amplifying every torso rotation.
private fun FloatArray.silkPose(
    t: Float,
    cycle: Float,
    mid: Float,
) {
    val body = DANCE_BODY * 6
    val seamY = SHOULDER_Y - 14f
    val x = this[body] * SHOULDER_X + this[body + 1] * seamY + this[body + 2]
    val y = this[body + 3] * SHOULDER_X + this[body + 4] * seamY + this[body + 5]
    val span = SILK_SPAN + .54f * (x - SHOULDER_X)
    val drop = 167f + 21f * sin(cycle - .65f)
    val amplitude = 33f + 4f * mid + 4f * sin(1.72f * t)
    val frequency = 10.55f + .78f * sin(1.26f * t)
    for (i in silkJoints.indices) {
        val u = i.toFloat() / silkJoints.lastIndex
        val v = 1f - u
        val phase = 4.1f * t - frequency * u
        val wave = sin(phase)
        val envelope = 1f - v * v * v
        val height = drop * (1f - v * v) + amplitude * envelope * wave
        val slope = (2 * drop * v + amplitude * (3 * v * v * wave - frequency * envelope * cos(phase))) / span
        val width = .34f + .61f * (1f - v * v * v * v) + .12f * envelope * cos(phase - .7f)
        // Local -X follows the flow. Limit crosswise shear on steep
        // slopes so the inside gold border never folds back on itself.
        val k = silkJoints[i] * 6
        this[k] = span / SILK_SPAN
        this[k + 1] = .24f * slope * width
        this[k + 2] = x - span * u
        this[k + 3] = -slope * this[k]
        this[k + 4] = width
        this[k + 5] = y + height
    }
}

// The artwork is cut from strips. Each endpoint can be attached to a different
// joint, letting cloth and hair trail the figure without rebuilding geometry.
internal class DanceMesh(
    val size: MeshSize,
    reduced: Boolean,
) : SceneMesh(size, reduced) {
    private fun put(
        color: Int,
        joint: Int,
        px: Float,
        py: Float,
        end: Int = joint,
        weight: Float = 0f,
        endX: Float = px,
        endY: Float = py,
    ) {
        vertex(joint, end.toFloat(), weight, color.toFloat(), px, py, endX, endY)
    }

    private fun oval(
        j: Int,
        color: Int,
        cx: Int,
        cy: Int,
        rx: Int,
        ry: Int = rx,
    ) {
        strip(
            (sqrt(maxOf(rx, ry).toFloat()) * if (reduced) 2.1f else 3.2f).toInt().coerceAtLeast(5),
        ) { u, e ->
            val a = u * PI.toFloat()
            put(color, j, cx + rx * cos(a), cy + ry * e * sin(a))
        }
    }

    private fun arc(
        j: Int,
        color: Int,
        cx: Int,
        cy: Int,
        r: Float,
        w: Float,
        a: Float = 0f,
        length: Float = 6.2831855f,
    ) {
        strip(ceil(length * sqrt(r.coerceAtLeast(1f)) * if (reduced) .69f else 1.1f).toInt().coerceIn(2, 120)) { u, e ->
            val angle = a + u * length
            val radius = r + e * w * .5f
            put(color, j, cx + radius * cos(angle), cy + radius * sin(angle))
        }
    }

    private fun polygon(
        j: Int,
        color: Int,
        vararg xy: Int,
    ) {
        strip(xy.size / 2 - 2) { u, e ->
            val i = if (e < 0) 0 else 2 * (1 + (u * (xy.size / 2 - 2) + .5f).toInt())
            put(color, j, xy[i].toFloat(), xy[i + 1].toFloat())
        }
    }

    // Cubic spine with a varying half-width, suitable for a tapered lock,
    // limb or long fold. A fixed normal keeps parallel borders registered.
    private fun ribbon(
        j: Int,
        color: Int,
        nx: Float,
        ny: Float,
        vararg p: Int,
        end: Int = j,
    ) {
        strip(if (abs(p[0] - p[9]) + abs(p[1] - p[10]) > 110) count(40, 26) else count(14, 9)) { u, e ->
            val v = 1f - u

            fun at(k: Int) = v * v * v * p[k] + 3 * v * v * u * p[k + 3] + 3 * v * u * u * p[k + 6] + u * u * u * p[k + 9]
            val r = at(2) * e
            val weight = u * u * (3 - 2 * u)
            val x = at(0) + nx * r
            val y = at(1) + ny * r
            if (end == DANCE_HAIR) {
                // Shorter locks crest earlier. Keep both edges in phase.
                val delay = u * (8.6f + .013f * (p[9] + 322))
                put(color, j, x, y, DANCE_HAIR, weight, cos(delay), sin(delay))
            } else {
                put(color, j, x, y, end, weight)
            }
        }
    }

    private fun stage() {
        // Clip each sloping stripe against the viewport before tessellating.
        // Include the full range of WAVE translation and rotation.
        val span = x + .1f * y + 10f
        val limit = y + .1f * span + 130f
        val slope = .14f
        val n = ceil((limit + slope * span + 32f) / 53f).toInt()
        for (i in -n..n) {
            val h = i * 53
            for (k in 0..count(3, 1)) {
                val level = h + if (k == 0) 0 else 17 + k * 5
                // Narrower white ribbons leave dark gaps across the center.
                val width = when {
                    k != 0 -> 1
                    i in -2..1 -> 11
                    else -> 19
                }
                val col = when {
                    i < -2 -> when (k) {
                        0 -> if (i % 2 == 0) AMBER else MARIGOLD
                        1 -> SAFFRON
                        2 -> GOLD
                        else -> AMBER
                    }

                    i > 1 -> when (k) {
                        0 -> if (i % 2 == 0) FOREST else LEAF
                        1 -> JADE
                        2 -> LEAF
                        else -> FOREST
                    }

                    k == 0 -> PEARL

                    k == 1 -> CREAM

                    else -> INDIGO
                }
                val left = maxOf(-span, (level - limit) / slope)
                val right = minOf(span, (level + limit) / slope)
                if (right <= left) continue
                val steps = ceil((right - left) / count(18, 26)).toInt()
                // A whole segment stays hidden if both ends remain inside
                // the opaque record, including the peak translation of WAVE.
                var start = 0
                var lastHidden = false

                fun stripe(last: Int) {
                    if (last <= start) return
                    strip(last - start) { u, e ->
                        val px = left + (right - left) * (start + (last - start) * u) / steps
                        val py = level - slope * px + 34f * sin(px * .014f + i * .4f) + e * width
                        put(col, STILL, px, py, WAVE, .5f + .48f * cos(px * .016f + i * .7f))
                    }
                }
                for (step in 0..steps) {
                    val px = left + (right - left) * step / steps
                    val py = level - slope * px + 34f * sin(px * .014f + i * .4f)
                    val weight = .5f + .48f * cos(px * .016f + i * .7f)
                    // Rotation preserves radius. Bound distance to (0,-37)
                    // before and after the weighted vertical displacement.
                    val bound = abs(py + 37 + 22 * weight) + width + 44 * weight
                    val hidden = px * px + bound * bound < 235f * 235f
                    if (lastHidden && hidden) {
                        stripe(step - 1)
                        start = step
                    }
                    lastHidden = hidden
                }
                stripe(steps)
            }
        }
        for (sign in listOf(-1, 1)) {
            for (i in 0 until minOf(x.toInt() / 87, 16)) {
                val cx = sign * (x.toInt() - i * 87)
                val cy = sign * (y.toInt() + 25 - i * 8)
                val r = 94 - i * 6
                oval(STILL, BLACK, cx, cy, r + 4)
                val light = i % 2 == 0
                if (light) oval(STILL, if (sign < 0) AMBER else FOREST, cx, cy, r)
                // Clip the engraved arcs to the visible portion of each disc.
                for (k in 1..count(8, 5)) {
                    val radius = r - k * 8f
                    if (radius > abs(cy) - y && radius > 0f) {
                        val half = acos(((abs(cy) - y - 1) / radius).coerceIn(-1f, 1f))
                        val groove = if (!light) {
                            INK
                        } else if (sign < 0) {
                            SAFFRON
                        } else {
                            JADE
                        }
                        arc(STILL, groove, cx, cy, radius, 1.3f, -sign * PI.toFloat() / 2 - half, 2 * half)
                    }
                }
            }
        }
        chakra()
    }

    private fun chakra() {
        // The outer ring breathes with the bass. Each of the 24 tapered
        // spokes carries a small meter driven by one of the three bands.
        arc(BEAT, BLACK, 0, 0, 211f, 62f)
        arc(BEAT, COBALT, 0, 0, 237f, 6f)
        arc(BEAT, AZURE, 0, 0, 240f, 1.4f)
        oval(STILL, INDIGO, 0, -37, 201)
        arc(STILL, COBALT, 0, -37, 196f, 12f)
        arc(STILL, AZURE, 0, -37, 190f, 1.6f)
        val step = PI.toFloat() / 12
        repeat(24) { i ->
            val a = i * step
            val c = cos(a)
            val s = sin(a)
            strip(3) { u, e ->
                val r = 33 + 158 * u
                val d = e * when {
                    u == 0f -> 3f
                    u < .5f -> 9f
                    u < 1f -> 4f
                    else -> 1f
                }
                put(COBALT, HALO, c * r - s * d, s * r + c * d)
            }
            val between = a + step * .5f
            oval(HALO, COBALT, (190 * cos(between)).roundToInt(), (190 * sin(between)).roundToInt(), 8)
            for (tick in -1..1) {
                val angle = a + tick * step / 3
                val dx = cos(angle)
                val dy = sin(angle)
                strip(1) { u, e ->
                    val r = 206 + u * (if (tick == 0) 29 else 12)
                    val d = e * if (tick == 0) 2.8f else 1.2f
                    put(if (tick == 0) AZURE else COBALT, HALO, dx * r - dy * d, dy * r + dx * d, SPOKE + i % 3, u)
                }
            }
        }
        oval(STILL, COBALT, 0, -37, 39)
        arc(STILL, AZURE, 0, -37, 39f, 2f)
    }

    private fun hair() {
        // Draw the back of the head behind the neck, including the hair
        // that extends below the jaw when she looks up.
        oval(HEAD, BLACK, -5, -5, 45, 46)
        oval(HEAD, BLACK, -36, -21, 22, 23)
        for (i in 0..5) {
            val y = i * 11
            ribbon(HEAD, BLACK, .4f, 1f, -10, -12, 22, -110, -60 + y, 58, -86, 190 - y, 40, -322 + i * 17, 82 - y, 0, end = DANCE_HAIR)
        }
        for (i in 0..8) {
            val y = i * 9
            ribbon(
                HEAD,
                if (i == 1 || i == 6) WINE else INK,
                .5f,
                1f,
                -21,
                -24 + y / 3,
                0,
                -97,
                -53 + y,
                2,
                -97,
                185 - y,
                1,
                -305 + i * 16,
                82 - y,
                0,
                end = DANCE_HAIR,
            )
        }
    }

    // Both sides of the sash meet along the sleeve cap. Keep the seam in
    // torso space so raising the arm rotates the sleeve beneath the silk.
    private fun shoulder(side: Float): MeshPoint {
        val dx = 18f * side
        val radius = SHOULDER_RADIUS + 1f
        return MeshPoint(SHOULDER_X + dx, SHOULDER_Y - sqrt(radius * radius - dx * dx))
    }

    private fun pallu() {
        fun fold(
            color: Int,
            h: Int,
            w: Int,
        ) {
            // Cubic Hermite interpolation expressed as two weighted local
            // points. All the folds share these samples, including the trim.
            strip(silkJoints.lastIndex * count(6, 4)) { u, e ->
                val section = u * silkJoints.lastIndex
                val i = section.toInt().coerceAtMost(silkJoints.lastIndex - 1)
                val t = section - i
                val step = SILK_SPAN / silkJoints.lastIndex
                val a = -step * t / (1 + 2 * t)
                val b = step * (1 - t) / (3 - 2 * t)
                put(color, silkJoints[i], a, h + w * e, silkJoints[i + 1], t * t * (3 - 2 * t), b)
            }
        }
        for (i in -4..4) {
            val py = i * 11
            val tip = -24 + i * i / 3
            ribbon(VEIL, GOLD, 0f, 1f, 3, py, 1, -10, py, 1, -13, py - 6, 1, tip, py - 6, 1)
            oval(VEIL, CREAM, tip, py - 6, 2)
        }
        fold(PLUM, 0, 49)
        fold(VIOLET, -9, 35)
        fold(SILK, -27, 13)
        fold(LILAC, -31, 2)
        fold(PLUM, 4, 4)
        for (i in listOf(-43, 38)) {
            fold(GOLD, i, 4)
            fold(CREAM, i - 5, 1)
        }
    }

    private fun arm(j: Int) {
        val elbow = if (j == LEFT) 87 else 90
        oval(j, SKIN, 0, 0, 17)
        ribbon(j, SKIN, 0f, 1f, 0, 0, 16, 32, 0, 17, 64, 1, 10, elbow, 0, 10)
        oval(j, SKIN, elbow, 0, 10)
        ribbon(j + 1, SKIN, 0f, 1f, 0, 0, 10, 23, 0, 14, 54, 0, 6, 79, 0, 6)
        ribbon(j + 1, LIGHT, 0f, 1f, 0, -7, 0, 32, -10, 2, 51, -6, 1, 77, -5, 0)
        oval(j, VIOLET, 0, 0, SHOULDER_RADIUS)
        ribbon(j, VIOLET, 0f, 1f, 0, 0, 20, 11, 0, 20, 21, 0, 18, 36, 0, 16)
        for (k in listOf(27, 32, 36)) oval(j, GOLD, k, 0, if (k == 32) 2 else 1, 17)
        for (k in 0..5) oval(j + 1, if (k % 3 == 0) RED else GOLD, 55 + k * 4, 0, 2, 11 - k / 2)
        hand(j + 2, j == LEFT)
    }

    private fun hand(
        wrist: Int,
        left: Boolean,
    ) {
        val fingers = if (left) LEFT_FINGERS else RIGHT_FINGERS
        val mirror = if (left) 1 else -1
        val side = mirror.toFloat()
        // A continuous palm from the cuff to the staggered knuckles.
        oval(wrist, SKIN, 0, 0, 5)
        ribbon(wrist, SKIN, 0f, side, -2, 0, 5, 5, 0, 6, 10, 0, 10, 17, 0, 7)
        oval(wrist, SKIN, 13, 0, 6, 7)
        oval(wrist, RUBY, 10, 0, 2)

        // Curve each digit through the proximal and distal joints, with
        // less flex at the index than at the ring and little fingers.
        fun digit(
            base: Float,
            length: Float,
            spread: Float,
            curl: Float,
            flex: Float,
        ) {
            strip(count(11, 7)) { u, edge ->
                val angle = u * PI.toFloat() * .5f
                val f = sin(angle)
                val x = 14f + length * f
                val center = base + spread * f + curl * f * f * f
                val radius = (2.14f - .92f * f) * minOf(1f, 3.5f * cos(angle).coerceAtLeast(0f))
                val y = side * (center + radius * edge)
                val bend = (f * 1.6f).coerceAtMost(1f)
                put(SKIN, wrist, x, y, fingers, flex * bend * bend * (3 - 2 * bend), x - KNUCKLE)
            }
        }
        digit(-5.4f, 13f, -6.6f, 2.7f, .96f)
        digit(-2f, 17.5f, -4.7f, 1.8f, .76f)
        digit(1.6f, 20f, -.7f, -1.4f, .54f)
        digit(5f, 18.5f, if (left) 4f else 5.5f, if (left) -3.2f else -2.5f, .34f)

        // The thumb branches from the heel of the palm on opposite sides.
        val tip = mirror * if (left) 12 else 15
        ribbon(wrist, SKIN, -.5f, side, 3, 3 * mirror, 3, 10, 7 * mirror, 4, 10, tip, 2, 19, tip, 2)
        oval(wrist, SKIN, 19, tip, 2)
    }

    // Shared seam in hip space for the pleats, waistband and tucked sash.
    private fun waist(x: Float) = 6f - 11f * (x / 46f) * (x / 46f) - .04f * x

    private fun foot(foot: DanceFoot) {
        val joint = foot.joint
        val shin = joint + 1
        val toe = foot.toe.toFloat()
        ribbon(shin, SKIN, 1f, 0f, 0, -105, 17, 0, -66, 20, 0, -34, 8, 0, -5, 8)

        // One continuous silhouette from the ankle through the heel and arch.
        // Each row pairs the sole with the instep. The ball progressively
        // bends away from the rotating arch to keep the toes flat.
        strip(1) { u, e ->
            if (u == 0f) {
                put(SKIN, shin, 8 * e, -7f)
            } else if (e < 0f) {
                put(SKIN, joint, -38f, -12f)
            } else {
                put(SKIN, joint, -21f, -17f)
            }
        }
        strip(16) { u, e ->
            val v = 1 - u
            if (e < 0f) {
                val x = -38 - 3 * u * v * v + 7 * u * u
                put(SKIN, joint, x, -12 * v * v * v - 8 * u * v * v)
            } else {
                put(SKIN, joint, -21 + 9 * u, -17 + 7 * u - 2 * u * u)
            }
        }
        strip(22) { u, e ->
            val v = 1 - u
            val weight = u * u * u * u
            val x = if (e < 0f) -31 * v else -12 * v
            val y = if (e < 0f) -58 * u * u * v * v else -9 - 3 * v * v
            put(SKIN, joint, x, y, STILL, weight, toe + x, FLOOR + y)
        }
        strip(14) { u, e ->
            val arc = u * PI.toFloat() * .5f
            val y = if (e < 0f) -3 + 3 * cos(arc) else -3 - 6 * cos(arc)
            put(SKIN, STILL, toe + 14 * sin(arc), FLOOR + y)
        }
        // A fine curved band of alta follows the toes.
        strip(10) { u, e ->
            val a = u * 1.9f
            put(RUBY, STILL, toe + (12.8f + 1.2f * e) * sin(a), FLOOR - 3 + (2.4f + .6f * e) * cos(a))
        }
        ribbon(shin, RUBY, 0f, 1f, -10, -14, 2, -4, -10, 2, 4, -10, 2, 10, -14, 2)
        for (i in -2..2) oval(shin, GOLD, 4 * i, -8 - i * i, 2, 3)
    }

    private fun skirt() {
        DanceFoot.entries.forEach { foot(it) }

        // Fit the upper folds to the hips. Only the lower pleats swing
        // independently, blending into the moving hem below the hip line.
        val rows = floatArrayOf(0f, .05f, .1f, .15f, .2f, .26f, .34f, .44f, .56f, .7f, .86f, .96f, 1f)

        fun pleat(
            color: Int,
            f: Float,
            v: Float,
        ) {
            val hip = (1 - v / .2f).coerceAtLeast(0f)
            val flare = ((v - .2f) / .8f).coerceAtLeast(0f)
            val swing = flare * flare * (2 - flare)
            val width = 63 - 17 * hip * hip + 113 * swing
            val side = 2 * f - 1
            val top = waist(46f * side)
            val bottom = 223 - 36 * side - 56 * side * side
            put(color, HIP, width * side + 5 * swing, top + v * (bottom - top), HEM, swing)
        }

        fun panel(
            color: Int,
            left: Float,
            right: Float,
            from: Float = 0f,
            to: Float = 1f,
        ) {
            val steps = (count(34, 20) * (right - left)).toInt().coerceAtLeast(2)
            // Long narrow pleats only need their two boundary curves.
            if (steps == 2 && from == 0f && to >= .86f) {
                strip(rows.lastIndex) { u, e ->
                    val v = minOf(to, rows[(u * rows.lastIndex).roundToInt()])
                    pleat(color, if (e < 0) left else right, v)
                }
                return
            }
            for (i in 1..rows.lastIndex) {
                val start = maxOf(from, rows[i - 1])
                val finish = minOf(to, rows[i])
                if (finish <= start) continue
                strip(steps) { u, e ->
                    val f = left + (right - left) * u
                    val v = if (e < 0) start else finish
                    pleat(color, f, v)
                }
            }
        }
        panel(PLUM, 0f, 1f)
        for (i in 0..10) {
            val a = i / 11f
            panel(if (i % 3 == 0) SILK else VIOLET, a, a + .069f)
            panel(if (i % 2 == 0) LILAC else SILK, a, a + .009f)
        }
        panel(PLUM, 0f, 1f, .86f, .99f)
        panel(GOLD, 0f, 1f, .87f, .89f)
        panel(GOLD, 0f, 1f, .96f, 1f)
        panel(CREAM, 0f, 1f, .982f, .99f)
        for (i in 0..28) panel(GOLD, i / 29f, i / 29f + .014f, .91f, .943f)

        fun stripe(
            color: Int,
            halfWidth: Float,
            from: Float,
            to: Float,
        ) {
            panel(color, PLEAT_CENTER - halfWidth, PLEAT_CENTER + halfWidth, from, to)
        }
        stripe(PLUM, .055f, 0f, .867f)
        stripe(GOLD, .045f, 0f, .87f)
        stripe(PLUM, .0325f, 0f, .87f)
        for (i in 1..8) {
            val v = i / 10f
            stripe(SILK, .0225f, v - .024f, v + .024f)
            stripe(CREAM, .0075f, v - .012f, v + .012f)
        }
    }

    private fun torso() {
        // The midriff begins inside the blouse and ends under the belt.
        // The blouse itself follows the rib cage throughout each turn.
        strip(18) { u, e ->
            val v = 1f - u
            val radius = 34 * v * v + 53 * v * u + 46 * u * u
            val px = 3 * v + e * radius
            put(SKIN, DANCE_BODY, px, -63 * v + (waist(px) + 3) * u, HIP, u * u * (3 - 2 * u))
        }
        ribbon(DANCE_BODY, PLUM, 1f, 0f, 0, -104, 39, 6, -87, 55, 13, -66, 52, 3, -49, 34)
        ribbon(DANCE_BODY, VIOLET, 1f, 0f, 23, -99, 9, 38, -88, 24, 49, -69, 13, 29, -55, 2)
        ribbon(DANCE_BODY, GOLD, 0f, 1f, -31, -52, 2, -9, -48, 2, 17, -47, 2, 38, -53, 2)
        oval(DANCE_BODY, PLUM, 0, -99, 39, 17)
        ribbon(DANCE_BODY, SKIN, 1f, 0f, 4, -145, 14, 3, -132, 13, 5, -114, 12, 3, -105, 26)
        oval(DANCE_BODY, SKIN, 3, -106, 25, 13)
        arc(DANCE_BODY, GOLD, 3, -115, 28f, 4f, .1f, 2.9f)
        oval(DANCE_BODY, GOLD, 4, -86, 6, 8)
        oval(DANCE_BODY, RUBY, 4, -86, 3, 4)

        fun drape(
            col: Int,
            dx: Int,
            r: Int,
        ) {
            // Subdivide across the cloth as well as down it so the top
            // edge and its colored folds follow the same rounded contour.
            val sections = (r + 3) / 4
            repeat(sections) { i ->
                strip(count(20, 12)) { u, e ->
                    val v = 1f - u
                    val offset = dx + r * ((2 * i + 1 + e) / sections - 1)
                    val seam = shoulder(offset / 22f)
                    val tuck = 23f + offset * .82f
                    val slope = .26f * offset
                    val x = v * v * v * seam.x + 3 * v * u * (v * (-23 + offset) + u * (27 + offset)) + u * u * u * tuck
                    val y = v * v * v * seam.y + 3 * v * u * (v * (-48 - slope) + u * (-71 - slope)) + u * u * u * waist(tuck)
                    val blend = ((u - .5f) * 2).coerceAtLeast(0f)
                    put(col, DANCE_BODY, x, y, HIP, blend * blend * (3 - 2 * blend))
                }
            }
        }
        drape(VIOLET, 0, 22)
        drape(SILK, 9, 8)
        drape(PLUM, -7, 4)
        drape(GOLD, 18, 3)
        drape(CREAM, 13, 1)
        drape(GOLD, -17, 2)

        fun belt(
            color: Int,
            radius: Float,
        ) {
            strip(26) { u, e ->
                val x = (2 * u - 1) * (46f + e * radius * .36f)
                put(color, HIP, x, waist(x) + e * radius)
            }
        }
        belt(PLUM, 9f)
        belt(GOLD, 4f)
        val pinX = 46f * (2 * PLEAT_CENTER - 1)
        val pinY = waist(pinX).roundToInt()
        oval(HIP, GOLD, pinX.roundToInt(), pinY, 10)
        oval(HIP, RUBY, pinX.roundToInt(), pinY, 6)
    }

    private fun face() {
        oval(HEAD, SKIN, 8, -4, 33, 39)
        polygon(HEAD, SKIN, -11, 19, 39, -13, 38, 20, 30, 35, 23, 36, 6, 32)
        polygon(HEAD, SKIN, 35, -10, 47, 6, 37, 9)
        polygon(HEAD, LIGHT, 39, -6, 47, 6, 43, 5)
        polygon(HEAD, SHADE, -18, 0, 20, 34, 9, 34, -18, 26)
        oval(HEAD, SKIN, -16, 5, 8, 11)
        oval(HEAD, SHADE, -16, 6, 4, 6)
        // Swept hairline, part and maang tikka.
        ribbon(HEAD, BLACK, 0f, 1f, -40, -3, 22, -8, 1, 18, 12, -31, 8, 22, -40, 3)
        ribbon(HEAD, BLACK, 1f, 0f, 12, -39, 14, 29, -42, 7, 38, -30, 4, 41, -13, 1)
        ribbon(HEAD, BLACK, 1f, 0f, 0, -41, 35, -22, -41, 20, -26, -4, 14, -24, 19, 4)
        ribbon(HEAD, INK, 0f, 1f, -44, -18, 1, -22, -35, 3, -4, -23, 2, 11, -44, 0)
        ribbon(HEAD, GOLD, 1f, 0f, 6, -51, 1, 14, -47, 1, 16, -42, 1, 24, -30, 1)
        oval(HEAD, GOLD, 24, -30, 5, 7)
        oval(HEAD, RUBY, 24, -30, 3, 4)
        // Closed eye with a long lash, brow, lip and nose stud.
        ribbon(HEAD, BLACK, 0f, 1f, 5, -11, 0, 13, -17, 2, 25, -17, 2, 29, -11, 1)
        ribbon(HEAD, BLACK, 0f, 1f, 4, -6, 0, 16, 0, 3, 20, 0, 2, 29, -5, 0)
        polygon(HEAD, BLACK, 17, -2, 7, -3, 4, -8)
        oval(HEAD, CREAM, 39, 6, 2)
        polygon(HEAD, RUBY, 25, 15, 35, 14, 41, 16, 36, 20, 31, 19)
        ribbon(HEAD, BLACK, 0f, 1f, 26, 15, 0, 31, 17, 1, 36, 17, 1, 40, 16, 0)
        oval(JEWEL, GOLD, 0, 0, 6)
        oval(JEWEL, RUBY, 0, 0, 3)
        oval(JEWEL, GOLD, 0, 14, 2, 10)
        oval(JEWEL, GOLD, 0, 21, 10, 8)
        oval(JEWEL, SAFFRON, 0, 24, 11, 3)
        for (i in -2..2) oval(JEWEL, CREAM, i * 5, 28, 2, 3)
        for (i in 0..6) {
            val a = i * .37f + 2.5f
            val px = (-33 + 19 * cos(a)).toInt()
            val py = (-24 + 21 * sin(a)).toInt()
            oval(HEAD, CREAM, px, py, 6)
            oval(HEAD, SAFFRON, px, py, 2)
        }
    }

    init {
        stage()
        oval(STILL, BLACK, 0, FLOOR, 182, 13)
        oval(STILL, GOLD, 0, FLOOR, 119, 2)
        hair()
        pallu()
        arm(LEFT)
        skirt()
        arm(RIGHT)
        torso()
        face()
    }
}
