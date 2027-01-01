/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.io.path.deleteIfExists
import kotlin.io.path.fileSize
import kotlin.io.path.readBytes

private const val SIZE = 600
private const val TIMEOUT_SECONDS = 30L

/** A small file can contain a huge picture. */
private const val MAX_PIXELS = 40_000_000

/** Converts pictures next to or inside of audio files with [ffmpeg]. */
class MusicCoverReader(
    private val ffmpeg: Path,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** A small JPEG of an image or of the picture in an audio file, null when there is none that can be read. */
    suspend fun read(file: Path): ByteArray? =
        try {
            readOrThrow(file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to read the cover in {}", file, e)
            null
        }

    /**
     * Like [read], but tells when nothing is known about the [file].
     *
     * @throws IOException when ffmpeg can't be started, or there is no space for the picture.
     */
    suspend fun readOrThrow(file: Path): ByteArray? = runInterruptible(IO) { convert(file) }

    private fun convert(file: Path): ByteArray? {
        // The output of a pipe would have to be read by another thread while waiting for the end.
        val target = Files.createTempFile("cover", ".jpg")
        try {
            val scale = "scale='min($SIZE,iw)':'min($SIZE,ih)':force_original_aspect_ratio=decrease,format=yuvj420p"
            val process = ProcessBuilder(
                listOf(ffmpeg.toString(), "-y", "-nostdin", "-loglevel", "quiet") +
                    listOf("-max_pixels", "$MAX_PIXELS", "-i", file.toString()) +
                    listOf("-map", "0:v:0", "-frames:v", "1", "-vf", scale, "-c:v", "mjpeg", "-q:v", "3") +
                    listOf("-f", "image2", "-update", "1", target.toString()),
            ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            try {
                if (!process.waitFor(TIMEOUT_SECONDS, SECONDS) || process.exitValue() != 0) return null
            } finally {
                process.destroyForcibly()
            }
            return if (target.fileSize() == 0L) null else target.readBytes()
        } finally {
            target.deleteIfExists()
        }
    }
}
