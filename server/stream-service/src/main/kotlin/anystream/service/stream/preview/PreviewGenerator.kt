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
package anystream.service.stream.preview

import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.encoding.ToneMapper
import anystream.util.writeBifFile
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.extension
import kotlin.io.path.fileStore
import kotlin.io.path.isExecutable
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Duration.Companion.seconds

private val INTERVAL = 10.seconds
private val PROBE_RETRY_DELAY = 3.seconds
private const val MAX_SIZE = 320

/** From 2 to 31, lower is better. */
private const val JPEG_QUALITY = 6

/** ffmpeg can't tell a full disk from a broken video. */
private const val MIN_FREE_SPACE = 200L * 1024 * 1024

/** After SIGINT and SIGTERM ffmpeg ends with 255, others are for signals it can't handle. A crash is caused by the video. */
private val INTERRUPTED_EXIT_CODES = setOf(255, 130, 137, 143)

/** The other parts of the server and players need the processor more. */
private val NICE: List<String> = listOf("/usr/bin/nice", "/bin/nice")
    .firstOrNull { Path.of(it).isExecutable() }
    ?.let { listOf(it, "-n", "19") }
    .orEmpty()

/** The video has no usable pictures, trying again doesn't help. */
class PreviewException(
    message: String,
) : Exception(message)

/** ffmpeg was ended from outside, which says nothing about the video. */
class PreviewInterruptedException(
    message: String,
) : IOException(message)

/** Creates the pictures of a video that players show while seeking. */
class PreviewGenerator(
    private val ffmpeg: Path,
    private val probe: MediaFileProbe,
) {
    /** Whether ffmpeg can be started, nothing is known about a video otherwise. */
    suspend fun isAvailable(): Boolean =
        try {
            run(listOf(ffmpeg.toString(), "-version")).first == 0
        } catch (_: IOException) {
            false
        }

    /**
     * Write the pictures of [mediaFile] to [target] as a BIF file.
     *
     * @throws PreviewException when that isn't possible with this file.
     * @throws PreviewInterruptedException when ffmpeg was ended by something else.
     * @throws IOException for problems that have nothing to do with it.
     */
    @OptIn(ExperimentalPathApi::class)
    suspend fun generate(
        mediaFile: Path,
        target: Path,
    ) {
        val info = probe.probeFile(mediaFile) ?: run {
            // ffprobe is also ended when the server stops, which cancels this in the meantime.
            delay(PROBE_RETRY_DELAY)
            probe.probeFile(mediaFile) ?: throw PreviewException("The file can't be read")
        }
        val video = info.video ?: throw PreviewException("The file has no video")
        withContext(IO) {
            val directory = target.resolveSibling("${target.name}.frames")
            // Left behind by a crash.
            directory.deleteRecursively()
            directory.createDirectories()
            try {
                if (directory.fileStore().usableSpace < MIN_FREE_SPACE) throw IOException("Not enough space in ${target.parent}")
                val (exitCode, message) = run(createCommand(mediaFile, video, directory))
                if (exitCode in INTERRUPTED_EXIT_CODES) throw PreviewInterruptedException("ffmpeg was ended with exit code $exitCode")
                if (exitCode != 0) throw PreviewException(message ?: "ffmpeg failed with exit code $exitCode")
                val frames = directory
                    .listDirectoryEntries()
                    .filter { it.extension == "jpg" }
                    .sortedBy { it.name }
                // Without enough keyframes the same picture would be shown for most of the video.
                if (frames.isEmpty() || frames.size < (info.runtime / INTERVAL).toInt() / 2) {
                    throw PreviewException("Only ${frames.size} pictures were found")
                }
                writeBifFile(target, frames, INTERVAL)
            } finally {
                runCatching { directory.deleteRecursively() }
            }
        }
    }

    private fun createCommand(
        mediaFile: Path,
        video: MediaInfo.VideoTrack,
        directory: Path,
    ): List<String> {
        val filters = listOfNotNull(
            ToneMapper.createInputFilter(video.dynamicRange),
            "fps=1/${INTERVAL.inWholeSeconds}:start_time=0",
            // Images have no pixel aspect ratio.
            "scale=w=${fitSize("$MAX_SIZE*dar")}:h=${fitSize("$MAX_SIZE/dar")},setsar=1",
        ) + ToneMapper.createFilters(video.dynamicRange, directory) +
            // Unlike in video, colors of JPEG files are always stored like this.
            "scale=out_color_matrix=bt601:out_range=pc" + "format=yuvj420p"
        return NICE +
            listOf(ffmpeg.toString(), "-nostdin", "-loglevel", "error", "-threads", "2", "-skip_frame", "nokey") +
            listOf("-i", mediaFile.toString(), "-map", "0:${video.index}", "-vf", filters.joinToString(",")) +
            listOf("-c:v", "mjpeg", "-q:v", "$JPEG_QUALITY", "-threads", "2") +
            listOf("-f", "image2", "${directory.toString().replace("%", "%%")}/%06d.jpg")
    }

    private fun fitSize(size: String) = "max(2\\,trunc(min($MAX_SIZE\\,$size)/2)*2)"

    /** The exit code and last line of [command], which ends with the caller. */
    private suspend fun run(command: List<String>): Pair<Int, String?> =
        coroutineScope {
            // Not in another context, a cancelled caller wouldn't get the process to stop.
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            try {
                async(IO) {
                    val message = process.inputStream.bufferedReader().useLines { it.lastOrNull() }
                    process.waitFor() to message
                }.await()
            } finally {
                process.destroyForcibly()
            }
        }
}
