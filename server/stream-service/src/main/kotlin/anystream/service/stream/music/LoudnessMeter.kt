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
package anystream.service.stream.music

import anystream.models.TrackLoudness
import anystream.service.stream.INTERRUPTED_EXIT_CODES
import anystream.service.stream.isFFmpegAvailable
import anystream.service.stream.runInBackground
import java.io.IOException
import java.nio.file.Path
import kotlin.math.pow

/** What all tracks should have, in LUFS. The same as with ReplayGain 2. */
private const val TARGET_LOUDNESS = -18.0

/** R128 tags are made for -23 LUFS. */
private const val R128_OFFSET = 5.0

/** What ffmpeg reports for silence. */
private const val SILENCE = -70.0

/** Anything else is a broken tag, which can even be infinite. */
private val GAINS = -60.0..60.0
private val PEAKS = 0.0..100.0

private val NUMBER = Regex("""[+-]?(\d+(\.\d+)?|\.\d+)""")

private val INTEGRATED_LOUDNESS = Regex("""^\s*I:\s+(\S+) LUFS""")

private val TRUE_PEAK = Regex("""^\s*Peak:\s+(\S+) dBFS""")

/** The file can't be read, trying again doesn't help. */
class LoudnessException(
    message: String,
    /** From its tags. */
    val known: TrackLoudness,
) : Exception(message)

/** Finds out how loud a track has to be played, so that it is as loud as all others. */
class LoudnessMeter(
    private val ffmpeg: Path,
) {
    suspend fun isAvailable(): Boolean = isFFmpegAvailable(ffmpeg)

    /**
     * From the tags of the file, or by listening to it when they don't have it. Without any value when the file is
     * silent.
     *
     * @throws LoudnessException when the file can't be read.
     * @throws IOException when ffmpeg can't be started or was stopped.
     */
    suspend fun measure(file: Path): TrackLoudness {
        val tagged = findTaggedLoudness(readAudioTags(ffmpeg, file))
        if (tagged.trackGain != null) return tagged
        val heard = listen(file, tagged)
        return tagged.copy(trackGain = heard.trackGain, trackPeak = heard.trackPeak)
    }

    private suspend fun listen(
        file: Path,
        tagged: TrackLoudness,
    ): TrackLoudness {
        val command = listOf(
            ffmpeg.toString(),
            "-nostdin",
            "-hide_banner",
            "-nostats",
            "-i",
            file.toString(),
            "-map",
            "0:a:0",
            "-af",
            // Only the summary is logged, not every moment.
            "ebur128=peak=true:framelog=verbose",
            "-f",
            "null",
            "-",
        )
        val (exitCode, loudness) = runInBackground(command, errors = ProcessBuilder.Redirect.PIPE) { output ->
            output.bufferedReader().useLines(::parseLoudness)
        }
        if (exitCode in INTERRUPTED_EXIT_CODES) throw IOException("ffmpeg was stopped with $exitCode")
        if (exitCode != 0) throw LoudnessException("ffmpeg failed with exit code $exitCode", tagged)
        return loudness
    }
}

/** Reads the summary that ffmpeg writes at the end. */
internal fun parseLoudness(lines: Sequence<String>): TrackLoudness {
    var loudness: Double? = null
    var peak: Double? = null
    for (line in lines) {
        INTEGRATED_LOUDNESS.find(line)?.let { loudness = it.groupValues[1].toDoubleOrNull() }
        TRUE_PEAK.find(line)?.let { peak = it.groupValues[1].toDoubleOrNull() }
    }
    val audible = loudness?.takeIf { it > SILENCE } ?: return TrackLoudness()
    return TrackLoudness(trackGain = TARGET_LOUDNESS - audible, trackPeak = peak?.let { 10.0.pow(it / 20) })
}

/** @param tags by their names in lower case. */
internal fun findTaggedLoudness(tags: Map<String, String>): TrackLoudness {
    fun number(name: String): Double? = tags[name]?.let(NUMBER::find)?.value?.toDouble()

    fun gain(kind: String): Double? =
        number("replaygain_${kind}_gain")?.takeIf { it in GAINS }
            ?: number("r128_${kind}_gain")?.let { it / 256 + R128_OFFSET }?.takeIf { it in GAINS }

    fun peak(kind: String): Double? = number("replaygain_${kind}_peak")?.takeIf { it in PEAKS }

    return TrackLoudness(
        trackGain = gain("track"),
        trackPeak = peak("track"),
        albumGain = gain("album"),
        albumPeak = peak("album"),
    )
}
