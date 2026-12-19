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

import anystream.service.stream.ProcessRegistry
import anystream.service.stream.runInBackground
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.DurationUnit.MILLISECONDS

/** What players that load a track as one file can play. */
enum class ConvertedAudio(
    val mimeType: String,
    private val codec: String,
    private val container: String,
) {
    MP3("audio/mpeg", "libmp3lame", "mp3"),
    AAC("audio/aac", "aac", "adts"),
    OPUS("audio/ogg", "libopus", "ogg"),
    ;

    internal val options: List<String> get() = listOf("-c:a", codec, "-f", container)
}

/** The bits per second that all formats of [ConvertedAudio] support. */
private val BITRATES = 32_000..320_000

/** Converts a track while it is sent, for players that don't know HLS. */
class AudioConverter(
    private val ffmpeg: Path,
    private val processRegistry: ProcessRegistry,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * Writes [file] from [startAt] to [output], as fast as it is read.
     *
     * @throws IOException when ffmpeg can't be started, or when nobody reads the output anymore.
     */
    suspend fun convert(
        file: Path,
        format: ConvertedAudio,
        bitrate: Int,
        output: OutputStream,
        startAt: Duration = ZERO,
    ) {
        val (exitCode, _) = runInBackground(
            command = createCommand(file, format, bitrate, startAt),
            onStart = { processRegistry.add(it.toHandle()) },
        ) { it.copyTo(output) }
        if (exitCode != 0) logger.warn("ffmpeg ended with {} while it converted {}", exitCode, file)
    }

    private fun createCommand(
        file: Path,
        format: ConvertedAudio,
        bitrate: Int,
        startAt: Duration,
    ): List<String> =
        listOf(ffmpeg.toString(), "-nostdin", "-v", "error") +
            (if (startAt > ZERO) listOf("-ss", "${startAt.toLong(MILLISECONDS)}ms") else emptyList()) +
            listOf("-i", file.toString(), "-map", "0:a:0", "-ac", "2", "-b:a", "${bitrate.coerceIn(BITRATES)}") +
            // The number of frames would only be known at the end.
            (if (format == ConvertedAudio.MP3) listOf("-write_xing", "0") else emptyList()) +
            format.options +
            "pipe:1"
}
