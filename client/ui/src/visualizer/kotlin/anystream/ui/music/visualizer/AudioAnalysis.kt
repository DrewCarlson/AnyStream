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
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

internal data class Sound(
    val low: Float,
    val mid: Float,
    val high: Float,
)

internal const val FRAMES_PER_SECOND = 60
internal val silence = Sound(0f, 0f, 0f)

internal fun Sound.mix(
    other: Sound,
    f: Float,
) = Sound(
    low + (other.low - low) * f,
    mid + (other.mid - mid) * f,
    high + (other.high - high) * f,
)

internal val Sound.speed get() = .075f + .66f * low + .65f * mid + .48f * high

// Two Butterworth sections in series keep a kick from lighting the treble accents.
private class Crossover(
    rate: Int,
    cut: Int,
    highPass: Boolean,
) {
    private val k = tan(PI * cut / rate)
    private val norm = 1 / (1 + sqrt(2.0) * k + k * k)
    private val b0 = (if (highPass) norm else k * k * norm).toFloat()
    private val b1 = if (highPass) -2 * b0 else 2 * b0
    private val a1 = (2 * (k * k - 1) * norm).toFloat()
    private val a2 = ((1 - sqrt(2.0) * k + k * k) * norm).toFloat()
    private val z = FloatArray(4)

    fun filter(input: Float): Float {
        var x = input
        for (i in 0..2 step 2) {
            val y = b0 * x + z[i]
            z[i] = b1 * x - a1 * y + z[i + 1]
            z[i + 1] = b0 * x - a2 * y
            x = y
        }
        return x
    }
}

private class Envelope(
    val gain: Float,
    attack: Float,
    release: Float,
) {
    private val rise = 1 - exp(-1 / (FRAMES_PER_SECOND * attack))
    private val fall = 1 - exp(-1 / (FRAMES_PER_SECOND * release))
    private var reference = .04f
    private var value = 0f

    fun apply(rms: Float): Float {
        reference += (rms - reference) * (if (rms > reference) .045f else .006f)
        val target = tanh(rms * gain / (1 + reference * gain * .89f))
        value += (target - value) * (if (target > value) rise else fall)
        return value
    }
}

internal class Analyzer(
    val rate: Int,
) {
    private val bass = Crossover(rate, 165, false)
    private val body = Crossover(rate, 165, true)
    private val presence = Crossover(rate, minOf(3000, rate / 3), false)
    private val air = Crossover(rate, minOf(3000, rate / 3), true)
    private val low = Envelope(12f, .026f, .132f)
    private val mid = Envelope(21f, .032f, .112f)
    private val high = Envelope(35f, .014f, .083f)
    private val count = rate / FRAMES_PER_SECOND
    private var samples = 0
    private var a = 0f
    private var b = 0f
    private var c = 0f

    /** Accept arbitrary decoder buffer sizes without losing partial windows. */
    fun push(sample: Float): Sound? {
        val l = bass.filter(sample)
        val m = presence.filter(body.filter(sample))
        val h = air.filter(sample)
        a += l * l
        b += m * m
        c += h * h
        if (++samples < count) return null
        val sound = Sound(low.apply(sqrt(a / count)), mid.apply(sqrt(b / count)), high.apply(sqrt(c / count)))
        samples = 0
        a = 0f
        b = 0f
        c = 0f
        return sound
    }
}

/** Polled on the UI thread while a playing visualizer is visible. */
internal interface AudioFeed {
    fun poll(emit: (Sound) -> Unit)

    fun stop()
}
