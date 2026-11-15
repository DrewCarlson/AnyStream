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
package anystream.service.stream.encoding

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val TEST_TIMEOUT = 15.seconds

/**
 * Finds out what the installed ffmpeg and the hardware of this computer can do. ffmpeg also lists
 * encoders of hardware that isn't there, so each one has to encode a short video.
 */
class EncoderDetector(
    private val ffmpeg: Path,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val mutex = Mutex()
    private var encoders: List<VideoEncoder>? = null
    private var toneMapper: Result<ToneMapper?>? = null

    /** All encoders that work, best first. [VideoEncoder.SOFTWARE] is always included. */
    suspend fun findEncoders(): List<VideoEncoder> =
        mutex.withLock {
            encoders ?: VideoEncoder.entries
                .filter { it == VideoEncoder.SOFTWARE || isWorking(it) }
                .also {
                    encoders = it
                    logger.info("Available video encoders: {}", it.joinToString())
                }
        }

    /** Null when ffmpeg can't convert HDR video. */
    suspend fun findToneMapper(): ToneMapper? =
        mutex.withLock {
            (
                toneMapper ?: Result
                    .success(ToneMapper.entries.firstOrNull { isWorking(it) })
                    .also { toneMapper = it }
            ).getOrNull()
        }

    private suspend fun isWorking(encoder: VideoEncoder): Boolean =
        encodeTestVideo(
            encoder.globalArguments,
            encoder.inputFilter,
            encoder.arguments(2_000_000) + listOf("-force_key_frames", "expr:gte(t,n_forced)"),
        )

    private suspend fun isWorking(toneMapper: ToneMapper): Boolean =
        encodeTestVideo(
            emptyList(),
            "format=yuv420p10le,setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc,${toneMapper.filter}",
            listOf("-c:v", "rawvideo"),
        )

    private suspend fun encodeTestVideo(
        globalArguments: List<String>,
        filter: String,
        outputArguments: List<String>,
    ): Boolean {
        val command = listOf(ffmpeg.toString(), "-nostdin", "-loglevel", "error") +
            globalArguments +
            listOf("-f", "lavfi", "-i", "testsrc2=s=640x360:r=24:d=1", "-vf", filter) +
            outputArguments +
            listOf("-f", "null", "-")
        return withContext(IO) {
            try {
                val process = ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                try {
                    val exitCode = withTimeoutOrNull(TEST_TIMEOUT) {
                        while (process.isAlive) delay(20.milliseconds)
                        process.exitValue()
                    }
                    exitCode == 0
                } finally {
                    process.destroyForcibly()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                logger.warn("Failed to run ffmpeg", e)
                false
            }
        }
    }
}
