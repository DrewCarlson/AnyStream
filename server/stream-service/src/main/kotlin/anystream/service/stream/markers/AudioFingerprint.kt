/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.service.stream.markers

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal const val SAMPLE_RATE = 11025
private const val WINDOW = 4096
private const val HOP = 1024
private const val BANDS = 33
private const val LOWEST_FREQUENCY = 200.0
private const val HIGHEST_FREQUENCY = 3000.0

/** Of samples from -1 to 1, and compared with the loudness of everything. */
private const val SILENCE = 0.0003
private const val RELATIVE_SILENCE = 0.01

internal const val SILENT_FRAME = 0

/**
 * Describes how audio sounds, so that the same music is found again with another codec, volume or offset.
 * Every number stands for a moment: each bit tells whether the difference between two neighboring frequency
 * bands has grown or shrunk since the previous moment (Haitsma and Kalker, 2002). It is [SILENT_FRAME] for
 * silence.
 */
internal fun createFingerprint(audio: InputStream): IntArray {
    val fingerprint = mutableListOf<Int>()
    val loudness = mutableListOf<Double>()
    val samples = FloatArray(WINDOW)
    val bytes = ByteArray(HOP * Short.SIZE_BYTES)
    var previous = DoubleArray(BANDS)
    var hops = 0
    while (audio.readNBytes(bytes, 0, bytes.size) == bytes.size) {
        samples.copyInto(samples, 0, HOP)
        val hop = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until HOP) samples[WINDOW - HOP + i] = hop[i] / 32768f
        if (++hops * HOP < WINDOW) continue
        val energies = Spectrum.findEnergies(samples)
        var bits = 0
        for (band in 0 until BANDS - 1) {
            val change = energies[band] - energies[band + 1] - (previous[band] - previous[band + 1])
            if (change > 0) bits = bits or (1 shl band)
        }
        previous = energies
        fingerprint += if (bits == SILENT_FRAME) 1 else bits
        loudness += sqrt(samples.sumOf { (it * it).toDouble() } / WINDOW)
    }
    if (loudness.isEmpty()) return IntArray(0)
    val silence = maxOf(SILENCE, loudness.average() * RELATIVE_SILENCE)
    return IntArray(fingerprint.size) { if (loudness[it] < silence) SILENT_FRAME else fingerprint[it] }
}

/** The middle of what the number at [index] of a fingerprint describes. */
internal fun frameTime(index: Int): Duration = ((index * HOP + WINDOW / 2).toDouble() / SAMPLE_RATE).seconds

internal fun frameCount(duration: Duration): Int = (duration / 1.seconds * SAMPLE_RATE / HOP).roundToInt()

private object Spectrum {
    private val hann = FloatArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / WINDOW)).toFloat() }
    private val cosines = FloatArray(WINDOW / 2) { cos(2 * PI * it / WINDOW).toFloat() }
    private val sines = FloatArray(WINDOW / 2) { -sin(2 * PI * it / WINDOW).toFloat() }
    private val bits = Integer.numberOfTrailingZeros(WINDOW)

    /** The first bin of every band and the end of the last one, all of them sound equally wide. */
    private val edges = IntArray(BANDS + 1) {
        (LOWEST_FREQUENCY * (HIGHEST_FREQUENCY / LOWEST_FREQUENCY).pow(it.toDouble() / BANDS) * WINDOW / SAMPLE_RATE).roundToInt()
    }

    fun findEnergies(samples: FloatArray): DoubleArray {
        val real = FloatArray(WINDOW)
        val imaginary = FloatArray(WINDOW)
        for (i in 0 until WINDOW) real[Integer.reverse(i) ushr (Int.SIZE_BITS - bits)] = samples[i] * hann[i]
        transform(real, imaginary)
        return DoubleArray(BANDS) { band ->
            var energy = 0.0
            for (bin in edges[band] until edges[band + 1]) {
                energy += real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
            }
            energy
        }
    }

    /** A fast Fourier transform of samples in bit-reversed order. */
    private fun transform(
        real: FloatArray,
        imaginary: FloatArray,
    ) {
        var half = 1
        while (half < WINDOW) {
            val step = WINDOW / (2 * half)
            for (start in 0 until WINDOW step 2 * half) {
                for (i in 0 until half) {
                    val even = start + i
                    val odd = even + half
                    val c = cosines[i * step]
                    val s = sines[i * step]
                    val re = real[odd] * c - imaginary[odd] * s
                    val im = real[odd] * s + imaginary[odd] * c
                    real[odd] = real[even] - re
                    imaginary[odd] = imaginary[even] - im
                    real[even] += re
                    imaginary[even] += im
                }
            }
            half *= 2
        }
    }
}
