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
package anystream.service.stream

import anystream.disc.DiscException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.io.IOException
import java.io.InputStream
import java.lang.ProcessBuilder.Redirect.DISCARD
import java.nio.file.Path
import kotlin.io.path.isExecutable
import kotlin.time.Duration.Companion.seconds

/** The other parts of the server and players need the processor more. */
private val NICE: List<String> = listOf("/usr/bin/nice", "/bin/nice")
    .firstOrNull { Path.of(it).isExecutable() }
    ?.let { listOf(it, "-n", "19") }
    .orEmpty()

/**
 * What says nothing about the file: 255 after SIGINT and SIGTERM, others for signals that ffmpeg can't handle, and 126
 * and 127 when it could not be started. A crash is caused by the file, and all others are errors that ffmpeg reports.
 */
internal val INTERRUPTED_EXIT_CODES = setOf(126, 127, 130, 137, 143, 255)

private val PROBE_RETRY_DELAY = 3.seconds

/** The exit code of [command] and what [read] made of its output. The process ends with the caller. */
internal suspend fun <T> runInBackground(
    command: List<String>,
    errors: ProcessBuilder.Redirect = ProcessBuilder.Redirect.DISCARD,
    onStart: (Process) -> Unit = {},
    read: (InputStream) -> T,
): Pair<Int, T> =
    coroutineScope {
        val builder = ProcessBuilder(NICE + command)
        // Not in another context, a cancelled caller wouldn't get the process to stop.
        val process = (if (errors == ProcessBuilder.Redirect.PIPE) builder.redirectErrorStream(true) else builder.redirectError(errors))
            .start()
        try {
            onStart(process)
            async(IO) {
                val result = process.inputStream.use(read)
                process.waitFor() to result
            }.await()
        } finally {
            process.destroyForcibly()
        }
    }

/** Send STOP or CONT to hold or continue a process, not available on Windows. False when that failed. */
internal fun Process.signal(name: String): Boolean {
    if (!isAlive) return true
    // Part of every shell, unlike the program with the same name.
    val command = ProcessBuilder("sh", "-c", "kill -$name ${pid()}").redirectOutput(DISCARD).redirectError(DISCARD)
    return runCatching { command.start().waitFor() == 0 }.getOrDefault(false) || !isAlive
}

/** Whether [ffmpeg] and the ffprobe next to it can be started, nothing is known about a file otherwise. */
internal suspend fun isFFmpegAvailable(ffmpeg: Path): Boolean =
    try {
        listOf(ffmpeg, ffmpeg.resolveSibling("ffprobe")).all { program ->
            runInBackground(listOf(program.toString(), "-version")) { it.readAllBytes() }.first == 0
        }
    } catch (_: IOException) {
        false
    }

/**
 * Null for a file that can't be read. Tries again before a file is called broken: ffprobe is also ended when the server
 * stops, which cancels the caller meanwhile.
 *
 * @throws IOException when [ffmpeg] or its ffprobe can't be started.
 */
internal suspend fun MediaFileProbe.probeInBackground(
    file: Path,
    ffmpeg: Path,
): MediaInfo? {
    probeOrNull(file)?.let { return it }
    delay(PROBE_RETRY_DELAY)
    probeOrNull(file)?.let { return it }
    if (!isFFmpegAvailable(ffmpeg)) throw IOException("ffmpeg or ffprobe can't be started")
    return null
}

/** Also null for a disc that can't be played, the user knows from the scan why. */
internal suspend fun MediaFileProbe.probeOrNull(file: Path): MediaInfo? =
    try {
        probeFile(file)
    } catch (_: DiscException) {
        null
    }
