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

internal const val DEFAULT_SCENE = 16
internal val titles = listOf(
    "Moon jellies",
    "Solar tide",
    "Paper cyclone",
    "Koi pond",
    "Slipstream",
    "Glass garden",
    "Murmuration",
    "Aftershocks",
    "Night train",
    "Pearl loom",
    "Blink reef",
    "Knot piano",
    "Phase change",
    "Echo chamber",
    "Event horizon",
    "Lumen wings",
    "AnyStream • On the Record",
    "Silk in Motion",
)

internal val palettes = listOf("Original", "Ember", "Glacier", "Orchid", "Acid", "Drift")
internal const val DRIFT_SECONDS = 18f

internal data class Blend(
    val from: Int,
    val to: Int,
    val amount: Float,
)

internal class Drift(
    private val random: kotlin.random.Random = kotlin.random.Random.Default,
) {
    private val bag = mutableListOf<Int>()
    private var from = 0
    private var to = 0
    private var elapsed = 0f

    init {
        reset(0)
    }

    private fun next(): Int {
        if (bag.isEmpty()) {
            bag.addAll(0 until palettes.lastIndex)
            bag.shuffle(random)
            if (bag.last() == from) bag.add(0, bag.removeAt(bag.lastIndex))
        }
        return bag.removeAt(bag.lastIndex)
    }

    fun reset(initial: Int) {
        bag.clear()
        from = initial
        elapsed = 0f
        to = next()
    }

    fun advance(seconds: Float) {
        elapsed += seconds.coerceAtLeast(0f)
        while (elapsed >= DRIFT_SECONDS) {
            elapsed -= DRIFT_SECONDS
            from = to
            to = next()
        }
    }

    val blend get() = Blend(from, to, ease(elapsed / DRIFT_SECONDS))
}

private val ramps = listOf(
    listOf(0x110611, 0x661731, 0xe7451a, 0xffa52c, 0xfffadd),
    listOf(0x020a21, 0x153599, 0x009ec6, 0x71f7dc, 0xf6faff),
    listOf(0x170d34, 0x512591, 0xe047b7, 0xff9eb0, 0xffeedf),
    listOf(0x091319, 0x0b604e, 0x75c932, 0xeefa4c, 0xffffef),
)

internal fun tint(
    rgb: Int,
    palette: Int,
): MeshColor {
    if (palette == 0) return meshRgb(rgb)
    val r = rgb shr 16 and 255
    val g = rgb shr 8 and 255
    val b = rgb and 255
    val value = (.28f * r + .46f * g + .15f * b + .11f * maxOf(r, g, b)) * 4 / 255
    val i = value.toInt().coerceIn(0, 3)
    val stops = ramps[palette - 1]
    return mixColor(tint(stops[i], 0), tint(stops[i + 1], 0), (value - i).coerceIn(0f, 1f))
}

internal fun smoothSound(
    a: Sound,
    c: Sound,
    d: Sound,
    e: Sound,
) = Sound(
    a.low * .45f + c.low * .30f + d.low * .17f + e.low * .08f,
    a.mid * .45f + c.mid * .30f + d.mid * .17f + e.mid * .08f,
    a.high * .888f + c.high * .112f,
)

internal fun noise(i: Int): Float {
    val x = (i * 16807 + 12345) * 1103515245
    return ((x xor (x ushr 13)) * 48271 ushr 8) / 16777216f
}

internal fun ease(v: Float): Float {
    val f = v.coerceIn(0f, 1f)
    return f * f * (3 - 2 * f)
}

internal val backgrounds =
    intArrayOf(
        0x021321,
        0xffedc6,
        0x111025,
        0x052a32,
        0x090620,
        0x10081e,
        0xffe6b4,
        0x051720,
        0x211638,
        0x081724,
        0x190b29,
        0x080921,
        0x080d27,
        0x090719,
        0x030514,
        0x050e18,
        0x14141c,
        0x190f20,
    )
