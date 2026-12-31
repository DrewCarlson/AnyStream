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

import anystream.disc.discInputArguments
import anystream.service.stream.INTERRUPTED_EXIT_CODES
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ToneMapper
import anystream.service.stream.encoding.hardware.FramePipeline
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.service.stream.isFFmpegAvailable
import anystream.service.stream.probeInBackground
import anystream.service.stream.runInBackground
import anystream.util.ignoreFailure
import anystream.util.writeBifFile
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.fileStore
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val INTERVAL = 10.seconds
private const val MAX_SIZE = 320

/** From 2 to 31, lower is better. */
private const val JPEG_QUALITY = 6

/** ffmpeg can't tell a full disk from a broken video. */
private const val MIN_FREE_SPACE = 200L * 1024 * 1024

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
    private val hardware: HardwareConversions,
) {
    /** Broken drivers wait forever. Decoding only the keyframes takes less, unless the disk is slow. */
    internal var hardwareTimeout = 30.minutes

    /** Whether ffmpeg and ffprobe can be started, nothing is known about a video otherwise. */
    suspend fun isAvailable(): Boolean = isFFmpegAvailable(ffmpeg)

    /**
     * Write the pictures of [mediaFile] to [target] as a BIF file.
     *
     * @throws PreviewException when that isn't possible with this file.
     * @throws PreviewInterruptedException when ffmpeg was ended by something else.
     * @throws IOException for problems that have nothing to do with it.
     */
    suspend fun generate(
        mediaFile: Path,
        target: Path,
    ) {
        val info = probe.probeInBackground(mediaFile, ffmpeg) ?: throw PreviewException("Couldn't read the file")
        val video = info.video ?: throw PreviewException("The file has no video")
        withContext(IO) {
            val directory = target.resolveSibling("${target.name}.frames")
            // Left behind by a crash.
            directory.deleteRecursively()
            directory.createDirectories()
            try {
                if (directory.fileStore().usableSpace < MIN_FREE_SPACE) throw IOException("Not enough free space in ${target.parent}")
                val input = info.discScript ?: mediaFile
                val pipeline = hardware.planFrames(video, video.previewSize())
                val minimum = maxOf(1, (info.runtime / INTERVAL).toInt() / 2)
                val accelerated = pipeline?.let {
                    try {
                        withTimeoutOrNull(hardwareTimeout) { generateFrames(input, video, it, directory, minimum) }
                    } catch (_: PreviewException) {
                        null
                    }
                }
                val frames = accelerated ?: generateFrames(input, video, null, directory, minimum)
                writeBifFile(target, frames, INTERVAL)
            } finally {
                ignoreFailure { directory.deleteRecursively() }
            }
        }
    }

    private suspend fun generateFrames(
        input: Path,
        video: MediaInfo.VideoTrack,
        pipeline: FramePipeline?,
        directory: Path,
        minimum: Int,
    ): List<Path> {
        // A failed hardware attempt can leave partial files that would also block the software retry.
        if (pipeline == null) directory.listDirectoryEntries("*.jpg").forEach { it.deleteIfExists() }
        val (exitCode, message) = run(createCommand(input, video, pipeline, directory))
        if (exitCode in INTERRUPTED_EXIT_CODES) throw PreviewInterruptedException("ffmpeg was ended with exit code $exitCode")
        if (exitCode != 0) throw PreviewException(message ?: "ffmpeg failed with exit code $exitCode")
        val frames = directory.listDirectoryEntries("*.jpg").sortedBy { it.name }
        if (frames.size < minimum) throw PreviewException("Only ${frames.size} images were created")
        return frames
    }

    private fun createCommand(
        mediaFile: Path,
        video: MediaInfo.VideoTrack,
        pipeline: FramePipeline?,
        directory: Path,
    ): List<String> {
        val filters = buildList {
            val range = video.dynamicRange
            val mapped = pipeline?.toneMapped == true
            val colors = if (mapped) ToneMapper.createHardwareFilter(range) else ToneMapper.createInputFilter(range)
            colors?.let { add(it) }
            add("fps=1/${INTERVAL.inWholeSeconds}:start_time=0")
            addAll(pipeline?.filters.orEmpty())
            if (pipeline?.scaled != true) add("scale=w=${fitSize("$MAX_SIZE*dar")}:h=${fitSize("$MAX_SIZE/dar")}")
            add("setsar=1")
            if (!mapped) addAll(ToneMapper.createFilters(range, directory))
            add("scale=out_color_matrix=bt601:out_range=pc")
            add("format=yuvj420p")
        }
        return listOf(ffmpeg.toString(), "-nostdin", "-loglevel", "error", "-threads", "2", "-skip_frame", "nokey") +
            pipeline?.inputArguments.orEmpty() +
            discInputArguments(mediaFile) +
            listOf("-i", mediaFile.toString(), "-map", "0:${video.index}", "-vf", filters.joinToString(",")) +
            listOf("-c:v", "mjpeg", "-q:v", "$JPEG_QUALITY", "-threads", "2") +
            listOf("-f", "image2", "${directory.toString().replace("%", "%%")}/%06d.jpg")
    }

    private fun MediaInfo.VideoTrack.previewSize(): FrameSize? {
        val aspect = (width ?: return null) * pixelAspect / (height ?: return null)

        fun even(value: Double) = (value.coerceAtMost(MAX_SIZE.toDouble()).toInt() / 2 * 2).coerceAtLeast(2)
        return FrameSize(even(MAX_SIZE * aspect), even(MAX_SIZE / aspect))
    }

    private fun fitSize(size: String) = "max(2\\,trunc(min($MAX_SIZE\\,$size)/2)*2)"

    /** The exit code and last line of [command]. */
    private suspend fun run(command: List<String>): Pair<Int, String?> =
        runInBackground(command, ProcessBuilder.Redirect.PIPE) { output -> output.bufferedReader().useLines { it.lastOrNull() } }
}
