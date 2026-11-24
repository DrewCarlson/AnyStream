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
package anystream.service.stream.markers

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

internal const val TEST_SAMPLE_RATE = 22_050

private fun seconds(count: Double) = (count * TEST_SAMPLE_RATE).toInt()

/** Chords, a melody and drums, another [seed] is another song. */
internal fun createMusic(
    seed: Int,
    length: Double,
): FloatArray {
    val random = Random(seed)
    val samples = FloatArray(seconds(length))

    fun addNote(
        start: Int,
        note: Int,
        duration: Double,
        volume: Double,
    ) {
        val frequency = 110 * 2.0.pow(note / 12.0)
        for (i in 0 until minOf(seconds(duration), samples.size - start)) {
            val time = i.toDouble() / TEST_SAMPLE_RATE
            val tone = (1..5).sumOf { sin(2 * PI * frequency * it * time) / it }
            samples[start + i] += (volume * exp(-2 * time / duration) * tone).toFloat()
        }
    }
    for (beat in 0 until (length * 2).toInt()) {
        val start = seconds(beat / 2.0)
        if (beat % 4 == 0) {
            val root = random.nextInt(12)
            listOf(0, 4, 7).forEach { addNote(start, root + it, duration = 2.0, volume = 0.08) }
        }
        addNote(start, note = 12 + random.nextInt(24), duration = 0.25 * random.nextInt(1, 4), volume = 0.15)
        for (i in 0 until minOf(seconds(0.05), samples.size - start)) {
            samples[start + i] += (random.nextDouble(-0.2, 0.2) * exp(-i / 200.0)).toFloat()
        }
    }
    return samples
}

/** Noise in the rhythm of syllables and sentences, as nobody speaks here. */
internal fun createSpeech(
    seed: Int,
    length: Double,
): FloatArray {
    val random = Random(seed)
    val samples = FloatArray(seconds(length))
    var position = 0
    while (position < samples.size) {
        val syllable = seconds(random.nextDouble(0.08, 0.3))
        val formants = List(3) { random.nextDouble(200.0, 3500.0) }
        val isPause = random.nextInt(8) == 0
        for (i in 0 until minOf(syllable, samples.size - position)) {
            val envelope = if (isPause) 0.0 else sin(PI * i / syllable)
            val time = i.toDouble() / TEST_SAMPLE_RATE
            val voice = formants.sumOf { sin(2 * PI * it * time) } * random.nextDouble(0.5, 1.0)
            samples[position + i] = (0.12 * envelope * voice + random.nextDouble(-0.01, 0.01)).toFloat()
        }
        position += syllable
    }
    return samples
}

internal fun createSilence(length: Double) = FloatArray(seconds(length))

/** Write [audio] to [file] with the [options] of ffmpeg. */
internal fun encodeAudio(
    ffmpeg: Path,
    file: Path,
    audio: List<FloatArray>,
    options: String,
    inputOptions: String = "",
): Path {
    val command = listOf("$ffmpeg", "-y", "-nostdin", "-loglevel", "error") +
        inputOptions.split(" ").filter { it.isNotEmpty() } +
        listOf("-f", "f32le", "-ar", "$TEST_SAMPLE_RATE", "-ac", "1", "-i", "pipe:0") + options.split(" ") + "$file"
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    process.outputStream.buffered().use { output ->
        audio.forEach { samples ->
            val bytes = ByteBuffer.allocate(samples.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            samples.forEach(bytes::putFloat)
            output.write(bytes.array())
        }
    }
    check(process.waitFor() == 0) { "ffmpeg failed to create $file" }
    return file
}
